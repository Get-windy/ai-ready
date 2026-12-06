# -*- coding: utf-8 -*-
"""
源端删除对账（dry-run）—— 「源端少了的单号」只告警，绝不自动删本地数据。

## 为什么需要它

本引擎是**拉取式**同步：`fetch_page` 只会把源端**还在**的数据拉过来，源端被删除的
单据在下一次同步里就是"不再出现"——本地看不到、也没人告诉你。于是会出现这种局面：

* 源端作废/删除了一张单，本地业务表、应收应付、库存全部照旧按它算；
* 而且要等到有人手工核对报表才会发现，中间可能已经对完账、开过票。

生产级 iPaaS 的做法是补一条**低频「单号全集对账」**：定期把源端每类单据的**主键全集**
拉一遍，和本地 `sync_records.source_id`（= 源侧 billid，见
`adapters/targets/ai_ready/adapter.py` 的 `count_synced_records` 说明）做差集，
**只出报告、不改数据**。

## 硬约束（改动前必读）

════════════════════════════════════════════════════════════════════════
① **只读、绝不删改**：本模块**没有任何** INSERT / UPDATE / DELETE。
   差异只告警，人工确认后才处理 —— 要删也是人在业务系统里逐单确认后手工处理。
   理由：拉取式同步看到"源端没有这一条"的原因**远不止删除**：
     · 源端把单据**隐藏/权限收窄**了（别人的单、停用的账号）；
     · 源端**红冲**后原单在列表里消失（金额其实抵消了，不是丢单）；
     · 源端**报表口径变化**（`REPORT_PAGEID_BY_BILLTYPE` 那几类走的是报表接口，
       报表可能按状态过滤，见 ql361 适配器）；
     · 我们自己**只拉到了若干页**（`truncated` / 请求失败）。
   ？这四种情况里只有第一种该考虑删，且还得人工确认。自动删 = 把"看不见"当"不存在"，
   一旦判断错就是不可逆的数据损失（业务表删了可以重拉，但本地审核过、已开票、
   已对账的记录删了就没了）。
② **不打爆源站**：每类单据最多翻 `max_pages` 页（默认 50 页 × 200 条 = 1 万条/类，
   最多 5 类），翻不完就把 `truncated=true` 如实报出来 —— 宁可"这次没算全"，
   也不要为了算全把对方拖垮（对方被限流/封 IP，同步就全停了）。
③ **单类失败不整体失败**：登录失败才整体报错；某一类的翻页失败只写进该类结果的
   `error` 字段，其余类照常给结论 —— 对账是观测动作，不该变成又一个故障点。
════════════════════════════════════════════════════════════════════════

## 返回结构

```json
{
  "dryRun": true,
  "configId": 7,
  "tenantId": 2,
  "sourceType": "ql361",
  "generatedAt": "2026-12-07T10:00:00",
  "maxPages": 50,
  "pageSize": 200,
  "results": [
    {
      "billType": "601",
      "billTypeName": "销售出库单",
      "sourceCount": 112592,
      "localCount": 112590,
      "missingCount": 2,
      "missingSample": ["1393425168", "-1755"],
      "truncated": false,
      "sourceTruncated": false,
      "localTruncated": false,
      "error": null
    }
  ]
}
```

`missingCount` 的语义**只在 `truncated=false` 时才算准**：截断时源端只看到前 N 条，
本地多出来的自然都算"源端没有"，那不是删除，是没翻完。所以截断时
`missingSample` 仍会给（供人工看），但调用方必须以 `truncated` 为准，**不得据此删数据**。
"""
from __future__ import annotations

import asyncio
import json
import time
from datetime import datetime
from typing import Any, Dict, List, Optional, Set

from loguru import logger
from sqlalchemy import text

from .db import get_config_by_id, get_session_factory

# 一次对账最多覆盖几类单据（默认配置里最多 28 类，全翻一遍等于又跑一次全量同步）
MAX_BILL_TYPES = 5

# 本地 `source_id` 单次最多取多少条：截断时"缺失"同样算不准，如实标记
MAX_LOCAL_IDS = 200_000

# 翻页之间让一口气（秒）：对账是常驻调度能触发的动作，别和正常同步抢同一个出口 IP
PAGE_DELAY = 0.2

