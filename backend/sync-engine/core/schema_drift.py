"""
源端字段漂移巡检（sync_schema_drift）

【要解决的问题】源系统（ql361 等）新增字段时，`sync_field_mapping` 里没有对应行，
该字段在业务表里**静默丢失** —— 同步日志全绿、页面某列永远空着，没有任何地方
能看出「源侧多了字段、我们没接」。`sync_source_schema_field` 本来是专门用来对比
源侧字段清单的目录表（见 V11.753.0），但此前只有「人工点刷新」一个写入口，
日常同步**没人巡检**。

【本模块做什么】
  把某一批源记录（列表接口返回的单据头行）的字段集合，与目录表里该
  (source_type, bill_type, scope) 的已知字段集合**双向**比对：

  ① **added（目录没有、本批有）** —— 源端新增了字段：
    · 写一行 `sync_schema_drift`（change_type='added'，唯一键冲突时只把
      last_seen 刷新为 now()）；
    · 同时把新字段补进目录表（字段名 + 首次发现时间），下一次巡检就不再重复报。

  ② **removed（目录有、本批并集没有）** —— 源端删了字段 / 改了名字：
    · 只写 `change_type='removed'` 的漂移行，**不动目录表**（目录是参考，不是真相：
      源端临时按参数裁剪返回值时删目录，会让映射页整列消失）。
    · **`last_seen` 不刷新**（`ON CONFLICT DO NOTHING`）：语义是"最后一次还看得见它
      是什么时候"。刷新了就看不出"它其实已经几个月没出现"。
    · **同一字段 7 天内只写一次**：靠查该字段在 `sync_schema_drift` 里的
      `last_seen`（最近一次落库）来判断，窗口内不重复写。

  ③ **type_changed（同名但类型变了）** —— 源端把 `amount` 从数字改成了字符串：
    · 写 `change_type='type_changed'`，`old_type` = 目录里的 `data_type`，
      `new_type` = 本批推断的类型；`sample_value` 放 `目录类型→本批类型`。
    · 同样 7 天内只写一次。

【判定口径：只看「首批最多 500 条记录的字段并集」，而不是单条记录】
  源端同一类单据里字段**稀疏**是常态（有的行带 `remark`、有的不带；红冲单少几个
  字段）。拿"第一条记录"或"随便一条记录"去判 removed，会把稀疏字段天天误报成
  "源端删了字段"。所以：取本批前 `_UNION_SAMPLE` 条记录的**字段并集**作为观测值 ——
  并集里没有，才可能是真的没了；并集里有，就说明这个字段还在被返回。

【四条硬约束】
  1. **绝不影响同步**：本模块任何异常都被吞掉（debug/warning），一律返回 0。
     漂移是给人看的告警，不能变成同步的失败点 —— 所以这里不开事务去"修"业务数据，
     只做旁路留痕。
  2. **绝不写字段值明文**：`sample_value` 只放类型名（如 `str`/`int`/`dict`），
     源端字段可能是客户手机号、身份证号，落库即泄露。
  3. **老库自动降级**：`sync_schema_drift` 表不存在（没跑 V11.758.0）时直接跳过，
     只留一条 debug，不重试、不告警；`old_type/new_type` 两列不存在（没跑
     V11.761.0）时，type_changed 的写入失败也只 debug，不影响 added/removed。
  4. **只在「并集确实不含该字段」时判 removed**，且同一字段 7 天内最多写一次 ——
     字段稀疏是常态，把"这批没看到"当成"源端删了"会天天误报，
     报多了人就再也不看漂移页了。
"""
from __future__ import annotations

from typing import Any, Dict, Iterable, List, Optional, Tuple

from loguru import logger
from sqlalchemy import text

from .db import get_session_factory

# 嵌套结构字段：这些键下面的内容不是「单据头字段」，而是子对象/明细行集合。
# 它们本来就由明细表 ↔ 映射的 detail scope 处理，混进 HEADER 巡检会把
# 明细字段误报成"表头新增字段"（噪音，且会把目录表搞脏）。
NESTED_FIELD_NAMES = frozenset({
    "body", "detail", "details", "detailList", "detail_list",
    "items", "itemList", "entries", "rows", "children", "sub",
    "lines", "lineList",
})

