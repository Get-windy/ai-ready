# -*- coding: utf-8 -*-
"""
本地补齐（repair）—— 用 `sync_records` 里的**原始 JSON** 重放映射，修业务表。

## 为什么需要它（2026-10-18 用户口径）

> 「前面外链同步这样的有遗漏的，能不能同步的时候只补上遗漏？避免重复大批量的导入」

典型场景：映射修好了（例如销售退货单/会计凭证的 `status` 之前没登记状态机），
但存量数据已经按旧映射落库。按传统做法要 `force=true` 整批重拉 —— 20 万条凭证、
每单一次详情请求，代价极大，而且源端数据并没有变。

而 `sync_records` 在拉取时已经把**列表行原始 JSON**（含 `status/statusname`）存了下来。
于是可以：

1. 直接读本地 `sync_records.data`；
2. 用**当前最新映射**重新算一遍目标字段；
3. 只 UPDATE 业务表里**不一致的列**（目前只做 `status`）。

全程**不访问源系统**、不重拉明细、不产生重复导入，只修本地状态。

## 匹配键

不同业务表的"源单标识"并不统一：
- 多数表有 `source_id`（ql361 的 billid）；
- 少数表（如 `finance_voucher`）`source_id` 整列为 NULL，只能按单号匹配
  （`voucher_no` ↔ 源 `billcode`）。

所以这里会**自动选键**：先验证 `source_id` 是否真的有值且能命中样本；
不行就在 `*_no / *_code` 候选列里，用源 `billcode` 样本试命中，选中的那列做匹配。
两条都选不出来 → 跳过并如实报告，**不猜**。

## 本地审核保护（2026-10-19）

原先只判断「本地 status 与源端映射值不同就改」，不判断本地是否已经审核过。
上线后凭证等单据一旦在本地审核/审批/作废，再跑 repair 就会把本地结果改回源端状态。

现在的规则：

1. `sync_records.mapped_status` 记录**上次同步按映射写入业务表的 status**；
2. 只有业务表当前 status **仍等于这个基线**（同步后没人改过）才允许回写；
3. 当前 status 与基线不同 ⇒ 视为本地已改过，**跳过并计入 `protectedLocalChanges`**；
4. 老数据没有基线（`mapped_status IS NULL`）⇒ 默认也跳过，计入 `skippedUnverified`。
   只有明确知道“上线前本地没人动过”时，才可显式传 `allow_unverified=True`
   （CLI：`--allow-unverified`）做一次性存量补齐。

## 边界

- 只修**主表状态**（`status`）。明细行/金额等其它列不在本模块范围。
- 只对 `STATUS_SEMANTIC_BY_TABLE` 已登记状态机的表生效；未登记的表跳过并报告。
- `sync_records` 里没有的源单据（从未拉下来过）修不了 —— 报告 `missingBusinessRows`，
  那部分仍需增量同步/按单补拉。
- 幂等：同一份数据反复跑只会把 status 改成同一个值，不会重复写入。
- **本保护只覆盖 repair**：正常同步的 UPSERT 仍会按源端值更新 `status`
  （增量只拉变更行；`force` 全量会覆盖全部）。上线后跑全量同步同样要谨慎。
"""
from __future__ import annotations

import json
from typing import Any, Dict, List, Optional, Tuple

import psycopg2
from loguru import logger
from psycopg2.extras import execute_values

from adapters.mapping.ql361_mapping import (
    BILL_TYPE_TABLE_MAPPING,
    STATUS_SEMANTIC_BY_TABLE,
    translate_status,
)


def _table_columns(cur, table: str) -> set:
    cur.execute(
        "SELECT column_name FROM information_schema.columns "
        "WHERE table_schema = 'public' AND table_name = %s",
        (table,),
    )
    return {r[0] for r in cur.fetchall()}


