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

## 边界

- 只修**主表状态**（`status`）。明细行/金额等其它列不在本模块范围。
- 只对 `STATUS_SEMANTIC_BY_TABLE` 已登记状态机的表生效；未登记的表跳过并报告。
- `sync_records` 里没有的源单据（从未拉下来过）修不了 —— 报告 `missingBusinessRows`，
  那部分仍需增量同步/按单补拉。
- 幂等：同一份数据反复跑只会把 status 改成同一个值，不会重复写入。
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
) -> Dict[str, Any]:
    """
    从 `sync_records` 本地重放状态映射，修复业务表 `status`。

    :param bill_type: 只修这一种单据（如 "602"）；None = 该配置下所有单据类型
    :param dry_run:   True 只统计、不写库
    :return: {tenantId, configId, dryRun, results: {bill_type: {...}}}
    """
    results: Dict[str, Any] = {}
    read_conn = psycopg2.connect(db_dsn)
    read_cur = read_conn.cursor()
    write_conn = psycopg2.connect(db_dsn)
    write_cur = write_conn.cursor()
    try:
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
            last_id = 0
            error: Optional[str] = None

            while True:
                read_cur.execute(
                    "SELECT id, source_id, data FROM sync_records "
                    "WHERE tenant_id = %s AND config_id = %s AND bill_type = %s AND id > %s "
                    "AND source_id ~ '^[0-9]+$' "
                    "ORDER BY id LIMIT %s",
                    (tenant_id, config_id, bt, last_id, batch_size),
                )
                rows = read_cur.fetchall()
                if not rows:
                    break
                last_id = rows[-1][0]

                pending: List[tuple] = []
                for _row_id, source_id, data in rows:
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
                    pending.append((key_value, record["status"]))

                if not pending or dry_run:
                    continue

                # ⚠️ execute_values 只允许查询里有**一个** VALUES 占位符；
                # tenant_id 是内部整数，直接内联（不要用 %s，否则会报
                # "the query contains more than one '%s' placeholder"）。
                template = "(%s::bigint, %s)" if key_is_numeric else "(%s, %s)"
                sql_update = (
                    f"UPDATE {table} t SET status = v.status "
                    f"FROM (VALUES %s) AS v(match_key, status) "
                    f"WHERE t.tenant_id = {int(tenant_id)} "
                    f"AND t.{key_col} = v.match_key"
                    + (" AND t.deleted = 0" if has_deleted else "")
                    + " AND t.status IS DISTINCT FROM v.status"
                )
                try:
                    execute_values(
                        write_cur, sql_update, pending,
                        template=template, page_size=batch_size,
                    )
                    updated += write_cur.rowcount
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
                "missingBusinessRows": missing,
                "dryRun": dry_run,
                **({"error": error} if error else {}),
            }
            logger.info("本地补齐状态 [{} / {}] 键={}: 扫描 {} / 可映射 {} / 更新 {}",
                        bt, table, key_col, scanned, mapped_count, 0 if dry_run else updated)
    finally:
        read_cur.close()
        read_conn.close()
        write_cur.close()
        write_conn.close()

    return {"tenantId": tenant_id, "configId": config_id,
            "dryRun": dry_run, "results": results}
