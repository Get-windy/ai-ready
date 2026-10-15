"""
同步编排器

核心编排逻辑，协调 SourceAdapter 和 TargetAdapter 完成数据同步。
支持全量同步和增量同步两种模式。

⚠️ **租户上下文是必传项**：管道必须知道「这批数据归属哪个租户、由哪条配置触发」，
才能让目标适配器正确盖章与记录日志。没有租户上下文的同步是不允许执行的。

工作流程:
1. 获取需要同步的单据类型列表
2. 对每个单据类型：
   a. 创建同步日志（写 sync_history，含 tenant_id / config_id）
   b. 分页拉取源数据
   c. 原始数据落 sync_records（幂等）
   d. 映射后写业务表（主表 + 明细表，全部盖目标租户）
   e. 完成同步日志
3. 返回同步结果统计
"""
from __future__ import annotations

import asyncio
import os
import time
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Dict, List, Optional

from loguru import logger

from .dead_letter import record_failure
from .source import SourceAdapter
from .target import TargetAdapter

from .mapper import DataMapper


@dataclass
class SyncResult:
    """单次同步结果"""

    bill_type: str
    bill_type_name: str
    sync_type: str  # "full" | "incremental"
    total_records: int = 0
    success_count: int = 0
    failed_count: int = 0
    biz_success: int = 0
    biz_failed: int = 0
    page_count: int = 0
    duration_seconds: float = 0.0
    error_messages: List[str] = field(default_factory=list)
    status: str = "pending"  # pending | running | success | failed | partial

    def to_dict(self) -> Dict[str, Any]:
        return {
            "bill_type": self.bill_type,
            "bill_type_name": self.bill_type_name,
            "sync_type": self.sync_type,
            "total_records": self.total_records,
            "success_count": self.success_count,
            "failed_count": self.failed_count,
            "biz_success": self.biz_success,
            "biz_failed": self.biz_failed,
            "page_count": self.page_count,
            "duration_seconds": round(self.duration_seconds, 2),
            "status": self.status,
            "error_messages": self.error_messages[:20],
        }