def _pick_match_key(
    read_cur,
    table: str,
    cols: set,
    sample_ids: List[str],
    sample_codes: List[str],
) -> Tuple[Optional[str], bool]:
    """
    选择"源单 → 业务表"的匹配列，返回 (列名, 是否为数值型 source_id)。

    优先级：
      ① `source_id` 有值，且用样本能命中业务表；
      ② 单号/编码列（`*_no` / `*_code`），用源 `billcode` 样本试命中。
    都选不出返回 (None, False)。
    """
    if "source_id" in cols and sample_ids:
        try:
            read_cur.execute(
                f"SELECT count(*) FROM {table} WHERE source_id::text = ANY(%s)",
                (sample_ids,),
            )
            if read_cur.fetchone()[0] > 0:
                return "source_id", True
        except Exception as e:                          # noqa: BLE001
            logger.debug("source_id 匹配测试失败 [{}]: {}", table, str(e)[:100])

    if sample_codes:
        candidates = sorted(
            c for c in cols
            if c.endswith("_no") or c.endswith("_code") or c.endswith("_number") or c == "bill_no"
        )
        for col in candidates:
            try:
                read_cur.execute(
                    f"SELECT count(*) FROM {table} WHERE {col} = ANY(%s)",
                    (sample_codes,),
                )
                if read_cur.fetchone()[0] > 0:
                    return col, False
            except Exception:                           # noqa: BLE001
                continue
    return None, False