# 适配器把源记录主键放在哪些字段里（billid 优先 —— 红冲单与原单同单号不同 billid，
# 这是 `sync_records.source_id` 的取值口径，换成别的键对账就永远对不上）
_ID_KEYS = ("billid", "billId", "billID", "id", "Id", "ID")


def _norm_id(value: Any) -> Optional[str]:
    """
    把源侧/本地的主键统一成字符串形态，便于做集合差。

    <p>去空白、去 `.0`（JSON 里数字被转成 float 的情况，如 `1393425168.0`）。
    纯 `0` / 空串视为无效主键（部分报表行没给 id），返回 None，不参与差集 ——
    把一堆 `0` 当成同一条单据，会把"缺失数"算成 1 条，比不算还误导。</p>
    """
    if value is None:
        return None
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    s = str(value).strip()
    if not s or s in ("0", "None", "null", "undefined"):
        return None
    if s.endswith(".0") and s[:-2].lstrip("-").isdigit():
        s = s[:-2]
    return s


def _record_id(record: Dict[str, Any]) -> Optional[str]:
    """从源记录里取主键（billid 优先，其次 id）。"""
    for key in _ID_KEYS:
        if key in record:
            got = _norm_id(record.get(key))
            if got:
                return got
    return None


def _wanted_bill_types(config: dict, bill_type: Optional[str]) -> List[str]:
    """
    本次要对的单据类型。

    <p>入参优先（单独对某一类）；否则取配置的 `bill_types`，**最多 MAX_BILL_TYPES 类**。
    配置为空时退回适配器注册表的清单 —— 但要按注册表顺序取前 N 类，
    不能空跑后给一个"没发现问题"的假结论。</p>
    """
    if bill_type:
        return [str(bill_type)]
    raw = config.get("bill_types") or []
    if isinstance(raw, str):
        # 老数据/直连库手改可能把 JSON 存成字符串
        try:
            raw = json.loads(raw)
        except (json.JSONDecodeError, TypeError):
            raw = []
    types = [str(b) for b in raw if str(b).strip()]
    if not types:
        try:
            from adapters.sources import get_source_spec

            spec = get_source_spec(config.get("source_type") or "")
            types = list(spec.ordered_bill_types())
        except Exception as e:  # noqa: BLE001 - 取不到清单不该让对账整体失败
            logger.warning("对账：取数据源单据类型清单失败: {}", str(e)[:160])
            types = []
    return types[:MAX_BILL_TYPES]


async def _source_ids(
    source: Any,
    bill_type: str,
    max_pages: int,
    page_size: int,
) -> Dict[str, Any]:
    """
    翻页收集**源端**的主键全集（只读）。

    Returns:
        {"ids": set, "total": int|None, "truncated": bool, "pages": int, "error": str|None}
        `total` 是源系统自报的总数（只有第一页拿得到），用于判断"有没有翻完"。
    """
    ids: Set[str] = set()
    total: Optional[int] = None
    pages = 0
    error: Optional[str] = None
    has_more = True

    for page in range(max(0, max_pages)):
        try:
            # last_sync=None ⇒ 不带时间窗，拿的是**全量**口径（对账要比全集，
            # 增量窗口里的"缺失"是正常的、没有意义）
            payload = await source.fetch_page(bill_type, page=page, page_size=page_size,
                                              last_sync=None)
        except Exception as e:                      # noqa: BLE001 - 单类失败不整体失败
            error = f"{type(e).__name__}: {str(e)[:300]}"
            break

        if not isinstance(payload, dict):
            error = f"fetch_page 返回类型异常: {type(payload).__name__}"
            break

        records = payload.get("records") or []
        pages += 1
        if page == 0:
            try:
                total = int(payload.get("total") or 0)
            except (TypeError, ValueError):
                total = None

        for rec in records:
            if isinstance(rec, dict):
                rid = _record_id(rec)
                if rid:
                    ids.add(rid)

        has_more = bool(payload.get("has_more"))
        if not has_more or not records:
            break
        if page + 1 < max_pages:
            await asyncio.sleep(PAGE_DELAY)         # 翻页之间让一口气，别和正常同步抢出口

    # 截断判定：页数用完还有下一页，或已知总数比拿到的多
    truncated = bool(has_more and pages >= max_pages)
    if total is not None and len(ids) < total:
        truncated = True
    return {"ids": ids, "total": total, "truncated": truncated, "pages": pages, "error": error}


