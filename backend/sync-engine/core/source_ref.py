"""
单据来源引用：文本单号 → 外键 id 的补全与巡检

业务口径
--------
外链同步把源单的「来源单号」写进业务表的**文本列** `source_order`
（源字段 `sourcebillcode` → 目标列候选 `source_order` / `source_bill_no` / `source_no`，
见 `adapters/mapping/ql361_mapping.py` 的 `COMMON_HEADER_FIELDS`）。
但业务表里的**外键列** `source_order_id` 没有任何字段映射来源，落库时恒为 NULL
（devdb 实测：`erp_sale_return_doc` 2326 行全为 NULL，其中 19 行有 `source_order`）。

文本列在页面上只能显示一串单号，要「点进去看源单」必须解析成 id。
本模块就是同步原则「**源单先于下游**」的落地：下游单（退货单/退货申请…）的来源
引用，在所有单据都同步完之后，由同步管线补成 FK。

为什么要先分流（不能只对一种单据解）
------------------------------------
`source_order` 是**多态文本**：同一列可能指向不同单据
（devdb 实测 `erp_sale_return_doc.source_order` 出现 `XSCKD-` 销售出库单
与 `XSTHSQD-` 销售退货申请单两种前缀）。不同单据落在不同表、单号列也不同，
所以按**单号前缀**路由到 `(目标表, 单号列)`，前缀表见 `SOURCE_NUMBER_ROUTES`。

未知前缀**不猜**：留空并计入悬空巡检，等人工确认后再登记路由
（宁可空着，也别挂错源单 —— 与 `NameResolver` 里「语义对不上就不写」同一口径）。

补全原则（additive & 安全）
---------------------------
- 只填 `source_order_id IS NULL` 的行；**已有引用绝不覆盖**。
- 只在**同租户**内匹配（`t.tenant_id = r.tenant_id`），绝不跨租户串号。
- 只匹配**已存在**的单据，绝不因补引用而创建单据。
- 匹配不到 = 悬空（源单还没同步进来 / 导入顺序错），交给巡检告警。
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Any, Dict, List, Optional, Tuple

import aiohttp
from loguru import logger
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from config import settings

from .db import get_session_factory

# 表名/列名来自本文件常量与 information_schema，插进 SQL 前仍做一次白名单校验
_IDENT_RE = re.compile(r"^[a-z_][a-z0-9_]*$")


@dataclass(frozen=True)
class SourceNumberRoute:
    """单号前缀 → 目标单据表的解析路由"""

    prefix: str
    table: str
    code_col: str
    label: str


# ══════════════════════════════════════════════════════════════════
# 单号前缀 → 目标表（前缀取自各表业务唯一键的**实际取值**，非猜测）
# ══════════════════════════════════════════════════════════════════
# 维护口径：目标表登记在 `adapters/targets/ai_ready/adapter.py` 的 `MAIN_UNIQUE_KEYS`
# 中，这里引用的 `code_col` 必须是该表的业务唯一键列，否则可能 UPDATE 到多条。
# 803/804/805/806（应收/应付增减）刻意不登记：它们的幂等键是 `source_id`（ql361 的
# billid），红冲单与原单**共用单据号**，按单号文本无法唯一定位，登记了会挂错源单。
SOURCE_NUMBER_ROUTES: Dict[str, SourceNumberRoute] = {
    r.prefix: r
    for r in [
        # ── 销售 ──
        SourceNumberRoute("XSCKD", "erp_sale_outbound", "outbound_no", "销售出库单"),
        SourceNumberRoute("XSCK", "erp_sale_outbound", "outbound_no", "销售出库单"),
        SourceNumberRoute("XSDD", "erp_sale_order", "order_no", "销售订单"),
        SourceNumberRoute("XSTHD", "erp_sale_return_doc", "return_doc_no", "销售退货单"),
        SourceNumberRoute("XSHHD", "erp_sale_exchange", "exchange_no", "销售换货单"),
        SourceNumberRoute("XSTHSQD", "erp_sale_return", "return_no", "销售退货申请单"),
        SourceNumberRoute("YDHD", "erp_sale_pre_order", "order_no", "预订货单"),
        SourceNumberRoute("LSD", "erp_retail_order", "retail_no", "零售单"),
        # ── 采购 ──
        SourceNumberRoute("CGRKD", "erp_purchase_inbound", "inbound_no", "采购入库单"),
        SourceNumberRoute("CGTHD", "erp_purchase_return", "return_no", "采购退货单"),
        SourceNumberRoute("CGDD", "erp_purchase_order", "order_no", "采购订单"),
        # ── 库存 ──
        SourceNumberRoute("DBD", "erp_stock_transfer", "transfer_no", "调拨单"),
        SourceNumberRoute("BSD", "erp_stock_damage", "damage_no", "报损单"),
        SourceNumberRoute("BYD", "erp_stock_overflow", "overflow_no", "报溢单"),
        SourceNumberRoute("CBTJD", "erp_stock_cost_adjust", "adjust_no", "成本调价单"),
        SourceNumberRoute("KCPDD", "erp_stock_take", "stock_take_no", "抽盘单"),
        SourceNumberRoute("QTCKD", "erp_stock_out", "stock_out_no", "其他出库单"),
        # ── 资金 / 财务 ──
        SourceNumberRoute("SKD", "erp_receipt", "receipt_no", "收款单"),
        SourceNumberRoute("FKD", "erp_payment", "payment_no", "付款单"),
        SourceNumberRoute("YHZKD", "erp_cash_transfer", "doc_no", "提现存现转款单"),
        SourceNumberRoute("YBFYD", "erp_expense_doc", "doc_no", "费用单"),
        SourceNumberRoute("QTSRD", "fin_other_income_doc", "doc_no", "其他收入单"),
    ]
}

# 源系统已删除、无法再同步回来的历史源单。
#
# 2026-12-03 巡检：`erp_sale_return_doc` 有 16 个（17 行）来源单号指向
# `XSTHSQD-*`（销售退货申请单），但 ql361 的 605 全量同步 `source_total=2`，
# 这些历史申请单在源系统已不存在。它们不是「导入顺序错」，重同步也补不回来；
# 继续按悬空告警只会每天刷一条 ERROR。
#
# 只登记**已核实源端不存在**的单号；不要凭推测往里加 —— 新出现的悬空仍要告警。
KNOWN_HISTORICAL_SOURCE_ORDERS: set[str] = {
    "XSTHSQD-20230323-001", "XSTHSQD-20230401-001", "XSTHSQD-20230405-001",
    "XSTHSQD-20230503-001", "XSTHSQD-20230627-001", "XSTHSQD-20230704-001",
    "XSTHSQD-20230709-001", "XSTHSQD-20230711-001", "XSTHSQD-20230727-001",
    "XSTHSQD-20230909-001", "XSTHSQD-20231210-001", "XSTHSQD-20231210-002",
    "XSTHSQD-20240102-001", "XSTHSQD-20240121-001", "XSTHSQD-20240426-001",
    "XSTHSQD-20240524-001",
}

# 告警通道：优先本模块专用 webhook，留空时复用死信告警通道（两者都是同步引擎的运维告警）。
_WEBHOOK_SETTING = "SOURCE_REF_ALERT_WEBHOOK"


def extract_source_prefix(value: Any) -> str:
    """
    取单号的**路由前缀**（大写）。

    ql361 单号有两种形态：
      · 带分隔：`XSTHSQD-20240809-001` → 取第一个 `-` 之前；
      · 无分隔：`XSCK202610040004`       → 取开头的连续字母（XSCK）。
    """
    if value is None:
        return ""
    v = str(value).strip().upper()
    if not v:
        return ""
    if "-" in v:
        return v.split("-", 1)[0]
    m = re.match(r"^[A-Z]+", v)
    return m.group(0) if m else ""


def describe_source_prefix(value: Any) -> Optional[SourceNumberRoute]:
    """单号 → 路由；前缀未登记时返回 None（绝不猜测所属单据）"""
    return SOURCE_NUMBER_ROUTES.get(extract_source_prefix(value))


# ── 内省 ──


async def _discover_ref_tables(session: AsyncSession) -> List[str]:
    """
    发现「可补引用」的业务表：同时具备 `source_order`（文本）、`source_order_id`
    （外键）、`tenant_id`、`id` 四列的表。按发现结果处理，将来新表只要带上这四列
    就自动纳入，无需改本模块。
    """
    rows = await session.execute(
        text(
            """
            SELECT c1.table_name
            FROM information_schema.columns c1
            JOIN information_schema.columns c2
              ON c1.table_schema = c2.table_schema AND c1.table_name = c2.table_name
            JOIN information_schema.columns c3
              ON c1.table_schema = c3.table_schema AND c1.table_name = c3.table_name
            JOIN information_schema.columns c4
              ON c1.table_schema = c4.table_schema AND c1.table_name = c4.table_name
            WHERE c1.table_schema = 'public'
              AND c1.column_name = 'source_order'
              AND c2.column_name = 'source_order_id'
              AND c3.column_name = 'tenant_id'
              AND c4.column_name = 'id'
            ORDER BY c1.table_name
            """
        )
    )
    return [
        t for t in (r[0] for r in rows.fetchall())
        if _IDENT_RE.match(t or "")
    ]


async def _table_columns(session: AsyncSession) -> Dict[str, set]:
    """public 表 → 列名集合（路由目标表存在性/列名核对用），一次查询缓存本次会话"""
    rows = await session.execute(
        text(
            "SELECT table_name, column_name FROM information_schema.columns "
            "WHERE table_schema = 'public'"
        )
    )
    out: Dict[str, set] = {}
    for table, col in rows.fetchall():
        out.setdefault(table, set()).add(col)
    return out


# ── 候选行 ──


async def _candidate_rows(
    session: AsyncSession,
    ref_table: str,
    tenant_id: Optional[int],
) -> List[Dict[str, Any]]:
    """取「来源单号有值、但引用为空」的行（这就是待补全 / 悬空的候选集）"""
    if not _IDENT_RE.match(ref_table):
        return []
    where = "source_order IS NOT NULL AND btrim(source_order) <> '' AND source_order_id IS NULL"
    params: Dict[str, Any] = {}
    if tenant_id:
        where += " AND tenant_id = :tid"
        params["tid"] = int(tenant_id)
    rows = await session.execute(
        text(f"SELECT id, tenant_id, source_order FROM {ref_table} WHERE {where}"),
        params,
    )
    return [dict(r) for r in rows.mappings().all()]


async def backfill_source_refs(tenant_id: Optional[int] = None) -> Dict[str, Any]:
    """
    引用完整性补全：把 `source_order` 文本按前缀分流解析成 `source_order_id`。

    只填空值、只匹配已有单据、同租户匹配。匹配不到的行保持为空，不计入错误
    （它们由 `scan_dangling_source_refs` 巡检告警）。

    Args:
        tenant_id: 只补某个租户；None = 全部租户

    Returns:
        {"updated": 更新行数, "unresolved": 未匹配到的候选数,
         "unknown_prefix": 前缀未登记数, "by_route": {路由前缀: 更新数},
         "unresolved_prefixes": {前缀: 未匹配数}}
    """
    stats: Dict[str, Any] = {
        "updated": 0,
        "unresolved": 0,
        "unknown_prefix": 0,
        "by_route": {},
        "unresolved_prefixes": {},
    }
    factory = get_session_factory()
    async with factory() as session:
        ref_tables = await _discover_ref_tables(session)
        if not ref_tables:
            return stats
        columns = await _table_columns(session)

        for ref_table in ref_tables:
            candidates = await _candidate_rows(session, ref_table, tenant_id)
            if not candidates:
                continue

            # 按前缀分组：同前缀才可能解析到同一张目标表
            groups: Dict[str, List[Tuple[int, str]]] = {}
            for row in candidates:
                prefix = extract_source_prefix(row["source_order"])
                groups.setdefault(prefix, []).append(
                    (int(row["tenant_id"]), str(row["source_order"]))
                )

            for prefix, pairs in groups.items():
                route = SOURCE_NUMBER_ROUTES.get(prefix)
                if route is None:
                    stats["unknown_prefix"] += len(pairs)
                    key = prefix or "(无前缀)"
                    stats["unresolved_prefixes"][key] = (
                        stats["unresolved_prefixes"].get(key, 0) + len(pairs)
                    )
                    continue
                if route.table not in columns or route.code_col not in columns[route.table]:
                    # 路由目标表/列不存在 = 配置问题，按未登记处理并留痕，不猜别的表
                    logger.warning(
                        "来源引用路由失效：{} 前缀 {} 指向的 {}.{} 不存在",
                        ref_table, prefix, route.table, route.code_col,
                    )
                    stats["unknown_prefix"] += len(pairs)
                    key = f"{prefix}(目标表缺失)"
                    stats["unresolved_prefixes"][key] = (
                        stats["unresolved_prefixes"].get(key, 0) + len(pairs)
                    )
                    continue

                for tid, source_no in sorted(set(pairs)):
                    result = await session.execute(
                        text(
                            f"""
                            UPDATE {ref_table} r
                            SET source_order_id = t.id
                            FROM {route.table} t
                            WHERE r.tenant_id = :tid
                              AND r.source_order = :so
                              AND r.source_order_id IS NULL
                              AND t.tenant_id = :tid
                              AND t.{route.code_col} = :so
                            """
                        ),
                        {"tid": tid, "so": source_no},
                    )
                    n = int(result.rowcount or 0)
                    if n:
                        stats["updated"] += n
                        stats["by_route"][route.label] = (
                            stats["by_route"].get(route.label, 0) + n
                        )
                    else:
                        # 源单还没同步进来（导入顺序错）→ 悬空，交给巡检
                        stats["unresolved"] += 1
                        stats["unresolved_prefixes"][prefix] = (
                            stats["unresolved_prefixes"].get(prefix, 0) + 1
                        )

        await session.commit()

    if stats["updated"] or stats["unresolved"] or stats["unknown_prefix"]:
        logger.info(
            "引用完整性补全: 补全 {} 行（{}）；未匹配 {} 行，前缀未登记 {} 行",
            stats["updated"],
            "、".join(f"{k} {v}" for k, v in stats["by_route"].items()) or "无",
            stats["unresolved"], stats["unknown_prefix"],
        )
    return stats


async def scan_dangling_source_refs(
    tenant_id: Optional[int] = None,
    limit: int = 200,
) -> Dict[str, Any]:
    """
    悬空来源单号巡检（**只读**）。

    检查「`source_order` 有值、但 `source_order_id` 仍为空」的行，并区分成因：
      · `resolvable`    —— 目标单据已在库，补全没跑到（应随下次同步自动消除）；
      · `dangling`      —— 目标单据不在库（源单未同步 / 导入顺序错，**唯一可观测的导入顺序错**）；
      · `unknown_prefix`—— 单号前缀未登记路由（需人工确认后补 `SOURCE_NUMBER_ROUTES`）；
      · `historical`    —— 源系统已删除的历史单（见 `KNOWN_HISTORICAL_SOURCE_ORDERS`，不计入告警）。

    Returns:
        {"candidates": 候选行数, "resolvable": n, "dangling": n, "unknown_prefix": n,
         "historical": n, "by_prefix": {前缀: 悬空数}, "details": [前 limit 条明细]}
    """
    out: Dict[str, Any] = {
        "candidates": 0, "resolvable": 0, "dangling": 0, "unknown_prefix": 0,
        "historical": 0, "by_prefix": {}, "details": [],
    }
    factory = get_session_factory()
    async with factory() as session:
        ref_tables = await _discover_ref_tables(session)
        if not ref_tables:
            return out
        columns = await _table_columns(session)

        # (target_table, code_col, tenant_id, source_no) → 是否存在，避免重复查询
        exists_cache: Dict[Tuple[str, str, int, str], bool] = {}

        for ref_table in ref_tables:
            candidates = await _candidate_rows(session, ref_table, tenant_id)
            for row in candidates:
                out["candidates"] += 1
                tid = int(row["tenant_id"])
                source_no = str(row["source_order"])
                prefix = extract_source_prefix(source_no)
                route = SOURCE_NUMBER_ROUTES.get(prefix)

                if route is None or route.table not in columns or route.code_col not in columns[route.table]:
                    out["unknown_prefix"] += 1
                    reason = "单号前缀未登记路由" if route is None else "路由目标表/列不存在"
                    out["by_prefix"][prefix or "(无前缀)"] = (
                        out["by_prefix"].get(prefix or "(无前缀)", 0) + 1
                    )
                else:
                    cache_key = (route.table, route.code_col, tid, source_no)
                    if cache_key not in exists_cache:
                        found = await session.execute(
                            text(
                                f"SELECT 1 FROM {route.table} "
                                f"WHERE tenant_id = :tid AND {route.code_col} = :so LIMIT 1"
                            ),
                            {"tid": tid, "so": source_no},
                        )
                        exists_cache[cache_key] = found.first() is not None
                    if exists_cache[cache_key]:
                        out["resolvable"] += 1
                        reason = "目标单据已在库，待下次补全"
                    elif source_no in KNOWN_HISTORICAL_SOURCE_ORDERS:
                        # 源系统已删除、重同步也补不回来的历史单：不参与告警。
                        out["historical"] += 1
                        reason = "源单已删除（历史数据，已确认）"
                    else:
                        out["dangling"] += 1
                        reason = "目标单据不在库（源单未同步/导入顺序错）"
                        out["by_prefix"][prefix] = out["by_prefix"].get(prefix, 0) + 1

                if len(out["details"]) < limit:
                    out["details"].append({
                        "table": ref_table,
                        "tenantId": tid,
                        "sourceOrder": source_no,
                        "prefix": prefix,
                        "prefixLabel": route.label if route else None,
                        "reason": reason,
                    })
    return out


async def _post_webhook(summary: str) -> None:
    """发送运维告警；未配置通道时只留日志，绝不阻断流程（与死信告警同口径）"""
    url = (getattr(settings, _WEBHOOK_SETTING, "") or settings.DEAD_LETTER_ALERT_WEBHOOK or "").strip()
    if not url:
        return
    payload = {
        "msgtype": "text",
        "text": {"content": summary[:2000]},
        "source": "ai-ready-sync-engine",
        "type": "dangling_source_ref",
    }
    try:
        timeout = aiohttp.ClientTimeout(total=10)
        async with aiohttp.ClientSession(timeout=timeout) as http:
            async with http.post(url, json=payload) as resp:
                if resp.status >= 300:
                    logger.error("来源引用巡检告警返回 {}: {}", resp.status, await resp.text())
                else:
                    logger.info("来源引用巡检告警已发送")
    except Exception as e:  # noqa: BLE001 - 告警通道故障不能影响巡检
        logger.error("来源引用巡检告警发送失败: {}", e)


# 上一次告警的状态签名。巡检每小时跑一次，而悬空行通常要等人工补数据才会变化；
# 旧实现每次都写一条 ERROR + 发一次 webhook，2026-10-30 实测同一批 17 行每小时
# 重复一条、持续两天。只在「告警内容变化」时上报，既保留信号又消除刷屏。
_last_dangling_alert_signature: Optional[str] = None


async def check_and_alert_dangling_source_refs(
    tenant_id: Optional[int] = None,
) -> Dict[str, Any]:
    """
    巡检并按需告警：悬空 / 前缀未登记 > 0 时告警（webhook 未配置则写 ERROR 日志）。

    Returns: `scan_dangling_source_refs` 的结果，附带 `alerted` 标记。
    """
    global _last_dangling_alert_signature

    result = await scan_dangling_source_refs(tenant_id=tenant_id)
    unresolved = int(result["dangling"]) + int(result["unknown_prefix"])
    result["alerted"] = False
    if unresolved <= 0:
        # 恢复后清空签名：同一批悬空行下次再出现时仍会重新告警。
        _last_dangling_alert_signature = None
        logger.debug(
            "来源引用巡检正常：候选 {} 行（可补 {} / 悬空 {} / 历史已删除 {} / 未登记前缀 {}）",
            result["candidates"], result["resolvable"],
            result["dangling"], result["historical"], result["unknown_prefix"],
        )
        return result

    detail = "；".join(
        f"{d['table']} {d['sourceOrder']}（{d['prefixLabel'] or d['prefix'] or '无前缀'}：{d['reason']}）"
        for d in result["details"][:10]
    )
    summary = (
        f"单据来源引用巡检告警：{unresolved} 行解析不到源单\n"
        f"候选 {result['candidates']} 行（可补 {result['resolvable']} / "
        f"悬空 {result['dangling']} / 前缀未登记 {result['unknown_prefix']}）\n"
        f"明细（前 10）：{detail}"
    )
    signature = f"{unresolved}|{detail}"
    if signature == _last_dangling_alert_signature:
        logger.debug("来源引用巡检告警状态未变化（{} 行），跳过重复上报", unresolved)
        return result
    _last_dangling_alert_signature = signature

    logger.error(summary)
    result["alerted"] = True
    await _post_webhook(summary)
    return result