def repair_status_from_records(
    db_dsn: str,
    tenant_id: int,
    config_id: int,
    bill_type: Optional[str] = None,
    dry_run: bool = False,
    batch_size: int = 1000,
    allow_unverified: bool = False,
) -> Dict[str, Any]:
    """
    从 `sync_records` 本地重放状态映射，修复业务表 `status`。

    :param bill_type: 只修这一种单据（如 "602"）；None = 该配置下所有单据类型
    :param dry_run:   True 只统计、不写库
    :param allow_unverified: 对没有 `mapped_status` 基线的老数据也执行回写。
                       **只应在“上线前本地没人动过”时使用**；上线后保持 False。
    :return: {tenantId, configId, dryRun, results: {bill_type: {...}}}
    """
    results: Dict[str, Any] = {}
    read_conn = psycopg2.connect(db_dsn)
    read_cur = read_conn.cursor()
    write_conn = psycopg2.connect(db_dsn)
    write_cur = write_conn.cursor()
    try:
        # 老库可能还没补列（引擎升级后未重启过）。repair 自己保证列存在，
        # 避免直接连库的 CLI 因为缺列而无法执行安全判定。
        write_cur.execute(
            "ALTER TABLE sync_records ADD COLUMN IF NOT EXISTS mapped_status INTEGER"
        )
        write_conn.commit()

        sql = "SELECT DISTINCT bill_type FROM sync_records WHERE tenant_id = %s AND config_id = %s"
        params: List[Any] = [tenant_id, config_id]
        if bill_type:
            sql += " AND bill_type = %s"
            params.append(str(bill_type))
        read_cur.execute(sql + " ORDER BY bill_type", tuple(params))
        types = [r[0] for r in read_cur.fetchall()]

        for bt in types:
            mapped = BILL_TYPE_TABLE_MAPPING.get(bt)
            if not mapped:
                results[bt] = {"skipped": "该单据类型没有业务表映射"}
                continue
            table = mapped[0]
            if table not in STATUS_SEMANTIC_BY_TABLE:
                results[bt] = {"skipped": f"{table} 未登记状态机（不猜状态）"}
                continue

            cols = _table_columns(write_cur, table)
            if "status" not in cols:
                results[bt] = {"skipped": f"{table} 缺少 status 列"}
                continue
            has_deleted = "deleted" in cols

            # 取样本用于"自动选键"（source_id vs 单号）
            read_cur.execute(
                "SELECT source_id::text, data->>'billcode' FROM sync_records "
                "WHERE tenant_id = %s AND config_id = %s AND bill_type = %s "
                "AND source_id ~ '^[0-9]+$' LIMIT 20",
                (tenant_id, config_id, bt),
            )
            samples = read_cur.fetchall()
            sample_ids = [r[0] for r in samples if r[0]]
            sample_codes = [str(r[1]) for r in samples if r[1]]
            key_col, key_is_numeric = _pick_match_key(
                read_cur, table, cols, sample_ids, sample_codes)
            if not key_col:
                results[bt] = {"skipped": f"{table} 找不到可用的匹配键（source_id/单号均未命中）"}
                continue

            scanned = mapped_count = updated = 0
            protected = skipped_unverified = would_update = 0
            last_id = 0
            error: Optional[str] = None

            while True:
                read_cur.execute(
                    "SELECT id, source_id, data, mapped_status FROM sync_records "
                    "WHERE tenant_id = %s AND config_id = %s AND bill_type = %s AND id > %s "
                    "AND source_id ~ '^[0-9]+$' "
                    "ORDER BY id LIMIT %s",
                    (tenant_id, config_id, bt, last_id, batch_size),
                )
                rows = read_cur.fetchall()
                if not rows:
                    break
                last_id = rows[-1][0]

                pending: List[Tuple[int, Any, Any, Optional[int]]] = []
                for row_id, source_id, data, baseline in rows:
                    scanned += 1
                    if isinstance(data, str):
                        try:
                            data = json.loads(data)
                        except Exception:               # noqa: BLE001
                            continue
                    if not isinstance(data, dict):
                        continue
                    record = dict(data)   # translate_status 会就地改写，别污染原对象
                    translate_status(table, record)
                    if "status" not in record:
                        continue

                    if key_is_numeric:
                        key_value: Any = int(source_id)
                    else:
                        key_value = (data.get("billcode") or data.get("billCode")
                                     or data.get("billno"))
                        if key_value in (None, ""):
                            continue
                        key_value = str(key_value)
                    mapped_count += 1
                    pending.append((row_id, key_value, record["status"], baseline))

                if not pending:
                    continue

                # 先查业务表**当前** status：只有仍等于「上次同步写入基线」的行才允许回写。
                # 用 ::text 比较，兼容 source_id 为 bigint / 单号列为 varchar 两种情况。
                key_texts = [str(p[1]) for p in pending]
                read_cur.execute(
                    f"SELECT {key_col}::text, status FROM {table} "
                    f"WHERE tenant_id = %s AND {key_col}::text = ANY(%s)"
                    + (" AND deleted = 0" if has_deleted else ""),
                    (tenant_id, key_texts),
                )
                current_status = {str(r[0]): r[1] for r in read_cur.fetchall()}

                guarded: List[tuple] = []
                unverified: List[tuple] = []
                for record_id, key_value, new_status, baseline in pending:
                    key_text = str(key_value)
                    if key_text not in current_status:
                        continue
                    local_status = current_status[key_text]
                    if local_status == new_status:
                        continue
                    if baseline is None:
                        # 老数据没有基线，无法判断本地是否改过；默认不动。
                        if allow_unverified:
                            unverified.append((record_id, key_value, new_status))
                        else:
                            skipped_unverified += 1
                        continue
                    if local_status != baseline:
                        # 本地审核/审批/作废改过 —— 绝不能回退成源端状态。
                        protected += 1
                        continue
                    guarded.append((record_id, key_value, new_status, baseline))

                if dry_run:
                    would_update += len(guarded) + len(unverified)
                    continue

                if not guarded and not unverified:
                    continue

                # ⚠️ execute_values 只允许查询里有**一个** VALUES 占位符；
                # tenant_id 是内部整数，直接内联（不要用 %s，否则会报
                # "the query contains more than one '%s' placeholder"）。
                try:
                    if guarded:
                        template = "(%s::bigint, %s, %s)" if key_is_numeric else "(%s, %s, %s)"
                        sql_update = (
                            f"UPDATE {table} t SET status = v.status "
                            f"FROM (VALUES %s) AS v(match_key, status, previous_status) "
                            f"WHERE t.tenant_id = {int(tenant_id)} "
                            f"AND t.{key_col} = v.match_key"
                            + (" AND t.deleted = 0" if has_deleted else "")
                            # 再校验一次基线，防止“查完到写”之间本地又改了状态
                            + " AND t.status = v.previous_status"
                            + " AND t.status IS DISTINCT FROM v.status"
                        )
                        execute_values(
                            write_cur, sql_update,
                            [(k, s, b) for _rid, k, s, b in guarded],
                            template=template, page_size=batch_size,
                        )
                        updated += write_cur.rowcount
                    if unverified:
                        template = "(%s::bigint, %s)" if key_is_numeric else "(%s, %s)"
                        sql_update = (
                            f"UPDATE {table} t SET status = v.status "
                            f"FROM (VALUES %s) AS v(match_key, status) "
                            f"WHERE t.tenant_id = {int(tenant_id)} "
                            f"AND t.{key_col} = v.match_key"
                            + (" AND t.deleted = 0" if has_deleted else "")
                            + " AND t.status IS DISTINCT FROM v.status"
                        )
                        execute_values(
                            write_cur, sql_update,
                            [(k, s) for _rid, k, s in unverified],
                            template=template, page_size=batch_size,
                        )
                        updated += write_cur.rowcount

                    # repair 写进去的也是“当前映射值”，同步基线要跟着走；
                    # 否则下一次 repair 会把这次修好的行误判成“本地改过”。
                    # 即便某行因并发被改而没真正更新，把基线设成目标值也是安全的：
                    # 下次要么本地==目标值（无需改），要么仍不等（继续受保护）。
                    baseline_rows = (
                        [(rid, s) for rid, _k, s, _b in guarded]
                        + [(rid, s) for rid, _k, s in unverified]
                    )
                    if baseline_rows:
                        execute_values(
                            write_cur,
                            "UPDATE sync_records r SET mapped_status = v.status "
                            "FROM (VALUES %s) AS v(record_id, status) "
                            "WHERE r.id = v.record_id::bigint",
                            baseline_rows,
                            template="(%s::bigint, %s)", page_size=batch_size,
                        )
                    write_conn.commit()
                except Exception as e:                  # noqa: BLE001
                    write_conn.rollback()
                    error = f"{type(e).__name__}: {str(e)[:180]}"
                    logger.warning("本地补齐状态失败 [{} / {}]: {}", bt, table, error)
                    break

            missing = None
            if bill_type and not dry_run:
                if key_is_numeric:
                    match_expr = "t.source_id = r.source_id::bigint"
                else:
                    match_expr = f"t.{key_col} = (r.data->>'billcode')"
                sql_missing = (
                    "SELECT count(*) FROM sync_records r "
                    "WHERE r.tenant_id = %s AND r.config_id = %s AND r.bill_type = %s "
                    "AND r.source_id ~ '^[0-9]+$' AND NOT EXISTS ("
                    "  SELECT 1 FROM " + table + " t "
                    "  WHERE t.tenant_id = r.tenant_id AND " + match_expr
                    + (" AND t.deleted = 0" if has_deleted else "") + ")"
                )
                read_cur.execute(sql_missing, (tenant_id, config_id, bt))
                missing = read_cur.fetchone()[0]

            results[bt] = {
                "table": table,
                "matchKey": key_col,
                "scanned": scanned,
                "mapped": mapped_count,
                "updated": 0 if dry_run else updated,
                "wouldUpdate": would_update if dry_run else updated,
                "protectedLocalChanges": protected,
                "skippedUnverified": skipped_unverified,
                "allowUnverified": allow_unverified,
                "missingBusinessRows": missing,
                "dryRun": dry_run,
                **({"error": error} if error else {}),
            }
            logger.info(
                "本地补齐状态 [{} / {}] 键={}: 扫描 {} / 可映射 {} / 更新 {} / "
                "保护本地改动 {} / 无基线跳过 {}",
                bt, table, key_col, scanned, mapped_count, 0 if dry_run else updated,
                protected, skipped_unverified,
            )
    finally:
        read_cur.close()
        read_conn.close()
        write_cur.close()
        write_conn.close()

    return {"tenantId": tenant_id, "configId": config_id,
            "dryRun": dry_run, "results": results}