async def _local_ids(tenant_id: int, bill_type: str) -> Dict[str, Any]:
    """
    查**本地**已经落过库的源主键全集（`sync_records.source_id`）。

    <p>为什么数 `sync_records` 而不是业务主表：业务表按**单号** UPSERT，而 ql361 的
    红冲单与原单**共用单据号**，两张单在业务表里合法地合成一行 ⇒ 拿业务表对账
    永远对不上、且对不上是正常的（与 `count_synced_records` 同一口径）。
    `sync_records` 按 (tenant_id, source_name, source_id) 幂等落库，一比一对应源侧单据。</p>

    <p>⚠️ 只按 `tenant_id + bill_type` 过滤，**不按 config_id**：配置被删了重建、
    或换了账号重配时 config_id 会变，历史行仍属于这个租户的这批数据；
    带上 config_id 会把它们全算成"源端缺失"（假警报比不告警更糟）。</p>

    Returns:
        {"ids": set, "count": int, "truncated": bool, "error": str|None}
    """
    sql = text(
        """
        SELECT DISTINCT source_id
          FROM sync_records
         WHERE tenant_id = :tid AND bill_type = :bt
         LIMIT :lim
        """
    )
    try:
        async with get_session_factory()() as session:
            rows = (await session.execute(
                sql, {"tid": int(tenant_id), "bt": str(bill_type), "lim": MAX_LOCAL_IDS}
            )).fetchall()
    except Exception as e:                          # noqa: BLE001 - 本地查不到只影响这一类
        return {"ids": set(), "count": 0, "truncated": False,
                "error": f"{type(e).__name__}: {str(e)[:300]}"}

    ids = {i for i in (_norm_id(r[0]) for r in rows) if i}
    return {"ids": ids, "count": len(ids), "truncated": len(rows) >= MAX_LOCAL_IDS, "error": None}