# 单次扫描的字段上限：单张单据头不会真有这么多字段，超了基本是脏数据/异常结构，
# 截断以避免一次巡检往库里灌上千行（表结构里 field_name 也只有 128 字符）。
_MAX_FIELDS = 400
_FIELD_NAME_MAX = 128
_SAMPLE_MAX = 128

# removed / type_changed 判定用的「本批字段并集」样本量：见模块文档的口径说明。
# 500 条足够覆盖同批内的字段稀疏（同一列表接口对同一 bill_type 的列差异不会跨 500 行
# 才出现），又不至于把整页 200 行 × 多页全扫一遍。
_UNION_SAMPLE = 500

# 同字段 removed / type_changed 的重复写入窗口（天）。查 `last_seen` 判断。
_DRIFT_DEDUP_DAYS = 7

_PG_UNDEFINED_TABLE = "42P01"   # relation does not exist
_PG_UNDEFINED_COLUMN = "42703"  # column does not exist（老库目录表缺列时的兜底）


def _truncate(value: Any, limit: int) -> str:
    s = "" if value is None else str(value)
    return s if len(s) <= limit else s[:limit]


def _type_hint(value: Any) -> str:
    """
    只返回类型名作为「示例」——**绝不含字段值本身**。

    为什么不用值：源端字段可能是手机号/身份证/银行卡，一旦落进
    `sync_schema_drift.sample_value` 就是 PII 泄露，而且这张表是给人随便查的。
    类型名足够回答「这个新字段是什么东西」这一个问题。
    """
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "bool"
    if isinstance(value, int):
        return "int"
    if isinstance(value, float):
        return "float"
    if isinstance(value, (dict, list, tuple)):
        # 容器只报种类，不展开内容
        return type(value).__name__
    return "str"


def extract_field_names(records: Iterable[Dict[str, Any]]) -> Dict[str, str]:
    """
    取「首条记录」的字段集合 ⇒ {字段名: 类型提示}。

    为什么只看首条：同一类单据的字段集合是稳定的（ql361 列表接口对同一 bill_type
    返回固定列），扫一整批 4 万条不会多发现一个字段，只会白白耗时；
    而同一批里若有零星记录带非标准字段，那些更可能是脏数据而非"源端新增字段"。
    """
    for record in records:
        if not isinstance(record, dict):
            continue
        result: Dict[str, str] = {}
        for name, value in record.items():
            if not name or not isinstance(name, str):
                continue
            key = name.strip()
            if not key or key in NESTED_FIELD_NAMES:
                continue
            result[_truncate(key, _FIELD_NAME_MAX)] = _type_hint(value)
            if len(result) >= _MAX_FIELDS:
                logger.warning("字段漂移扫描：单条记录字段数超过 {}，已截断", _MAX_FIELDS)
                break
        return result
    return {}


def field_union(records: Optional[Iterable[Dict[str, Any]]],
                limit: int = _UNION_SAMPLE) -> Dict[str, str]:
    """
    取「首批最多 `limit` 条记录」的**字段并集** ⇒ {字段名: 类型提示}。

    <p>与 `extract_field_names` 的差别只有一个：它看的是一个样本的并集。
    这对 **removed** 判定是必需的 —— 源端同一类单据的字段是**稀疏**的
    （有的行带备注、红冲单少几个字段、按权限裁剪的列只在部分行出现），
    拿单条记录去判"目录里这个字段这批没看到 ⇒ 源端删了"，会天天误报。</p>

    <p>类型提示的合并规则：同名键在不同记录里出现不同类型时，**保留第一次见到的
    非 null 类型**（null 说明这一行没值，不构成"类型变了"的证据）。
    全是 null 时才是 `null` —— 这样 type_changed 不会被稀疏的 null 触发。</p>
    """
    union: Dict[str, str] = {}
    seen_records = 0
    for record in records or []:
        if not isinstance(record, dict):
            continue
        seen_records += 1
        if seen_records > max(1, int(limit)):
            break
        for name, value in record.items():
            if not name or not isinstance(name, str):
                continue
            key = _truncate(name.strip(), _FIELD_NAME_MAX)
            if not key or key in NESTED_FIELD_NAMES:
                continue
            hint = _type_hint(value)
            prev = union.get(key)
            if prev is None:
                union[key] = hint
            elif prev == "null" and hint != "null":
                # 之前只见过 null（没值），现在有真实类型了 —— 用真实类型
                union[key] = hint
        if len(union) >= _MAX_FIELDS:
            logger.debug("字段并集已达上限 {}，停止收集（{}）", _MAX_FIELDS, seen_records)
            break
    return union


