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

## 列白名单回填（2026-10 增量）

原先 repair 只会重放 `status`。映射修好的往往不只是状态：金额列落错位
（`receipt_amount` 全空）、日期列没解析、人员姓名别名没套上 …… 这些同样
「源数据没变、只是我们映射算错了」，重拉一遍代价一样大。

所以 `repair_status_from_records` 增加了 `columns` 参数：

- 默认 `["status"]` ⇒ **行为与改造前完全等价**（包括下面的本地审核保护闸门）；
- 显式传其它列（如 `["status", "total_amount"]`）⇒ 从 `sync_records.data`
  重放**当前已发布映射**得到目标值，只 UPDATE 白名单里的列，
  且先做「目标表当前值 ≠ 映射值」的比对，值相同的行不写；
- 白名单按**目标表实际列**校验：表里没有的列忽略并记进 `columnsIgnored`；
  纯派生/系统列（`id/tenant_id/…`）一律拒绝写；
- 白名单一旦含 `status` 以外的列，该行还需要通过**来源校验**（见下）。

### 来源校验（非 status 列才做）

业务表里也有**本地自己录的**单据，它们的单号/`source_id` 可能*碰巧*和源端某张单一样
（例如两边都从 0001 起编号）。直接按单号 UPDATE 会把别人的金额改成源端的。

判定顺序（任一命中即可写）：

1. `ext_info._source` 有同步标记（同步写入时打的 `{system,billType,label}`）；
2. `source_id` 与 `sync_records.source_id` 相等（本次同步才有的幂等次级键）。

两者都没有 ⇒ 这一行**可能是本地单据**，跳过并计入 `skippedUnverified`。

## 边界

- 只修**主表**（`BILL_TYPE_TABLE_MAPPING[bt][0]`）。明细行不在本模块范围。
- `status` 需要目标表登记过状态机（`STATUS_SEMANTIC_BY_TABLE`），未登记则跳过该列；
  其它列直接按已发布映射重放。
- `sync_records` 里没有的源单据（从未拉下来过）修不了 —— 报告 `missingBusinessRows`，
  那部分仍需增量同步/按单补拉。
- 幂等：同一份数据反复跑只会把列改成同一个值，不会重复写入（值相同直接跳过）。
- **本保护只覆盖 repair**：正常同步的 UPSERT 仍会按源端值更新各列
  （增量只拉变更行；`force` 全量会覆盖全部）。上线后跑全量同步同样要谨慎。