async def reconcile_deleted(
    config_id: int,
    bill_type: str | None = None,
    max_pages: int = 50,
    page_size: int = 200,
    sample: int = 50,
) -> Dict[str, Any]:
    """
    源端删除对账（**dry-run，只读**）：找出"本地有、源端已不可见"的单据主键。

    <p><b>差异只告警，人工确认后才处理。</b>本函数不删、不改、不写任何一张表 ——
    它只把差集和结论（`truncated` / `error`）交给调用方去告警或人工核对。</p>

    Args:
        config_id: `sync_data_source.id`（必须是启用状态，停用的配置不允许连源站）
        bill_type: 只对某一类（如 "601"）；None = 按配置的 bill_types，最多 5 类
        max_pages: 每类最多翻多少页（防打爆源站），默认 50
        page_size: 每页条数，默认 200
        sample: `missingSample` 最多回几个主键（默认 50），够人工抽查即可

    Returns:
        见模块文档的返回结构。整体不会因单类失败而抛异常；
        只有「配置不存在 / 已停用 / 登录失败」这类前置条件问题才在 `error` 里整体返回
        （仍然**不抛异常**，由调用方的 HTTP 层决定状态码）。
    """
    started = time.monotonic()
    bill_type = (str(bill_type).strip() or None) if bill_type else None
    max_pages = max(1, int(max_pages or 50))
    page_size = max(1, min(int(page_size or 200), 500))   # 上限 500：再大也是给对方添堵
    sample = max(0, min(int(sample if sample is not None else 50), 500))

    base: Dict[str, Any] = {
        "dryRun": True,
        "configId": config_id,
        "tenantId": None,
        "sourceType": None,
        "generatedAt": datetime.now().isoformat(timespec="seconds"),
        "maxPages": max_pages,
        "pageSize": page_size,
        # 提醒字段：让消费方（Java/前端/告警）不用读代码也知道该怎么用这份报告
        "notice": "差异只告警，不自动删除；请人工确认后再处理",
        "results": [],
    }

    config = await get_config_by_id(int(config_id))
    if config is None:
        return {**base, "success": False, "error": f"同步配置不存在: {config_id}"}
    base["tenantId"] = int(config.get("tenant_id") or 0)
    base["sourceType"] = config.get("source_type")


    # 停用（status != 1）= 租户明确说了"别再连这个源"，对账也不该去登录。
    # 阶段（phase）这里**不拦**：对账是只读观测，阶段三只是"停止同步"，
    # 人工仍可能需要一份"源端还有哪些、本地还有哪些"的清单来收尾。
    if int(config.get("status") or 0) != 1:
        return {**base, "success": False,
                "error": "该同步已停用（status != 1），不允许连接源系统对账"}

    wanted = _wanted_bill_types(config, bill_type)
    if not wanted:
        return {**base, "success": False, "error": "没有可对账的单据类型（配置未启用任何 bill_type）"}
    base["billTypes"] = wanted

    from adapters.sources import create_source

    source = create_source(
        config["source_type"],
        username=config.get("source_username") or "",
        password=config.get("source_password") or "",
        base_url=config.get("base_url") or None,
        bill_types=None,     # 对账不受配置勾选影响：能不能拉由 fetch_page 自己判断
    )

    name_map: Dict[str, str] = {}
    try:
        try:
            from adapters.sources import get_source_spec

            name_map = dict(get_source_spec(config["source_type"]).bill_types or {})
        except Exception:                            # noqa: BLE001 - 只是缺个展示名
            name_map = {}

        try:
            await source.authenticate()
        except Exception as e:                       # noqa: BLE001 - 登录失败才整体失败
            logger.warning("对账：登录源系统失败 configId={}: {}", config_id, str(e)[:200])
            return {**base, "success": False,
                    "error": f"登录源系统失败: {type(e).__name__}: {str(e)[:300]}"}

        results: List[Dict[str, Any]] = []
        for bt in wanted:
            item: Dict[str, Any] = {
                "billType": bt,
                "billTypeName": name_map.get(bt, ""),
                "sourceCount": 0,
                "localCount": 0,
                "missingCount": 0,
                "missingSample": [],
                "truncated": False,
                "sourceTruncated": False,
                "localTruncated": False,
                "error": None,
            }
            logger.info("对账（dry-run）开始: configId={} billType={} maxPages={}",
                        config_id, bt, max_pages)

            src = await _source_ids(source, bt, max_pages, page_size)
            local = await _local_ids(int(config["tenant_id"]), bt)

            item["sourceCount"] = len(src["ids"])
            item["localCount"] = int(local["count"])
            item["sourceTruncated"] = bool(src["truncated"])
            item["localTruncated"] = bool(local["truncated"])
            item["truncated"] = bool(src["truncated"] or local["truncated"])
            item["sourceTotal"] = src["total"]
            item["sourcePages"] = src["pages"]

            errors = [e for e in (src.get("error"), local.get("error")) if e]
            if errors:
                item["error"] = "; ".join(errors)

            if not errors:
                # 差集：本地有、源端这一趟没看到。**绝不据此删除**，只报告。
                missing = sorted(local["ids"] - src["ids"])
                item["missingCount"] = len(missing)
                item["missingSample"] = missing[:sample]
                if src["truncated"] or local["truncated"]:
                    # 截断时"缺失"多半是"没翻完"，明确写进 error 而不是让人误读成删除
                    item["error"] = ("数据量超出本次对账窗口（源端截断={}, 本地截断={}），"
                                     "missingCount 仅供参考，不可据此判定删除"
                                     ).format(src["truncated"], local["truncated"])
            results.append(item)

        total_missing = sum(r["missingCount"] for r in results)
        # 只告警、不处理：日志里留痕，方便和告警系统/人工核对记录对上
        if total_missing:
            logger.warning(
                "对账（dry-run）发现源端差异: configId={} 共 {} 条本地有而源端不可见；"
                "**仅告警，未删除任何数据**，请人工确认（明细见 missingSample）",
                config_id, total_missing)
        else:
            logger.info("对账（dry-run）完成: configId={} 未发现差异（{} 类）",
                        config_id, len(results))

        return {
            **base,
            "success": True,
            "error": None,
            "totalMissing": total_missing,
            "elapsedMs": int((time.monotonic() - started) * 1000),
            "results": results,
        }
    finally:
        try:
            await source.close()
        except Exception:                            # noqa: BLE001 - 关连接失败不影响结果
            pass