async def _known_fields(
    session, tenant_id: int, source_type: str, bill_type: str,
) -> set[str]:
    """
    读目录表里「本租户 + 平台（tenant_id=0）」已知的字段名。

    与 Java 侧 `listSchemaFields` 的口径保持一致：`sync_source_schema_field`
    在 MyBatisPlusConfig 的 IGNORE_TENANT_TABLES 里，`tenant_id=0` 的行是平台通用目录，
    查询必须显式写 `tenant_id IN (本租户, 0)`。
    """
    rows = (await session.execute(
        text("""
            SELECT field_name
            FROM sync_source_schema_field
            WHERE tenant_id IN (:tenant_id, 0)
              AND source_type = :source_type
              AND bill_type = :bill_type
              AND deleted = 0
        """),
        {"tenant_id": int(tenant_id), "source_type": source_type, "bill_type": bill_type},
    )).scalars().all()
    return {str(r) for r in rows if r}


async def _catalog_fields(
    session, tenant_id: int, source_type: str, bill_type: str,
) -> Dict[str, str]:
    """
    读目录表里的字段清单 ⇒ {字段名: data_type}（added/removed/type_changed 都靠它）。

    <p>与 `_known_fields` 同一过滤口径（`tenant_id IN (本租户, 0)` + `deleted = 0`），
    只是多带一列 `data_type` —— 没有它就没法判 type_changed。</p>

    <p>`data_type` 可能是 NULL（V11.753 的种子数据就是从映射表导出的，没类型），
    这类字段**不参与 type_changed 判定**（无基线可比），但仍参与 removed 判定。</p>
    """
    rows = (await session.execute(
        text("""
            SELECT field_name, data_type
            FROM sync_source_schema_field
            WHERE tenant_id IN (:tenant_id, 0)
              AND source_type = :source_type
              AND bill_type = :bill_type
              AND deleted = 0
        """),
        {"tenant_id": int(tenant_id), "source_type": source_type, "bill_type": bill_type},
    )).all()
    out: Dict[str, str] = {}
    for r in rows:
        name = str(r[0] or "").strip()
        if not name:
            continue
        # 同名字段可能同时有"本租户"与"平台 0"两行：**本租户优先**（更具体），
        # 平台行只在本租户没有类型时补空位。
        dtype = str(r[1] or "").strip().lower()
        if name not in out or (not out[name] and dtype):
            out[name] = dtype
    return out


# 类型名的等价写法：目录里 `data_type` 是 Java 侧人工/自动填的，可能写
# `string` / `integer` / `number` / `bool` 这类通用名；本模块推断出来的是 Python
# 侧的类型名。不归一化的话，每个字段都会被判成 type_changed（灾难性误报）。
_TYPE_ALIASES: Dict[str, str] = {
    "str": "str", "string": "str", "text": "str", "varchar": "str", "char": "str",
    "int": "int", "integer": "int", "long": "int", "bigint": "int", "short": "int",
    "float": "float", "double": "float", "decimal": "float", "number": "float",
    "numeric": "float", "money": "float",
    "bool": "bool", "boolean": "bool",
    "dict": "dict", "object": "dict", "map": "dict", "json": "dict", "jsonb": "dict",
    "list": "list", "array": "list", "tuple": "list",
    "null": "null", "none": "null",
}


def _norm_type(name: Any) -> str:
    """
    归一化类型名（`String`/`integer`/`decimal` → `str`/`int`/`float`）。

    <p>认不出的写法**原样返回小写**：判 type_changed 时"认不出"与"真的不同"是两回事 ——
    调用方（`_detect_type_changes`）只在"两者都归一化成功且不同"时才报警，
    见那里的说明。</p>
    """
    raw = str(name or "").strip().lower()
    if not raw:
        return ""
    return _TYPE_ALIASES.get(raw, raw)