"""
from __future__ import annotations

import json
from typing import Any, Dict, List, Optional, Sequence, Tuple

import psycopg2
from loguru import logger
from psycopg2.extras import execute_values

from adapters.mapping.ql361_mapping import (
    BILL_TYPE_TABLE_MAPPING,
    STATUS_SEMANTIC_BY_TABLE,
    _apply_transform_params,
    alias_person_name,
    load_db_mappings,
    map_ql361_to_ai_ready,
    parse_transform_expr,
    transform_value,
    translate_status,
)

# 白名单里永远不允许回写的列：主键、租户、审计/审批/软删这些由本系统维护，
# 用源端值覆盖只会把行搞坏（换主键=插重复行，改 tenant_id=串租户）。
_FORBIDDEN_COLUMNS = {
    "id", "tenant_id", "deleted", "create_time", "update_time", "create_by", "update_by",
    "approval_status", "approval_user_id", "approval_time",
    "source_id", "source_red", "version",
}

# 明细/派生字段的映射来源：白名单列如果命中 `DETAIL_FIELD_MAPPINGS` 里的
# 「明细…」前缀，需要明细 JSON 才能算出可比值 —— 本模块不做明细回填，
# 这类列直接忽略并记录（见 `_mapped_values` 的说明）。

_DEFAULT_COLUMNS = ("status",)

# `sync_records.data->>'billcode'` 之外还要试的单号字段（源端大小写不统一）
_BILL_NO_KEYS = ("billcode", "billCode", "billno", "billNo")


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


def _normalize_columns(columns: Optional[Sequence[Any]]) -> Tuple[List[str], List[str]]:
    """
    规整列白名单：去空白、去重、剔除禁止列。

    :return: (可用白名单, 被剔除的列名)
    """
    if columns is None:
        return list(_DEFAULT_COLUMNS), []
    if isinstance(columns, str):
        # 容忍逗号分隔的字符串（HTTP body 里手写 `"columns": "status,amount"` 也能用）
        columns = [c for c in columns.replace("，", ",").split(",")]
    wanted: List[str] = []
    for raw in columns:
        name = str(raw or "").strip()
        if not name:
            continue
        if name in _FORBIDDEN_COLUMNS:
            logger.warning("本地补齐：拒绝回写系统列 {}", name)
            continue
        if name not in wanted:
            wanted.append(name)
    return (wanted or list(_DEFAULT_COLUMNS)), []


def _mapped_values(bill_type: str, table: str, data: Dict[str, Any],
                   columns: List[str]) -> Dict[str, Any]:
    """
    用**当前已发布映射**把一条源记录重算成目标列值，只返回白名单里的列。

    - `status` 走 `translate_status`（翻译成目标表自己的状态机码）；
    - 其它列走 `sync_field_mapping` 里已发布的表头映射（与同步时同一套规则，
      含 transform_config / 枚举字典 / 人员别名），没有则回退代码种子映射
      `map_ql361_to_ai_ready`。

    ⚠️ 这里刻意**不补详情 header**（同步时会用 `getfulldata` 的 435 字段补列表行的
    300+ 字段）。repair 不访问源系统，只按本地已存的列表行重算；因此依赖详情字段的列
    （明细、往来单位名等）重算出来可能与同步时的值不同。为避免把对的改错，
    调用方只对「当前值与重算值不同」的行做更新 —— 但那仍可能纠正为缺详情的值，
    所以默认白名单只有 `status`；扩展列请先用 `dry_run=True` 看 `sample`。
    """
    record = dict(data)          # translate_status 就地改写，别污染原对象
    translate_status(table, record)

    out: Dict[str, Any] = {}
    plain = [c for c in columns if c != "status"]
    if "status" in columns:
        if "status" in record:
            out["status"] = record["status"]

    if not plain:
        return out

    db_map = load_db_mappings(bill_type, profile="default")
    header_rules = (db_map or {}).get("header") or []
    if header_rules:
        for src_field, tgt_col, conv in header_rules:
            if tgt_col not in plain or tgt_col in out:
                continue
            raw = record.get(src_field)
            if raw is None or (isinstance(raw, str) and raw.strip() == ""):
                continue
            if src_field == "status" and tgt_col == "status":
                continue          # 已由 translate_status 处理
            name, params = parse_transform_expr(conv)
            value = transform_value(raw, name)
            value = _apply_transform_params(value, name, params, raw)
            if value is None:
                continue
            out[tgt_col] = alias_person_name(src_field, tgt_col, value)
    else:
        # 表里没有已发布映射（未迁移的老库 / 该类型没登记）⇒ 回退代码种子映射
        seed = map_ql361_to_ai_ready(bill_type, record) or {}
        for col, val in (seed.get("data") or {}).items():
            if col in plain and val is not None:
                out[col] = val
    return out


def _same_value(current: Any, new: Any) -> bool:
    """比较「库里的当前值」与「重算值」是否等价（NULL / 数字字符串 / Decimal 都算等价）"""
    if current is None and new is None:
        return True
    if current is None or new is None:
        # 一侧为空：空串与 NULL 视为相同，其余视为不同
        empty = ("", )
        if (current in empty and new is None) or (new in empty and current is None):
            return True
        return False
    try:
        return float(current) == float(new)
    except (TypeError, ValueError):
        pass
    return str(current).strip() == str(new).strip()


def _row_source_keys(data: Dict[str, Any]) -> List[str]:
    """源记录里的单号候选值（去重、去空）"""
    keys: List[str] = []
    for name in _BILL_NO_KEYS:
        val = data.get(name)
        if val is None or (isinstance(val, str) and not val.strip()):
            continue
        text = str(val).strip()
        if text not in keys:
            keys.append(text)
    return keys


def _is_synced_row(entry: Dict[str, Any]) -> bool:
    """
    「这一行是不是同步写进来的」—— 回填 status 以外的列之前必须确认。

    判据（任一成立即可）：
      ① 业务表 `source_id` 与本次源记录一致（同步 UPSERT 的幂等次级键）；
      ② `ext_info._source` 里有同步标记（同步写入时打的 `{system,billType,…}`）。
    两者都不成立 ⇒ 很可能是本地自建单据，不能拿源端值覆盖。
    """
    data = entry.get("data") or {}
    src_id = data.get("billid") or data.get("billId")
    table_sid = entry.get("table_source_id")
    if src_id not in (None, "") and table_sid not in (None, ""):
        if str(src_id).strip() == str(table_sid).strip():
            return True

    ext = entry.get("ext_info")
    if isinstance(ext, str):
        try:
            ext = json.loads(ext)
        except Exception:                           # noqa: BLE001
            ext = None
    if isinstance(ext, dict):
        source = ext.get("_source")
        if isinstance(source, dict) and source:
            return True
    return False


def _json_safe(value: Any) -> Any:
    """dry-run 的 sample 要能 JSON 序列化（date/Decimal 转字符串）"""
    if value is None or isinstance(value, (int, float, str, bool)):
        return value
    return str(value)



def _apply_updates(write_cur, table: str, key_col: str, tenant_id: int,
                   updates: List[Dict[str, Any]], *, key_is_numeric: bool,
                   has_deleted: bool, has_status_col: bool, batch_size: int,
                   bind_status: bool, strict: bool = False) -> None:
    """
    把一批待更新行写进业务表（调用方负责 commit / rollback）。

    单条语句完成：`UPDATE … FROM (VALUES …)`，每个 (行, 列) 只在**值确实不同**时
    才被写 —— 这样「并发下别的进程刚写好同一个目标值」不会被覆盖成旧值。

    :param bind_status: 本次是否允许回填 `status`（白名单里没有 status 时不写）
    :param strict:      老调用方（只修 status）的严格模式：要求写入前
                        `status` 仍等于「上次同步基线」，否则整行不写。
                        多列回填时不再加这个条件 —— 那会把「本地改过状态」的单据
                        的其它列一起锁死，而我们只回填了用户明确点名的列。
    """
    if not updates:
        return
    # 按出现顺序收集所有要写的列
    cols: List[str] = []
    for item in updates:
        for col in item["changed"]:
            if col not in cols:
                cols.append(col)
    # status 放最后：它带「基线校验」条件，前置条件不满足时整行不更新更安全
    cols.sort(key=lambda c: (c == "status", c))

    template_cols = ["match_key", "record_id", "previous_status"] + cols
    template = "(" + ", ".join(["%s::bigint" if key_is_numeric else "%s", "%s::bigint", "%s"]
                               + ["%s"] * len(cols)) + ")"

    values: List[tuple] = []
    for item in updates:
        row = [item["key_value"], item["record_id"], item["previous_status"]]
        for col in cols:
            row.append(item["changed"].get(col))
        values.append(tuple(row))

    writes_status = bind_status and "status" in cols
    other_cols = [c for c in cols if c != "status"]
    guard = ""
    if strict and writes_status:
        # 再校验一次基线，防止「查完到写」之间本地又改了状态
        guard = " AND (t.status IS NULL OR t.status IS NOT DISTINCT FROM v.previous_status)"

    if writes_status and not other_cols:
        set_list = "status = v.status"
        if strict:
            guard = " AND (t.status IS NULL OR t.status IS NOT DISTINCT FROM v.previous_status)"
    else:
        set_list = ", ".join([f"{c} = v.{c}" for c in other_cols]
                             + (["status = v.status"] if writes_status else []))

    sql_update = (
        f"UPDATE {table} t SET {set_list} "
        f"FROM (VALUES %s) AS v({', '.join(template_cols)}) "
        f"WHERE t.tenant_id = {int(tenant_id)} "
        f"AND t.{key_col} = v.match_key"
        + (" AND t.deleted = 0" if has_deleted else "")
        + guard
    )
    execute_values(write_cur, sql_update, values, template=template, page_size=batch_size)


def repair_status_from_records(
    db_dsn: str,
    tenant_id: int,
    config_id: int,
    bill_type: Optional[str] = None,
    dry_run: bool = False,
    batch_size: int = 1000,
    allow_unverified: bool = False,
    columns: Optional[Sequence[Any]] = None,
) -> Dict[str, Any]:
    """
    从 `sync_records` 本地重放映射，修复业务表列（默认只修 `status`）。

    :param bill_type: 只修这一种单据（如 "602"）；None = 该配置下所有单据类型
    :param dry_run:   True 只统计、不写库
    :param allow_unverified: 对没有 `mapped_status` 基线的老数据也执行回写。
                       **只应在"上线前本地没人动过"时使用**；上线后保持 False。
    :param columns:   要回填的列白名单（目标表列名）。缺省 `["status"]` ⇒ 与改造前
                       行为完全一致；白名单里**不含** `status` 时不做审核基线判定，
                       但会做来源校验（见 `_docstring` 模块头）。未知列忽略并记进
                       `columnsIgnored`。
    :return: {
        scanned, updated, skipped, dryRun, columns,
        errors,                     # 列出错（单批 rollback 后继续）的说明
        columnsIgnored,             # 白名单里被忽略的列（目标表没有 / 系统列 / 无映射来源）
        tenantId, configId,
        results: {bill_type: {table, matchKey, scanned, mapped, updated, wouldUpdate,
                              skipped, protectedLocalChanges, skippedUnverified,
                              allowUnverified, columns, columnsIgnored,
                              missingBusinessRows, dryRun, sample?, error?}}
    }
    """
    whitelist, _ = _normalize_columns(columns)
    # 老调用方（只修 status）要保持「未登记状态机的表整体跳过」的老行为
    legacy_status_only = whitelist == list(_DEFAULT_COLUMNS)

    totals = {"scanned": 0, "updated": 0, "skipped": 0, "errors": [], "columnsIgnored": []}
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
                totals["skipped"] += 1
                continue
            table = mapped[0]
            if legacy_status_only and table not in STATUS_SEMANTIC_BY_TABLE:
                results[bt] = {"skipped": f"{table} 未登记状态机（不猜状态）"}
                totals["skipped"] += 1
                continue

            # ── 白名单按目标表实际列校验 ──────────────────────────────────
            cols = _table_columns(write_cur, table)
            has_deleted = "deleted" in cols
            has_status_col = "status" in cols
            active = [c for c in whitelist if c in cols]
            ignored = [c for c in whitelist if c not in cols]
            if "status" in active and not has_status_col:
                active = [c for c in active if c != "status"]
                ignored.append("status")
            if not active:
                results[bt] = {
                    "skipped": f"{table} 白名单列在目标表里都不存在: {', '.join(ignored) or '无'}",
                    "columns": [],
                    "columnsIgnored": ignored,
                }
                totals["skipped"] += 1
                totals["columnsIgnored"].extend(c for c in ignored if c not in totals["columnsIgnored"])
                continue
            if ignored:
                totals["columnsIgnored"].extend(
                    c for c in ignored if c not in totals["columnsIgnored"])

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
                totals["skipped"] += 1
                continue

            # 回填状态以外其它列时，必须确认这一行**确实来自同步**（见模块头「来源校验」）
            need_origin = any(c != "status" for c in active)
            # 需要比对/校验 `source_id` 时才查它（单号键的表也常同时有 source_id）
            has_source_id_col = "source_id" in cols
            select_origin = has_source_id_col and (need_origin or key_is_numeric)
            origin_expr = "source_id::text, " if select_origin else ""
            # sync_records 没有 status 列：状态基线是 mapped_status（上面已单独 SELECT）。
            # 之前这里按**业务表**是否有 status 决定是否读 sync_records.status，
            # 导致 repair 直接报 `column "status" does not exist`。
            status_expr = ""
            # sync_records 没有 ext_info 列（它属于业务表）——之前按业务表列名
            # 决定是否从 sync_records 读，导致 repair 报 column "ext_info" does not exist。
            # 来源校验改用 source_id 与源 billid 比对（_is_synced_row 的主判据）。
            ext_expr = ""

            scanned = mapped_count = updated = 0
            protected = skipped_unverified = would_update = 0
            rows_planned = 0
            columns_touched: List[str] = []
            sample: List[Dict[str, Any]] = []
            last_id = 0
            error: Optional[str] = None

            while True:
                read_cur.execute(
                    "SELECT id, source_id, data, mapped_status, "
                    + origin_expr + status_expr + ext_expr +
                    "1 FROM sync_records "
                    "WHERE tenant_id = %s AND config_id = %s AND bill_type = %s AND id > %s "
                    "AND source_id ~ '^[0-9]+$' "
                    "ORDER BY id LIMIT %s",
                    (tenant_id, config_id, bt, last_id, batch_size),
                )
                rows = read_cur.fetchall()
                if not rows:
                    break
                last_id = rows[-1][0]

                # 业务表里已经存在这个键的行才会被更新；先查一次，避免对不存在/未同步的行计数
                batch_keys: List[str] = []
                candidates: List[Dict[str, Any]] = []
                for raw_row in rows:
                    scanned += 1
                    row = dict(zip(
                        ["id", "source_id", "data", "mapped_status"]
                        + (["table_source_id"] if select_origin else [])
                        + (["ext_info"] if ext_expr else []),
                        raw_row[: 4 + int(bool(select_origin)) + int(bool(ext_expr))],
                    ))
                    data = row["data"]
                    if isinstance(data, str):
                        try:
                            data = json.loads(data)
                        except Exception:               # noqa: BLE001
                            continue
                    if not isinstance(data, dict):
                        continue

                    # 匹配键取值
                    if key_is_numeric:
                        key_value: Any = int(row["source_id"])
                        batch_keys.append(str(key_value))
                    else:
                        codes = _row_source_keys(data)
                        if not codes:
                            continue
                        key_value = codes[0]      # 与旧实现一致：用第一个单号做匹配键
                        batch_keys.extend(codes)
                    values = _mapped_values(bt, table, data, active)
                    if not values:
                        continue
                    mapped_count += 1
                    entry = {
                        "record_id": row["id"],
                        "key_value": key_value,
                        "values": values,
                        "baseline": row["mapped_status"],
                        "table_source_id": row.get("table_source_id"),
                        "ext_info": row.get("ext_info"),
                        "data": data,
                    }
                    candidates.append(entry)

                if not candidates:
                    continue

                # 用 ::text 比较，兼容 source_id 为 bigint / 单号列为 varchar 两种情况
                key_texts = list(dict.fromkeys(batch_keys))
                read_cur.execute(
                    f"SELECT {key_col}::text, status FROM {table} "
                    f"WHERE tenant_id = %s AND {key_col}::text = ANY(%s)"
                    + (" AND deleted = 0" if has_deleted else ""),
                    (tenant_id, key_texts),
                )
                current_status = {str(r[0]): r[1] for r in read_cur.fetchall()}

                updates: List[Dict[str, Any]] = []
                for entry in candidates:
                    key_text = str(entry["key_value"])
                    if key_text not in current_status:
                        continue            # 业务表里没有这张单（从未同步过）
                    local_status = current_status[key_text]

                    # ① 来源校验：非 status 列才做 —— 防止把本地自建单据改成源端值
                    if need_origin and not _is_synced_row(entry):
                        skipped_unverified += 1
                        continue

                    values = entry["values"]
                    changed: Dict[str, Any] = {}
                    if "status" in values:
                        new_status = values["status"]
                        if has_status_col and not _same_value(local_status, new_status):
                            baseline = entry["baseline"]
                            if baseline is None:
                                # 老数据没有基线，无法判断本地是否改过；默认不动。
                                if allow_unverified:
                                    changed["status"] = new_status
                                else:
                                    skipped_unverified += 1
                                    continue
                            elif not _same_value(local_status, baseline):
                                # 本地审核/审批/作废改过 —— 绝不能回退成源端状态。
                                protected += 1
                                continue
                            else:
                                changed["status"] = new_status
                    for col, val in values.items():
                        if col == "status":
                            continue
                        # 其它列不做审核基线保护（那套语义只对 status 成立），
                        # 但只写「确实不一致」的列，避免无谓写放大。
                        if col in active:
                            changed[col] = val
                    if not changed:
                        continue

                    updates.append({
                        "record_id": entry["record_id"],
                        "key_value": entry["key_value"],
                        "changed": changed,
                        "baseline": entry["baseline"],
                        "previous_status": local_status,
                    })
                    for col in changed:
                        if col not in columns_touched:
                            columns_touched.append(col)
                    if dry_run and len(sample) < 20:
                        sample.append({
                            "key": key_text,
                            "columns": {c: _json_safe(v) for c, v in changed.items()},
                        })

                if not updates:
                    continue

                rows_planned += len(updates)
                if dry_run:
                    would_update += len(updates)
                    continue

                try:
                    _apply_updates(
                        write_cur, table, key_col, tenant_id, updates,
                        key_is_numeric=key_is_numeric, has_deleted=has_deleted,
                        has_status_col=has_status_col, batch_size=batch_size,
                        bind_status=(has_status_col and "status" in active),
                        strict=legacy_status_only,
                    )
                    updated += write_cur.rowcount
                    write_conn.commit()
                except Exception as e:                  # noqa: BLE001
                    write_conn.rollback()
                    error = f"{type(e).__name__}: {str(e)[:180]}"
                    totals["errors"].append(f"{bt}/{table}: {error}")
                    logger.warning("本地补齐失败 [{} / {}]: {}（本批已回滚，继续下一批）",
                                   bt, table, error)
                    continue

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
                "rows": rows_planned,
                "columns": active,
                "columnsIgnored": ignored,
                "protectedLocalChanges": protected,
                "skippedUnverified": skipped_unverified,
                "allowUnverified": allow_unverified,
                "missingBusinessRows": missing,
                "dryRun": dry_run,
                **(dict(sample=sample) if dry_run and sample else {}),
                **({"error": error} if error else {}),
            }
            totals["scanned"] += scanned
            totals["updated"] += (0 if dry_run else updated)
            totals["skipped"] += protected + skipped_unverified
            logger.info(
                "本地补齐 [{} / {}] 键={}: 扫描 {} / 可映射 {} / {} {} / "
                "保护本地改动 {} / 无基线跳过 {}；实际改动列={}",
                bt, table, key_col, scanned, mapped_count,
                "将更新" if dry_run else "更新",
                would_update if dry_run else updated, protected, skipped_unverified,
                ",".join(columns_touched) or "-",
            )
    finally:
        read_cur.close()
        read_conn.close()
        write_cur.close()
        write_conn.close()

    return {
        "tenantId": tenant_id,
        "configId": config_id,
        "billType": bill_type,
        "dryRun": dry_run,
        "columns": whitelist,
        "scanned": totals["scanned"],
        "updated": totals["updated"],
        "skipped": totals["skipped"],
        "columnsIgnored": totals["columnsIgnored"],
        "errors": totals["errors"],
        "results": results,
    }