class SyncPipeline:
    """
    同步编排器

    Args:
        source: 数据源适配器
        target: 目标适配器
        tenant_id: **目标租户**（同步数据归属；来自 sync_data_source.tenant_id）
        config_id: 触发本次同步的 sync_data_source.id
        config_name: 配置显示名（写日志用）
        trigger_type: manual=手动 / cron=定时
        mapper: 数据映射器（可选，None 时透传原始数据）
        page_size: 每页记录数
        page_delay: 翻页间隔秒数（用于控制请求频率）
        max_retries: 每页最大重试次数
        retry_delay: 重试间隔秒数
    """

    def __init__(
        self,
        source: SourceAdapter,
        target: TargetAdapter,
        mapper: Optional[DataMapper] = None,
        *,
        tenant_id: int,
        config_id: int,
        config_name: str = "",
        mapping_profile: str = "default",
        trigger_type: str = "cron",
        page_size: int = 100,
        page_delay: float = 0.5,
        max_retries: int = 3,
        retry_delay: float = 2.0,
        verify_limit: int = 0,
    ):
        if tenant_id is None or int(tenant_id) <= 0:
            raise ValueError(
                "同步管道必须携带有效的 tenant_id（同步数据必须归属某个租户）"
            )
        self.source = source
        self.target = target
        self.mapper = mapper
        self.tenant_id = int(tenant_id)
        self.config_id = int(config_id)
        self.config_name = config_name or source.name
        # 该配置选的**字段映射方案**（`sync_data_source.mapping_profile`）。
        # 缺省 default = 平台通用映射 —— 不选方案时行为与改造前完全一致。
        self.mapping_profile = mapping_profile or "default"
        self.trigger_type = trigger_type
        self.page_size = page_size
        self.page_delay = page_delay
        self.max_retries = max_retries
        self.retry_delay = retry_delay
        # 验证模式（`sync_data_source.verify_limit > 0`）：每类单据最多同步这么多条，
        # 只跑第一页。开发验证阶段用它先看字段/明细对不对，不必动辄全量几万条：
        #   · 页大小就地压到 N ⇒ 第一页最多 N 条；
        #   · 不翻页（见 _sync_one）；
        #   · **不推进增量水位**（见 _sync_one 的 last_sync 与 adapter.get_last_sync_time）。
        self.verify_limit = max(0, int(verify_limit or 0))
        if self.verify_limit > 0:
            self.page_size = max(1, min(self.page_size, self.verify_limit))

    async def run_full_sync(
        self,
        bill_types: Optional[List[str]] = None,
    ) -> Dict[str, SyncResult]:
        """全量同步指定单据类型"""
        return await self._run_sync(bill_types, incremental=False)

    async def run_incremental_sync(
        self,
        bill_types: Optional[List[str]] = None,
    ) -> Dict[str, SyncResult]:
        """增量同步：只拉取上次成功同步之后发生变化的数据"""
        return await self._run_sync(bill_types, incremental=True)

    async def _run_sync(
        self,
        bill_types: Optional[List[str]],
        incremental: bool,
    ) -> Dict[str, SyncResult]:
        """通用同步入口"""
        sync_type = "incremental" if incremental else "full"
        logger.info(
            "开始{}同步: tenantId={}, configId={}, source={}",
            sync_type, self.tenant_id, self.config_id, self.source.name,
        )

        types_to_sync = await self._resolve_bill_types(bill_types)
        if not types_to_sync:
            logger.warning("没有需要同步的单据类型")
            return {}

        await self.target.init_storage()

        results: Dict[str, SyncResult] = {}

        for bill_type, bill_type_name in types_to_sync.items():
            logger.info("正在同步 [{}] {} ({})", bill_type, bill_type_name, sync_type)
            result = await self._sync_one(bill_type, bill_type_name, incremental)
            results[bill_type] = result

            await asyncio.sleep(self.page_delay)

        # ── 引用完整性补全阶段（管线末步，additive）──
        # 必须排在**所有单据类型之后**：`source_order` 指向的源单要先落库，
        # 下游单（如销售退货单引用销售退货申请单）才解析得出 `source_order_id` ——
        # 这正是同步原则「**源单先于下游**」。它不参与 `sync_stages` 排序，
        # 因此不会改动既有阶段顺序（含刻意压轴的 601）。
        await self._backfill_source_refs()

        self._log_summary(results, sync_type)
        return results

    async def _backfill_source_refs(self) -> None:
        """
        引用完整性补全（见 `core/source_ref.py`）。

        在每轮同步收尾时把 `source_order` 文本按前缀分流解析回 `source_order_id`：
        只填空值、只匹配已有单据、只在本租户内匹配。**补引用失败不影响同步结果**
        —— 已完成落库的单据不会因为这一步出错而回滚或标失败。
        """
        try:
            from .source_ref import backfill_source_refs

            stats = await backfill_source_refs(tenant_id=self.tenant_id)
            if stats.get("updated") or stats.get("unresolved") or stats.get("unknown_prefix"):
                logger.info(
                    "引用完整性补全 [tenant={}]: 补全 {} / 未匹配 {} / 前缀未登记 {}",
                    self.tenant_id, stats.get("updated", 0),
                    stats.get("unresolved", 0), stats.get("unknown_prefix", 0),
                )
        except Exception as e:  # noqa: BLE001 - 补引用不属于同步成败，绝不向上抛
            logger.warning("引用完整性补全失败（不影响本次同步）: {}", e)

    async def _resolve_bill_types(
        self,
        bill_types: Optional[List[str]],
    ) -> Dict[str, str]:
        """
        解析要同步的单据类型列表，并**按同步阶段排序**。

        排序不是"好看"：业务单据的 `customer_id` / `product_id` / `supplier_id` /
        `warehouse_id` 都是指向**资料表**的外键，资料（客户/商品/供应商/仓库）必须**先**同步 ——
        否则单据落库时这些外键只能解析成 0，表现为「订单里客户和商品都是空的」。

        阶段由注册表的 `sync_stages` 声明（见 `adapters/sources/__init__.py`）：
        目前 `master` 阶段为空（资料接口尚未实现），业务阶段内按业务链路排序
        （订单 → 出入库 → 退换 → 资金），保证将来资料落地后**声明即生效**。
        """
        supported = self.source.get_supported_bill_types()

        if bill_types is None:
            wanted: Dict[str, str] = dict(supported)
        else:
            wanted = {}
            for bt in bill_types:
                if bt in supported:
                    wanted[bt] = supported[bt]
                else:
                    logger.warning("单据类型 {} 不被数据源 {} 支持，跳过", bt, self.source.name)

        ordered: Dict[str, str] = {}
        for code in self._ordered_codes(supported):
            if code in wanted:
                ordered[code] = wanted[code]
        # 兜底：未登记阶段/未收录在注册表里的，排在最后但**仍然同步**
        # （缺省可用优于静默丢失 —— 静默跳过正是这次要消灭的缺陷类型）
        for bt, name in wanted.items():
            if bt not in ordered:
                ordered[bt] = name
                logger.warning("单据类型 {} 未登记同步阶段，排在最后执行", bt)

        if ordered:
            logger.info("同步顺序（资料在先、业务在后）: {}",
                        " -> ".join(f"{c}" for c in ordered))
        return ordered

    def _ordered_codes(self, supported: Dict[str, str]) -> List[str]:
        """取注册表声明的阶段顺序；注册表不可用时退回"按声明顺序"（不阻塞同步）"""
        try:
            from adapters.sources import SOURCE_REGISTRY

            spec = SOURCE_REGISTRY.get(self.source.name)
            if spec is not None:
                return spec.ordered_bill_types()
        except Exception as e:  # noqa: BLE001 - 顺序拿不到不该让同步失败
            logger.warning("读取同步阶段顺序失败，按声明顺序执行: {}", e)
        return list(supported.keys())

    async def _sync_one(
        self,
        bill_type: str,
        bill_type_name: str,
        incremental: bool,
    ) -> SyncResult:
        """同步单个单据类型"""
        result = SyncResult(
            bill_type=bill_type,
            bill_type_name=bill_type_name,
            # 验证模式单独记一个 sync_type：同步历史里能一眼区分，
            # 而且 `get_last_sync_time` 会排除它（否则验证会推进增量水位）
            sync_type="verify" if self.verify_limit > 0 else ("incremental" if incremental else "full"),
        )

        start_time = time.monotonic()
        sync_id: Optional[int] = None

        try:
            # 增量模式：取本租户 + 本配置 + 本单据类型的上次成功时间
            # 验证模式刻意**不看水位**：目的就是"从第 1 页拿 N 条样本看看对不对"，
            # 带上水位会变成"只拉我上次之后的新数据"，样本随水位漂移、验证不直观。
            last_sync: Optional[datetime] = None
            if incremental and self.verify_limit <= 0:
                last_sync_str = await self.target.get_last_sync_time(
                    tenant_id=self.tenant_id,
                    config_id=self.config_id,
                    source_name=self.source.name,
                    bill_type=bill_type,
                )
                if last_sync_str:
                    try:
                        last_sync = datetime.fromisoformat(last_sync_str)
                        logger.info("上次同步时间: {} ({})", last_sync_str, bill_type)
                    except ValueError:
                        logger.warning("解析上次同步时间失败: {}", last_sync_str)

            sync_id = await self.target.create_sync_log(
                tenant_id=self.tenant_id,
                config_id=self.config_id,
                config_name=self.config_name,
                source_type=self.source.name,
                sync_direction="inbound",
                sync_type=result.sync_type,
                bill_type=bill_type,
                bill_type_name=bill_type_name,
                trigger_type=self.trigger_type,
                # 本次抓取的**时间窗**：增量=上次成功时间；全量=None（不限起点）。
                # 记下来才能回答"这次覆盖了哪段"、也才能做分片累加核实（用户口径 2026-10-15）。
                sync_from=last_sync,
            )

            result.status = "running"

            # 断点续传（**只对全量**）：上次同一批没跑完就从断点继续，不再从头重拉 ——
            # 用户口径「前面批次同步过的不能再重复同步，因为大数据量的同步是一个缓慢的过程」。
            # 为什么只对全量做：增量本来就只拉"水位之后的新数据"，重来代价小；
            # 而全量拉几万条时从第 0 页重来，等于把前面拉过的整批白拉一遍。
            resume_page, already_synced = 0, 0
            if not incremental and self.verify_limit <= 0:
                resume_page, already_synced = await self.target.get_resume_point(
                    tenant_id=self.tenant_id,
                    config_id=self.config_id,
                    bill_type=bill_type,
                )
                if resume_page > 0:
                    logger.info(
                        "从断点继续 [{}]：第 {} 页起（前 {} 条已同步过，不重拉）",
                        bill_type, resume_page + 1, already_synced,
                    )
            # 续传时把"上次已同步的条数"计入本次结果，否则 records_synced 会小于 source_total，
            # 进度判定会永远停在"部分同步"（见 sync_history.source_total 的多指标核实口径）。
            result.success_count = already_synced

            # ⚠️ 源系统的页码是 **0-based**（ql361 的 reportparam.pagenumber 从 0 开始）。
            #    这里必须从 0 起步，否则会跳过第一页 —— 症状是「total 有值但一条没同步」
            #    （单据数少于 page_size 时，第 1 页恒为空，同步静默成功）。
            page = resume_page
            has_more = True
            total_reported: Optional[int] = None

            while has_more:
                logger.debug("拉取第 {} 页 [{}]", page + 1, bill_type)

                page_data = await self._fetch_page_with_retry(bill_type, page, last_sync)

                records = page_data.get("records", [])
                total = page_data.get("total", 0)

                if total_reported is None and total:
                    total_reported = int(total)

                if not records:
                    has_more = False
                    continue

                # 原始数据落 sync_records（按 tenant_id 隔离，幂等）
                success, failed, errors = await self.target.upsert_records(
                    tenant_id=self.tenant_id,
                    config_id=self.config_id,
                    bill_type=bill_type,
                    records=records,
                    source_name=self.source.name,
                    sync_id=sync_id,
                )

                # 写业务表（主表 + 明细表），tenant_id 由管道透传。
                # 明细必须来自详情接口：列表接口只返回单据头（无商品行），
                # 拿它当明细会写出「商品/数量/单价全空、整单金额错位进折扣列」的脏数据。
                detail_map = await self._fetch_details(bill_type, records)

                biz_ok, biz_fail, biz_errors = await self.target.import_to_business_tables(
                    tenant_id=self.tenant_id,
                    bill_type=bill_type,
                    records=records,
                    source_name=self.source.name,
                    details=detail_map,
                    # 映射是**数据驱动**的：按 (平台, 单据类型, 方案) 从 sync_field_mapping 表读，
                    # 表里没有才回退代码默认 —— 改映射不用改代码。
                    # `mapping_profile` = 配置里选的方案（default = 平台通用那套）。
                    mapping_profile=self.mapping_profile,
                )
                result.biz_success += biz_ok
                result.biz_failed += biz_fail
                if biz_errors:
                    result.error_messages.extend(f"[业务表] {e}" for e in biz_errors[:5])

                result.success_count += success
                result.failed_count += failed
                result.page_count += 1

                # 盖"还有数据在动"的时间戳 + 写进度（每页一次）。
                # 时间戳用于区分"还在同步"与"卡住了"（判据是有没有活动，不是跑了多久）；
                # pages_fetched / source_total 用于回答"是全量了还是只同步了一部分"。
                if sync_id is not None:
                    await self.target.touch_sync_activity(
                        sync_id,
                        pages_fetched=result.page_count,
                        source_total=total_reported,
                    )

                if errors:
                    result.error_messages.extend(errors[:10])

                # ⚠️ **不信源系统的 has_more / total，一律继续翻，翻到空页才算到底**
                #    （抓取的基本功：完整性只能由"自己翻完"证明，不能由被抓方一句话证明）。
                #
                # 2026-10-15 的实例：604 销售订单第一页返回 51 条（< page_size 100），
                # 源系统据此报 total=51 且 has_more=false，我们照着停了、还把它显示成"已全量"——
                # 而用户明确说"肯定不止这些"。**真相只能靠继续翻下一页去证伪。**
                #
                # 代价：每类单据多一次"空页"请求（很小）；收益：不再把"源系统说没了"
                # 当成"确实没了"。真正的结束由下面的 `if not records: has_more = False` 负责 ——
                # 也就是说，**只有真取到空页才停**。
                has_more = True
                if self.verify_limit > 0:
                    # 验证模式：只跑第一页（页大小已在 __init__ 里压到 <= verify_limit）
                    has_more = False

                if has_more:
                    page += 1
                    await asyncio.sleep(self.page_delay)

            # 源系统报告的总数优先（分页累加会把同一单据的明细行重复计数）
            if self.verify_limit > 0:
                # 验证模式写"实际处理数"：历史行显示 total=2964、success=10 会像失败，
                # 源总数只写进日志（用户看的是"这批样本对不对"）。
                logger.info(
                    "验证模式 [{}]: 本次仅同步前 {} 条（源共 {} 条）",
                    bill_type, result.success_count, total_reported,
                )
                result.total_records = result.success_count
            else:
                result.total_records = total_reported if total_reported is not None else result.success_count

            result.status = "success" if result.failed_count == 0 else "partial"
            await self.target.complete_sync_log(
                log_id=sync_id,
                status=result.status,
                total=result.total_records,
                success=result.success_count,
                failed=result.failed_count,
                error_detail="\n".join(result.error_messages[:50]),
            )

        except Exception as e:
            logger.error("同步 [{}] 失败: {}", bill_type, e)
            result.status = "failed"
            result.error_messages.append(str(e))

            # 落死信表：日志会滚走、容器会重建，失败必须有个可查、可重投的载体。
            # 写死信本身失败时只记日志，不能掩盖原始异常。
            try:
                await record_failure(
                    tenant_id=self.tenant_id,
                    config_id=self.config_id,
                    bill_type=bill_type,
                    error=str(e),
                    error_detail="\n".join(result.error_messages[:50]),
                )
            except Exception as de:
                logger.error("写死信失败（原始错误见上）: {}", de)

            if sync_id is not None:
                await self.target.complete_sync_log(
                    log_id=sync_id,
                    status="failed",
                    total=result.total_records,
                    success=result.success_count,
                    failed=result.failed_count,
                    error=str(e),
                    error_detail="\n".join(result.error_messages[:50]),
                )

        finally:
            result.duration_seconds = time.monotonic() - start_time

        return result

    async def _fetch_details(
        self,
        bill_type: str,
        records: List[Dict[str, Any]],
    ) -> Dict[str, Dict[str, Any]]:
        """
        逐单拉取**详情**（`getfulldata`），同时带回 header 与 body。

        **为什么必须单独拉**：列表接口 `getdatalist` 只给**单据头 97 个字段**；
        商品行（**每行 327 个字段**）只在详情的 `body` 里，
        而详情的 `header` 有 **435 个字段** —— 比列表行多出 300+ 个（结算方式名、
        配送方式、审核人、货位、各种金额细分…）。只取 body 会把 header 整块浪费掉。

        2026-09-28 之前拿列表行充当明细，导致明细表商品/数量/单价全空、
        整单金额因字段名巧合写进 `discount_amount` —— 这是**用错数据源**，
        不是"源系统没给明细"。

        成本：每单一次详情请求。迁移场景下这是必须的（要的就是完整数据），
        故沿用速率限制，并在单据之间留半个翻页间隔，避免翻页 + 详情叠加把源站打满。

        Returns:
            `{单号: {"header": {...}, "body": [明细行, ...]}}`；
            拉不到的单据不出现在结果里（主表退回列表行、明细表不写它）。
        """
        detail_map: Dict[str, Dict[str, Any]] = {}

        # ── 并发拉详情（2026-09-30 改）──
        # 原先是一条一条 `await`，每单约 0.66 秒纯等网络。905 会计凭证有 20.9 万条，
        # 实测 4.65 小时才跑 2.5 万条（11.9%）⇒ 全量要 39 小时，用户会以为"卡死了"。
        # 这里用信号量限并发（默认 8，可用环境变量调），既快又不会把源站打满。
        concurrency = int(os.environ.get("DETAIL_CONCURRENCY", "8"))
        sem = asyncio.Semaphore(max(1, concurrency))
        done = {"n": 0}

        async def _one(record: Dict[str, Any]) -> None:
            billcode = str(record.get("billcode") or record.get("billCode") or "")
            billid = record.get("billid") or record.get("billId")
            if not billcode or not billid:
                return
            async with sem:
                try:
                    detail = await self.source.get_bill_detail(bill_type, str(billid))
                    if detail:
                        # ⚠️ 索引用 **billid** 而不是 billcode：ql361 的红冲单与原单
                        # **共用单据号**（实测 804 的 YSKJS-20250420-001 有两行，
                        # billid 1393425168/-1755 与 1393424730/+1755）。
                        # 用 billcode 索引会让后拉的那张覆盖前一张，两张单只剩一份详情。
                        detail_map[str(billid)] = {
                            "header": detail.get("header") or {},
                            "body": detail.get("body") or [],
                        }
                except Exception as e:
                    logger.warning("拉取详情失败 [{} {}]: {}", bill_type, billcode, str(e)[:120])
                done["n"] += 1
                # 每 500 单报一次进度：大数据量下没有进度条，用户会以为卡死
                if done["n"] % 500 == 0:
                    logger.info("拉详情进度 [{}]: {}/{}", bill_type, done["n"], len(records))

        await asyncio.gather(*(_one(r) for r in records))

        if detail_map:
            n_rows = sum(len(v.get("body") or []) for v in detail_map.values())
            n_head = sum(1 for v in detail_map.values() if v.get("header"))
            logger.info(
                "已拉取详情: {} 单（含 header {} 单）/ {} 明细行（bill_type={}）",
                len(detail_map), n_head, n_rows, bill_type,
            )
        return detail_map

    async def _fetch_page_with_retry(
        self,
        bill_type: str,
        page: int,
        last_sync: Optional[datetime],
    ) -> Dict[str, Any]:
        """带重试的分页数据拉取"""
        last_error: Optional[Exception] = None

        for attempt in range(1, self.max_retries + 1):
            try:
                return await self.source.fetch_page(
                    bill_type=bill_type,
                    page=page,
                    page_size=self.page_size,
                    last_sync=last_sync,
                )
            except Exception as e:
                last_error = e
                if attempt < self.max_retries:
                    wait = self.retry_delay * attempt
                    logger.warning(
                        "第 {} 页拉取失败（第{}次重试，等待{}s）: {}",
                        page, attempt, wait, e,
                    )
                    await asyncio.sleep(wait)

        raise RuntimeError(
            f"第 {page} 页拉取失败，已重试 {self.max_retries} 次: {last_error}"
        ) from last_error

    def _log_summary(
        self,
        results: Dict[str, SyncResult],
        sync_type: str,
    ) -> None:
        """输出同步汇总日志"""
        total_time = sum(r.duration_seconds for r in results.values())
        total_success = sum(r.success_count for r in results.values())
        total_failed = sum(r.failed_count for r in results.values())
        failed_types = [bt for bt, r in results.items() if r.status == "failed"]

        logger.info("=" * 50)
        logger.info("{}同步完成汇总 (tenantId={})", sync_type, self.tenant_id)
        logger.info("  耗时: {:.1f}s", total_time)
        logger.info("  成功: {} 条", total_success)
        logger.info("  失败: {} 条", total_failed)

        for bt, r in results.items():
            logger.info(
                "  [{}] {}: {} 条 (成功={}, 失败={}, {:.1f}s)",
                r.status, bt, r.total_records,
                r.success_count, r.failed_count,
                r.duration_seconds,
            )

        if failed_types:
            logger.warning("  失败类型: {}", ", ".join(failed_types))

        logger.info("=" * 50)