def _type_changed(old_type: str, new_type: str) -> bool:
    """
    判断"同名但类型变了"。

    <p>三道闸，缺一不可（否则误报会淹掉真问题）：</p>
    <ol>
      <li>两边都非空 —— 目录没填类型（V11.753 种子数据）时没有基线，不判；</li>
      <li>任一侧是 `null` 时**不判**：这一批里该字段恰好全是 null，只说明"没值"，
          不说明"改了类型"（下一批有值就恢复了，属于自愈的噪音）；</li>
      <li>归一化后确实不同，且**至少一侧是已知类型** —— 两侧都是不认识的写法时，
          差异更可能来自命名习惯（`varchar(32)` vs `str`），不该报警。</li>
    </ol>
    """
    old_n, new_n = _norm_type(old_type), _norm_type(new_type)
    if not old_n or not new_n:
        return False
    if old_n == "null" or new_n == "null":
        return False
    if old_n == new_n:
        return False
    known = set(_TYPE_ALIASES.values())
    return old_n in known or new_n in known


async def _upsert_drift(
    session, *, tenant_id: int, source_type: str, bill_type: str,
    field_name: str, sample: str,
) -> None:
    """
    写一行漂移（幂等）：同一 (tenant, source, bill, field, 'added') 只更新 last_seen。

    `sample_value` 用 COALESCE 保护：老行已有类型提示时不要被后来的 'null' 覆盖
    （同一字段在不同批次里可能恰好为 null，覆盖会把更有信息的那次冲掉）。
    """
    await session.execute(
        text("""
            INSERT INTO sync_schema_drift
                (tenant_id, source_type, bill_type, field_name, change_type,
                 first_seen, last_seen, sample_value, resolved, create_time)
            VALUES
                (:tenant_id, :source_type, :bill_type, :field_name, 'added',
                 now(), now(), :sample_value, FALSE, now())
            ON CONFLICT (tenant_id, source_type, bill_type, field_name, change_type)
            DO UPDATE SET
                last_seen = now(),
                sample_value = COALESCE(NULLIF(sync_schema_drift.sample_value, ''), EXCLUDED.sample_value)
        """),
        {
            "tenant_id": int(tenant_id),
            "source_type": _truncate(source_type, 32),
            "bill_type": _truncate(bill_type, 64),
            "field_name": _truncate(field_name, _FIELD_NAME_MAX),
            "sample_value": _truncate(sample, _SAMPLE_MAX),
        },
    )


async def _register_field(
    session, *, tenant_id: int, source_type: str, bill_type: str,
    field_name: str, data_type: str,
) -> None:
    """
    把新字段补进目录表 `sync_source_schema_field`（**按现有表结构写**）。

    列：tenant_id / source_type / bill_type / field_name / field_label / data_type /
        required / sample_value / source_version / discovered_at / create_time /
        update_time / deleted。

    - `id` 是 BIGINT PRIMARY KEY 且 Java 侧用 ASSIGN_ID（雪花），引擎里手工写一个
      确定性 id：避免 `next_id()` 与本表其它写入方（Java 的 refreshSchemaFields）
      之间出现撞号；确定性 id 也让「同一字段重复补写」天然落到同一个主键上。
    - `sample_value` 留空（PII 约束同上），`source_version` 打标记便于区分来源。
    - 不带 ON CONFLICT 冲突目标：目录表有 `WHERE deleted = 0` 的**部分**唯一索引，
      一行的 deleted 为 1 时同键能共存两行，指定冲突目标反而可能报错；
      这里要的只是「已存在就不插」，任何唯一冲突吞掉即可。
    """
    # 确定性 id：(tenant, source, bill, field) 的稳定哈希，落在负区间以避开雪花 ID 的空间
    seed = f"drift|{int(tenant_id)}|{source_type}|{bill_type}|{field_name}"
    h = 0
    for ch in seed:
        h = (h * 131 + ord(ch)) & 0x7FFFFFFFFFFFFFFF
    field_id = -(h % 900000000000000000 + 1)

    await session.execute(
        text("""
            INSERT INTO sync_source_schema_field
                (id, tenant_id, source_type, bill_type, field_name, field_label,
                 data_type, required, sample_value, source_version,
                 discovered_at, create_time, update_time, deleted)
            VALUES
                (:id, :tenant_id, :source_type, :bill_type, :field_name, NULL,
                 :data_type, FALSE, NULL, 'sync-engine-drift',
                 now(), now(), now(), 0)
            ON CONFLICT DO NOTHING
        """),
        {
            "id": field_id,
            "tenant_id": int(tenant_id),
            "source_type": _truncate(source_type, 64),
            "bill_type": _truncate(bill_type, 64),
            "field_name": _truncate(field_name, 100),
            "data_type": _truncate(data_type, 32),
        },
    )


