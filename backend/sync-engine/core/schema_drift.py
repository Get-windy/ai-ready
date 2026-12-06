"""
源端字段漂移巡检（sync_schema_drift）

【要解决的问题】源系统（ql361 等）新增字段时，`sync_field_mapping` 里没有对应行，
该字段在业务表里**静默丢失** —— 同步日志全绿、页面某列永远空着，没有任何地方
能看出「源侧多了字段、我们没接」。`sync_source_schema_field` 本来是专门用来对比
源侧字段清单的目录表（见 V11.753.0），但此前只有「人工点刷新」一个写入口，
日常同步**没人巡检**。

【本模块做什么】
  把某一批源记录（列表接口返回的单据头行）的字段集合，与目录表里该
  (source_type, bill_type, scope) 的已知字段集合比对：
    · 目录里没有的字段 = 漂移，写一行 `sync_schema_drift`（change_type='added'，
      唯一键冲突时只把 last_seen 刷新为 now()）；
    · 同时把新字段补进目录表（字段名 + 首次发现时间），下一次巡检就不再重复报。

【三条硬约束】
  1. **绝不影响同步**：本模块任何异常都被吞掉（debug/warning），一律返回 0。
     漂移是给人看的告警，不能变成同步的失败点 —— 所以这里不开事务去"修"业务数据，
     只做旁路留痕。
  2. **绝不写字段值明文**：`sample_value` 只放类型名（如 `str`/`int`/`dict`），
     源端字段可能是客户手机号、身份证号，落库即泄露。
  3. **老库自动降级**：`sync_schema_drift` 表不存在（没跑 V11.758.0）时直接跳过，
     只留一条 debug，不重试、不告警。
"""
from __future__ import annotations

from typing import Any, Dict, Iterable, List, Optional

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


async def record_source_fields(
    tenant_id: int,
    source_type: str,
    bill_type: str,
    records: Optional[List[Dict[str, Any]]],
    scope: str = "HEADER",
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

        factory = get_session_factory()
        async with factory() as session:
            known = await _known_fields(session, tenant_id, source_type, bill_type)
            new_fields = {k: v for k, v in current.items() if k not in known}
            if not new_fields:
                await session.rollback()
                return 0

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
                except Exception as e:  # noqa: BLE001 - 单个字段失败不连累其它字段
                    logger.debug("字段漂移留痕失败（已跳过）type={} field={}: {}",
                                 bill_type, field_name, e)

            await session.commit()

        logger.warning(
            "源端字段漂移 [{}]: 发现 {} 个新增字段（已留痕，映射未接、数据不会落库）: {}",
            bill_type, len(new_fields),
            ", ".join(list(new_fields)[:12]) + ("…" if len(new_fields) > 12 else ""),
        )
        return len(new_fields)

    except Exception as e:  # noqa: BLE001 - 巡检绝不影响同步
        code = getattr(getattr(e, "orig", None), "pgcode", None) or getattr(e, "pgcode", None)
        if code in (_PG_UNDEFINED_TABLE, _PG_UNDEFINED_COLUMN):
            # 老库没跑 V11.758.0：不是错误，直接跳过（每次同步只会多一行 debug）
            logger.debug("字段漂移表不存在，跳过巡检（请执行 V11.758.0）: {}", e)
        else:
            logger.warning("字段漂移巡检失败（不影响同步）: {}", e)
        return 0