async def _upsert_removed_drift(
    session, *, tenant_id: int, source_type: str, bill_type: str,
    field_name: str, old_type: str,
) -> bool:
    """
    写一行 `change_type='removed'` 漂移（**不刷新 last_seen**）。

    <p>刻意用 `ON CONFLICT DO NOTHING` 而不是像 added 那样 `DO UPDATE SET last_seen=now()`：
    `last_seen` 在这张表上的语义是「最后一次**还看得见**这个字段是什么时候」。
    removed 行如果也刷新它，就看不出"它其实已经几个月没出现、只是告警被去重了"。</p>

    <p>7 天去重靠调用方先查（`_recent_drift_fields`）—— 这里只负责写，
    以及在唯一键冲突时**什么都不动**（返回 False 表示"已存在、未改动"）。</p>

    Returns:
        是否真的插入了新行（False = 已有同名 removed 行）
    """
    res = await session.execute(
        text("""
            INSERT INTO sync_schema_drift
                (tenant_id, source_type, bill_type, field_name, change_type,
                 first_seen, last_seen, sample_value, old_type, new_type,
                 resolved, create_time)
            VALUES
                (:tenant_id, :source_type, :bill_type, :field_name, 'removed',
                 now(), now(), 'missing_in_batch', :old_type, NULL, FALSE, now())
            ON CONFLICT (tenant_id, source_type, bill_type, field_name, change_type)
            DO NOTHING
        """),
        {
            "tenant_id": int(tenant_id),
            "source_type": _truncate(source_type, 32),
            "bill_type": _truncate(bill_type, 64),
            "field_name": _truncate(field_name, _FIELD_NAME_MAX),
            "old_type": _truncate(old_type or "", 32) or None,
        },
    )
    return int(getattr(res, "rowcount", 0) or 0) > 0


async def _upsert_type_changed_drift(
    session, *, tenant_id: int, source_type: str, bill_type: str,
    field_name: str, old_type: str, new_type: str,
) -> bool:
    """
    写一行 `change_type='type_changed'` 漂移（填 `old_type` / `new_type`）。

    <p>与 removed 同样保留 `last_seen` 不刷新的语义，并同样 7 天去重（调用方查）。
    `sample_value` 写 `旧类型→新类型`，让不查这两列的人也能在漂移页一眼看懂。</p>

    <p>⚠️ 依赖 V11.761.0 的 `old_type` / `new_type` 两列。老库没跑迁移时这里会抛
    `undefined_column`，由调用方吞掉并只留 debug —— 不能因为"新功能没迁移"就让
    added/removed 也一起失效。</p>
    """
    res = await session.execute(
        text("""
            INSERT INTO sync_schema_drift
                (tenant_id, source_type, bill_type, field_name, change_type,
                 first_seen, last_seen, sample_value, old_type, new_type,
                 resolved, create_time)
            VALUES
                (:tenant_id, :source_type, :bill_type, :field_name, 'type_changed',
                 now(), now(), :sample, :old_type, :new_type, FALSE, now())
            ON CONFLICT (tenant_id, source_type, bill_type, field_name, change_type)
            DO NOTHING
        """),
        {
            "tenant_id": int(tenant_id),
            "source_type": _truncate(source_type, 32),
            "bill_type": _truncate(bill_type, 64),
            "field_name": _truncate(field_name, _FIELD_NAME_MAX),
            "sample": _truncate(f"{old_type}->{new_type}", _SAMPLE_MAX),
            "old_type": _truncate(old_type, 32) or None,
            "new_type": _truncate(new_type, 32) or None,
        },
    )
    return int(getattr(res, "rowcount", 0) or 0) > 0


async def _recent_drift_fields(
    session, *, tenant_id: int, source_type: str, bill_type: str,
    change_type: str, days: int = _DRIFT_DEDUP_DAYS,
) -> set[str]:
    """
    查该 (租户, 平台, 单据类型) 下**最近 `days` 天**已落库过的漂移字段名。

    <p>用途就是「同一字段 7 天内只写一次」：removed / type_changed 在一次同步里可能
    每批都满足条件，不去重的话漂移表会被同一批噪音灌满 —— 而这张表的用途是
    "让人看一眼就知道源端哪里变了"，被噪音灌满等于没有。</p>

    <p>判据用 `last_seen`（removed/type_changed 行写入后不再刷新，等于"这条告警的
    最近一次落库时刻"）。改为按 `create_time` 判会让"历史行被 backfill 过"的库
    行为不一致，不值得。</p>
    """
    rows = (await session.execute(
        text("""
            SELECT DISTINCT field_name
              FROM sync_schema_drift
             WHERE tenant_id = :tenant_id
               AND source_type = :source_type
               AND bill_type = :bill_type
               AND change_type = :change_type
               AND COALESCE(last_seen, create_time) > now() - make_interval(days => :days)
        """),
        {
            "tenant_id": int(tenant_id),
            "source_type": _truncate(source_type, 32),
            "bill_type": _truncate(bill_type, 64),
            "change_type": change_type,
            "days": int(days),
        },
    )).scalars().all()
    return {str(r) for r in rows if r}


async def detect_removed_and_type_changed(
    session,
    *,
    tenant_id: int,
    source_type: str,
    bill_type: str,
    catalog: Dict[str, str],
    union: Dict[str, str],
    detail_union: Optional[Dict[str, str]] = None,
    detail_union_available: bool = False,
    detail_mapping_fields: Optional[Set[str]] = None,
) -> Dict[str, List[str]]:
    """
    用「目录」与「本批字段并集」对比，检出 removed 与 type_changed 并留痕。

    <p>判定规则（全部是**保守**的，宁可漏报不误报）：</p>
    <ul>
      <li><b>removed</b>：目录里有、并集里**完全没有**，且 7 天内没写过同字段的 removed。
          并集里有 → 说明它还在被返回，不判。</li>
      <li><b>type_changed</b>：两边都有、目录有 `data_type`、类型归一化后不同，
          且 7 天内没写过同字段的 type_changed。见 `_type_changed` 的三道闸。</li>
    </ul>

    <p>每个字段一个 SAVEPOINT：一个字段写失败不影响其它字段，也不影响调用方
    （added 的处理）之后的 commit。</p>

    Returns:
        `{"removed": [字段...], "type_changed": [字段...]}`
    """
    out: Dict[str, List[str]] = {"removed": [], "type_changed": []}
    if not catalog or not union:
        return out

    recent_removed = await _recent_drift_fields(
        session, tenant_id=tenant_id, source_type=source_type,
        bill_type=bill_type, change_type="removed")
    recent_type_changed = await _recent_drift_fields(
        session, tenant_id=tenant_id, source_type=source_type,
        bill_type=bill_type, change_type="type_changed")

    detail_union = detail_union or {}
    detail_mapping_fields = detail_mapping_fields or set()

    for name, old_type in catalog.items():
        new_hint = union.get(name)
        if new_hint is None:
            # ── removed ──
            # 目录历史上混入过「明细字段」（V11.753.0 从映射反推目录时没区分 scope），
            # 而本巡检只拿列表头行。字段在详情 body 里仍然存在 ⇒ 它不是"表头字段消失"。
            if name in detail_union:
                continue
            # 详情未拉全/该单据类型的详情 body 不带这个字段时，仍按映射声明兜底：
            # 只要它被明细映射消费，就不能当成“表头字段消失”（702 的 model/availableqty/phqty）。
            if name in detail_mapping_fields:
                continue
            # 拿不到详情时无法区分「表头字段真没了」和「它只是明细字段」，
            # 保守跳过 removed，宁可漏报也不制造一批假漂移。
            if not detail_union_available:
                continue
            if name in recent_removed:
                continue
            try:
                async with session.begin_nested():
                    if await _upsert_removed_drift(
                        session, tenant_id=tenant_id, source_type=source_type,
                        bill_type=bill_type, field_name=name, old_type=old_type,
                    ):
                        out["removed"].append(name)
                        recent_removed.add(name)
            except Exception as e:                  # noqa: BLE001 - 单字段失败不连累其它
                logger.debug("removed 漂移留痕失败（已跳过）type={} field={}: {}",
                             bill_type, name, e)
            continue

        # ── type_changed ──
        if name in recent_type_changed:
            continue
        if not _type_changed(old_type, new_hint):
            continue
        try:
            async with session.begin_nested():
                if await _upsert_type_changed_drift(
                    session, tenant_id=tenant_id, source_type=source_type,
                    bill_type=bill_type, field_name=name,
                    old_type=_norm_type(old_type), new_type=_norm_type(new_hint),
                ):
                    out["type_changed"].append(name)
                    recent_type_changed.add(name)
        except Exception as e:                      # noqa: BLE001 - 单字段失败不连累其它
            # 老库没跑 V11.761.0（缺 old_type/new_type 列）时走到这里：只 debug
            logger.debug("type_changed 漂移留痕失败（已跳过，请确认已执行 V11.761.0）"
                         "type={} field={}: {}", bill_type, name, e)

    return out


async def record_source_fields(
    tenant_id: int,
    source_type: str,
    bill_type: str,
    records: Optional[List[Dict[str, Any]]],
    scope: str = "HEADER",
    *,
    extra_header_records: Optional[Iterable[Dict[str, Any]]] = None,
    detail_records: Optional[Iterable[Dict[str, Any]]] = None,
    detail_mapping_fields: Optional[Set[str]] = None,
) -> int:
    """
    对比源端字段集合与目录表，把**新增字段**留痕到 `sync_schema_drift`。

    Args:
        tenant_id: 数据归属租户（与业务写入同一个 tenant_id，别用默认租户）
        source_type: 数据源类型（如 ql361）
        bill_type: 单据类型（如 604）
        records: 本批源记录（列表接口返回的单据头行）；空列表直接返回 0
        scope: 作用域。只有 HEADER 参与本巡检 —— DETAIL 的字段由明细分页单独处理，
               这里传别的值只做记录不做扫描（避免把明细字段报成表头漂移）

    Returns:
        本次**新发现**的字段数（0 = 无漂移 / 跳过 / 出错）

    ⚠️ 本函数**从不抛异常**：任何失败只写日志并返回 0。
       它跑在同步主链路上，漂移检测挂了也绝不能让这批单据同步失败。
    """
    try:
        if not records:
            return 0
        if not tenant_id or not source_type or not bill_type:
            logger.debug("字段漂移巡检跳过：tenant/source/bill 不全 ({}, {}, {})",
                         tenant_id, source_type, bill_type)
            return 0

        scope = (scope or "HEADER").upper()
        if scope != "HEADER":
            # 明细作用域暂不巡检（见上）；留一行 debug 便于排查"为什么没检出"
            logger.debug("字段漂移巡检跳过非 HEADER 作用域: scope={} type={}", scope, bill_type)
            return 0

        current = extract_field_names(records)
        if not current:
            return 0

        # 并集只算一次：added 用「首条列表记录」（保持原语义），
        # removed/type_changed 用「列表头 + 详情 header」的并集 ——
        # 详情 header 比列表多 300+ 个真实表头字段，不并进来会被误判成 removed。
        header_union = field_union(records)
        if extra_header_records:
            merged_header = dict(header_union)
            for name, hint in field_union(extra_header_records).items():
                prev = merged_header.get(name)
                if prev is None or (prev == "null" and hint != "null"):
                    merged_header[name] = hint
            header_union = merged_header

        # 明细 body 的字段集合：用于区分「表头字段消失」与「目录里混入的明细字段」。
        detail_union = field_union(detail_records) if detail_records else {}
        detail_union_available = bool(detail_union)

        # 并集为空说明这批记录结构异常（全不是 dict），此时**不做 removed 判定** ——
        # 拿空并集去比，会把目录里每个字段都判成"源端删了"。
        union = header_union

        factory = get_session_factory()
        async with factory() as session:
            known = await _known_fields(session, tenant_id, source_type, bill_type)
            new_fields = {k: v for k, v in current.items() if k not in known}
            added_count = 0

            for field_name, type_hint in new_fields.items():
                try:
                    # 同一保存点内两件事一起做：漂移留痕 + 目录补写。
                    # 若目录补写失败，漂移行也一起回滚 —— 宁可下次再报一次，
                    # 也不要出现「漂移记了但目录没补」导致每批都重复报。
                    async with session.begin_nested():
                        await _upsert_drift(
                            session,
                            tenant_id=tenant_id, source_type=source_type,
                            bill_type=bill_type, field_name=field_name,
                            sample=type_hint,
                        )
                        await _register_field(
                            session,
                            tenant_id=tenant_id, source_type=source_type,
                            bill_type=bill_type, field_name=field_name,
                            data_type=type_hint,
                        )
                    added_count += 1
                except Exception as e:  # noqa: BLE001 - 单个字段失败不连累其它字段
                    logger.debug("字段漂移留痕失败（已跳过）type={} field={}: {}",
                                 bill_type, field_name, e)

            # ── removed / type_changed（best-effort，任何失败都只 debug）──
            # 放在 added 之后：新字段已经补进目录，这一轮的目录是"最新"的；
            # 而 removed 判定要用 catalog（**本轮开始时**的目录 vs 并集），所以
            # 这里重新读一次目录，把刚补进去的新字段也算作已知 —— 否则同一批里
            # 刚 added 的字段会被立刻判成 removed（并集里当然有它，所以实际不会，
            # 但目录口径统一了以后逻辑更好推）。
            removed: List[str] = []
            type_changed: List[str] = []
            try:
                if union:
                    catalog = await _catalog_fields(session, tenant_id, source_type, bill_type)
                    detected = await detect_removed_and_type_changed(
                        session,
                        tenant_id=tenant_id, source_type=source_type,
                        bill_type=bill_type, catalog=catalog, union=union,
                        detail_union=detail_union,
                        detail_union_available=detail_union_available,
                        detail_mapping_fields=detail_mapping_fields,
                    )
                    removed = detected["removed"]
                    type_changed = detected["type_changed"]
            except Exception as e:  # noqa: BLE001 - 新检测挂了不能连累 added
                code = getattr(getattr(e, "orig", None), "pgcode", None) or getattr(e, "pgcode", None)
                if code in (_PG_UNDEFINED_TABLE, _PG_UNDEFINED_COLUMN):
                    logger.debug("漂移表缺列/缺表，跳过 removed/type_changed 检测"
                                 "（请执行 V11.758.0 + V11.761.0）: {}", e)
                else:
                    logger.warning("removed/type_changed 检测失败（不影响同步）: {}", e)

            if added_count or removed or type_changed:
                await session.commit()
            else:
                # 什么都没写：回滚掉只读事务，不占着快照/锁
                await session.rollback()

        if added_count:
            logger.warning(
                "源端字段漂移 [{}]: 发现 {} 个新增字段（已留痕，映射未接、数据不会落库）: {}",
                bill_type, added_count,
                ", ".join(list(new_fields)[:12]) + ("…" if len(new_fields) > 12 else ""),
            )
        if removed:
            logger.warning(
                "源端字段漂移 [{}]: 目录里有 {} 个字段在本批（前 {} 条）的字段并集里**完全没出现**，"
                "已记 removed（可能被源端删除/改名/按权限裁剪；7 天内同字段只记一次）: {}",
                bill_type, len(removed), _UNION_SAMPLE,
                ", ".join(removed[:12]) + ("…" if len(removed) > 12 else ""),
            )
        if type_changed:
            logger.warning(
                "源端字段漂移 [{}]: {} 个字段的类型与目录不一致，已记 type_changed: {}",
                bill_type, len(type_changed),
                ", ".join(type_changed[:12]) + ("…" if len(type_changed) > 12 else ""),
            )
        # 返回值保持历史语义：**本次新发现的新增字段数**（调用方按它打日志/告警）。
        # removed / type_changed 走各自的 WARNING，不改返回签名 —— 避免上游
        # （adapters/targets/ai_ready/adapter.py）把"3 个字段被删了"读成"3 个新字段"。
        return added_count

    except Exception as e:  # noqa: BLE001 - 巡检绝不影响同步
        code = getattr(getattr(e, "orig", None), "pgcode", None) or getattr(e, "pgcode", None)
        if code in (_PG_UNDEFINED_TABLE, _PG_UNDEFINED_COLUMN):
            # 老库没跑 V11.758.0：不是错误，直接跳过（每次同步只会多一行 debug）
            logger.debug("字段漂移表不存在，跳过巡检（请执行 V11.758.0）: {}", e)
        else:
            logger.warning("字段漂移巡检失败（不影响同步）: {}", e)
        return 0
