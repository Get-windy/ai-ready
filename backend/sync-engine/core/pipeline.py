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
from typing import Any, Dict, List, Optional, Tuple

import httpx
from loguru import logger

from .circuit import CircuitOpenError
from .dead_letter import record_failure
from . import pacing
from .quota import DailyBudgetExceeded, HourlyBudgetExceeded
from .risk_guard import RiskControlError
from .source import SourceAdapter
from .target import TargetAdapter

from .mapper import DataMapper


# ── 重试口径 ──
#
# 退避/可重试判定与数据源客户端**共用同一套实现**（`adapters/sources/ql361/client.py`）：
# 两层各写一套的话，调了一处的参数另一处没跟上，排查时看到的就是"有时候等 3 秒、
# 有时候等 30 秒"的玄学。这里只做延迟导入（适配器层依赖 core，顶层互导会成环）。
def _retry_helpers():
    from adapters.sources.ql361.client import (  # noqa: PLC0415 - 惰性导入避免循环依赖
        BACKOFF_BASE_SECONDS,
        BACKOFF_CAP_SECONDS,
        backoff_delay,
        wait_from_response,
    )

    return BACKOFF_BASE_SECONDS, BACKOFF_CAP_SECONDS, backoff_delay, wait_from_response


def _non_retryable_types():
    """
    「绝不可重试」的异常类型（惰性导入，避免 core ↔ adapters 的顶层循环依赖）。

    · `CircuitOpenError`   —— 熔断打开：快速失败是它的全部意义；
    · `RiskControlError`   —— 风控停机：continue 请求就是在给源站风控累积证据；
    · `DailyBudgetExceeded`—— 当日预算耗尽：重试变不出额度；
    · `HourlyBudgetExceeded`—— 每小时预算耗尽：重试同样变不出额度，
      只是把已满的小时窗口继续往前推，等下一个整点才是正解。

    导入失败时返回空元组：判定退化成"按原逻辑走"（宁可多一次重试，
    也不能因为一次 import 出错把整轮同步挡死）。
    """
    from .circuit import CircuitOpenError

    try:
        from .risk_guard import RiskControlError
    except Exception:                                   # noqa: BLE001 - 失败安全
        RiskControlError = ()                           # type: ignore[assignment]
    try:
        from .quota import DailyBudgetExceeded, HourlyBudgetExceeded
    except Exception:                                   # noqa: BLE001 - 失败安全
        DailyBudgetExceeded = ()                        # type: ignore[assignment]
        HourlyBudgetExceeded = ()                       # type: ignore[assignment]
    return (CircuitOpenError, RiskControlError, DailyBudgetExceeded, HourlyBudgetExceeded)


def _is_retryable(exc: BaseException) -> bool:
    """
    这个异常值不值得重试（判定与 client 层一致）：

    · 熔断打开 ⇒ 不重试；
    · 风控停机（`RiskControlError`）⇒ **不重试**，且必须原样上抛让人看到"需人工复位"；
      若在这里当成普通失败退避重试，等于风控已停、我们还在按间隔敲门；
    · 每日预算耗尽（`DailyBudgetExceeded`）⇒ **不重试**，今天的额度不会因为重试变多；
    · 每小时预算耗尽（`HourlyBudgetExceeded`）⇒ **不重试**，本小时的额度同理，
      等下一个整点窗口才是正解；
    · 429/503、其它 5xx、超时、连接错误 ⇒ 重试；
    · 业务 4xx（400/403/404/422…）、认证错误、解析错误 ⇒ 不重试。
    """
    from .circuit import CircuitOpenError

    if isinstance(exc, CircuitOpenError):
        return False
    # 风控 / 日预算 / 小时预算：惰性导入后按类型判断（导入失败时该分支自然失效）
    for cls in _non_retryable_types():
        if isinstance(cls, tuple):                      # 导入失败占位
            continue
        if isinstance(exc, cls):
            return False
    if isinstance(exc, httpx.HTTPStatusError):
        status = int(exc.response.status_code)
        return status in (429, 503) or 500 <= status <= 599
    if isinstance(exc, httpx.TransportError):
        return True
    # 非 HTTP 异常（适配器自己包装的 RuntimeError / QLAuthError 等）：
    # 保持原有的"一律可重试"判定，不改变既有行为。
    return True


def _error_kind(exc: BaseException) -> str:
    """错误分类标签，只用于日志（熔断/风控/日预算/小时预算/429/5xx/超时/业务/其它）"""
    from .circuit import CircuitOpenError

    if isinstance(exc, CircuitOpenError):
        return "熔断打开"
    for cls in _non_retryable_types():
        if isinstance(cls, tuple):
            continue
        if isinstance(exc, cls):
            # 三类语义异常的标签分开写：排障时一眼就知道"该等人复位"、"等明天"
            # 还是"等下一个整点"
            if cls.__name__ == "RiskControlError":
                return f"风控停机（不可重试，需人工复位：{getattr(exc, 'reason', '') or '-'}）"
            if cls.__name__ == "HourlyBudgetExceeded":
                return ("每小时预算耗尽（不可重试，等下一个整点窗口"
                        "或调大 SYNC_HOURLY_BUDGET）")
            return "每日预算耗尽（不可重试，等次日额度或调大 SYNC_DAILY_BUDGET）"
    if isinstance(exc, httpx.HTTPStatusError):
        status = int(exc.response.status_code)
        if status in (429, 503):
            return f"HTTP {status}（限流/暂不可用）"
        if 500 <= status <= 599:
            return f"HTTP {status}（服务端错误）"
        return f"HTTP {status}（业务错误，不重试）"
    if isinstance(exc, httpx.TransportError):
        return f"传输层错误（{type(exc).__name__}）"
    return f"其它错误（{type(exc).__name__}）"



# ── 暂停开关（模块级）──
#
# 用户口径（2026-10-15）：「能不能有暂停同步功能！比如当前新开发的功能不重启应用不上，
# 重启会不会丢失或者损坏当前的同步节奏」。
#
# 暂停的语义（用户 2026-10-15，两句话合起来才是完整的）：
#   ①「把当前正在同步的单据**完整同步并走完所有流程**，但**剩下的记录以后就不再同步**」
#      ⇒ 停点必须在**页边界**：一页里所有单据（含明细、图片、业务表写入）全部处理完
#        才检查暂停，绝不半路撂下一个处理到一半的单据；本次到此为止，不再往下拉。
#   ②「点击暂停以后要**记录暂停点信息**…**保证重启以后续传**」
#      ⇒ 进度（pages_fetched）要落库，下次同步**从暂停点接着跑**（见 get_last_full_progress）。
#   合起来：暂停 = 优雅停车 + 记断点。重启应用安全（不留假"执行中"），
#   重启后点「立即同步」自动从暂停点续传。
#
#   注：暂停状态是**进程内存**，重启引擎自然清零 —— 所以重启后点同步不会被它挡住。
#
# ⚠️ **作用域（本次改造）**：暂停不再是「一个进程级布尔」—— 那等于暂停一个租户就把
#    所有租户一起停了。现在统一走 `core/pause.py` 的暂停注册表：
#      · 带 `config_id` ⇒ 只停这一条配置；
#      · 不带 `config_id` ⇒ 停全部（兼容原有的全局语义）。
#    本模块保留 `is_paused(config_id=...)` / `set_paused()` 这两个入口，是为了不惊扰
#    既有调用方（它们的行为语义不变），内部实现全部委托给注册表。
#
# ⚠️ **不在本次范围**：多副本之间的 DB 抢占、暂停是否跨副本生效、作业排队与公平调度，
#    都是**后续**的并发调度改造；此处只是进程内的按配置暂停。
from . import pause as pause_registry


def set_paused(paused: bool, config_id: Optional[int] = None) -> None:
    """
    暂停/继续对外同步（见 api_server 的 pause / resume 端点）。

    Args:
        paused: True=暂停，False=继续
        config_id: 只作用于这一条配置；None ⇒ 全局（兼容旧行为）
    """
    if paused:
        pause_registry.pause(config_id)
    else:
        pause_registry.resume(config_id)


def is_paused(config_id: Optional[int] = None) -> bool:
    """
    当前是否应该停下（pipeline 只在**页边界**调用）。

    - 传 `config_id`：全局暂停 **或** 该配置被单独暂停 ⇒ True；
    - 不传：只看全局暂停（旧调用方的口径）。
    """
    return pause_registry.is_paused(config_id)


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
        verify_limit: 验证同步条数（>0 时每类只跑第一页 N 条，且不推进增量水位）
        force: 强制重拉（True 时全量同步不跳过"上次已完整同步"的类型；见 self.force）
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
        force: bool = False,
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
        # **强制重拉**：默认 False = 已完整同步过的单据类型在下次全量时**跳过**，
        # 避免"重启系统后重新同步把前次同步的又跑了一遍"（用户 2026-10-15 报障）。
        # 只有用户显式点「重跑这条」（同步历史行内按钮）时才置 True —— 那时他要的是
        # "这一条重新从头拉一遍"，而不是"再同步一轮"。见 _sync_one 的三种跑法判定。
        self.force = bool(force)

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

            # 每跑完一类就推进 job 的「已完成步骤数」，让页面能显示"第几步/共几步"
            # （原先只有内存 _JOBS 且不含步骤粒度）。写失败不影响同步。
            try:
                from .job_recorder import current_job_id, update_job_progress

                jid = current_job_id()
                if jid:
                    await update_job_progress(
                        tenant_id=self.tenant_id, job_id=jid,
                        finished_steps=len(results),
                        records={
                            "records_synced": sum(r.success_count for r in results.values()),
                            "records_total": sum(r.total_records for r in results.values()),
                        },
                    )
            except Exception as e:  # noqa: BLE001
                logger.debug("更新运行进度失败（不影响同步）: {}", e)

            # 暂停了就**不再往下一个单据类型走**：本次到此为止，
            # 下次同步会从各自类型的断点（pages_fetched）接着跑。
            # ⚠️ 按**本条配置**判定：别的租户/配置被暂停不该把我这条也停了。
            if is_paused(self.config_id):
                logger.warning(
                    "配置 {} 已暂停（{}），其余单据类型本次不再同步（断点已记录，下次续传）",
                    self.config_id, pause_registry.pause_reason(self.config_id),
                )
                break

            # 翻页间隔也过一遍流量整形（`core/pacing.page_delay`）：档位是 fast 时可能
            # 完全不等，conservative 时会在基准值上再加一段退让。基准值仍取 self.page_delay，
            # 所以 pacing 不可用时行为与改造前一致。
            await asyncio.sleep(pacing.page_delay(self.page_delay))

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
            # ── 第 1 步：决定本次这一类**跑不跑、怎么跑** ──
            #
            # 这一步必须排在 create_sync_log **之前**：核对结果可能把本次从"全量"改成"增量"，
            # 而 sync_type 和抓取时间窗（sync_from）都是写进那条日志的内容。
            #
            # 用户口径（2026-10-15）：「以前同步过的应该是**先核对这个类型的单据总数对不对**，
            # 对了就跳过，不对就增量更新。」
            #
            # ⚠️ 这是对"只看 sync_history 里 status='success' 就跳过"的修正 ——
            # 那种判据只说得清"上次拉完了"，说不清"源系统没有新数据"：
            # 昨天 51 条、今天源侧变 60 条，光看状态就会把新增的 9 条静默漏掉。
            # 所以跳过之前**先向源系统问一次总数**，与**已落库条数**（`sync_records`）对账。
            # 代价是每个类型 1 次请求（page_size=1，只取返回里的 total）；
            # 相比省掉整批重拉（几千次请求），这是最划算的一笔开销。
            #
            # 对账为什么数 `sync_records` 而不是业务主表：业务表按**单号** UPSERT，
            # 而 ql361 红冲单与原单**共用单据号**，两张单在业务表里合法地合成一行
            # ⇒ 拿业务表对账永远对不上，且对不上是正常的（602 源报 3021、业务表 2339）。
            # `sync_records` 按 billid 幂等落库，一比一对应源侧单据数。
            #
            # ⚠️ 本核对的**局限**（别把它当万能）：它对的是"源系统自己报的 total"，
            # 源侧少报（实测 604 销售订单只报 51 条、第二页就空）时这里查不出来。
            # 要证伪源侧的 total，只能靠**按年切片累加**（同步历史行内的「核对总数」按钮，
            # 见 api_server.verify_counts）—— 那个动作每个类型要打十来年，太贵，
            # 不能塞进每次同步的常规路径。
            #
            # 另：为什么原先会"把已同步的整批重跑一遍" —— 旧判据只查
            # `status IN ('failed','paused')`，**成功同步过的类型查不到断点**，
            # 于是落到"从第 0 页整批重来"的默认分支。用户报障原文：
            # 「停止同步重启系统以后重新同步把前次同步的又跑了一遍」，
            # 实证：销售退货单 18:25 成功 3021 条 / 31 页，20:07 又「同步中 0 / 3021」。
            resume_page, already_synced = 0, 0
            skip_reason: Optional[str] = None
            recon_note: Optional[str] = None

            if not incremental and self.verify_limit <= 0:
                last_status, last_pages, last_synced, last_total = \
                    await self.target.get_last_full_progress(
                        tenant_id=self.tenant_id,
                        config_id=self.config_id,
                        bill_type=bill_type,
                    )

                if last_status in ("failed", "paused") and last_pages > 0:
                    # 有有效断点 ⇒ 从断点接着跑（这里**不必**再核对总数：
                    # 这趟本来就没跑完，接着跑就是最优解）。
                    #
                    # ⚠️ "已同步多少条"取**真实落库数**（`sync_records`），不取 history 里那列
                    # `records_synced`：中断留下的那列可能是 0（旧版本只在"正常结束"时才写它，
                    # 见 touch_sync_activity 的说明），拿 0 当基数会让最终结果少算一大截 ——
                    # 收款单中断在 169 页、实际已落库 17000 条，显示成"成功 0 + 本次"就错了。
                    already_synced = await self.target.count_synced_records(
                        tenant_id=self.tenant_id, config_id=self.config_id, bill_type=bill_type)
                    if already_synced is None:
                        already_synced = last_synced
                    resume_page = last_pages
                    logger.info(
                        "从断点继续 [{}]：第 {} 页起（前 {} 条已落库，不重拉）",
                        bill_type, resume_page + 1, already_synced,
                    )
                elif last_status == "success" and last_pages > 0 and not self.force:
                    # **先核对**：源系统说这类有多少条 vs 我们已经拉下来多少条
                    src_total = await self._count_source_bills(bill_type)
                    synced_rows = await self.target.count_synced_records(
                        tenant_id=self.tenant_id, config_id=self.config_id, bill_type=bill_type)

                    if src_total is not None and synced_rows is not None and src_total == synced_rows:
                        skip_reason = f"源报告 {src_total} 条、已落库 {synced_rows} 条，一致"
                    elif src_total is None or synced_rows is None:
                        # 核对取不到数（源侧异常 / 本地查询失败）⇒ **不能**因为
                        # "取不到"就去重拉几万条，退回原先的判据（上次已完整同步过 ⇒ 跳过）。
                        skip_reason = (f"上次已完整同步 {last_synced} 条"
                                       f"（本次核对取不到数：源 {src_total} / 已落库 {synced_rows}）")
                    else:
                        # **不一致 ⇒ 不跳过，改走增量**：差异绝大多数来自源侧新增的单据，
                        # 增量（水位之后）正好覆盖它们，比整批重拉省几个数量级。
                        # 若增量补不齐（例如上次本身漏抓了老数据），用户可在「同步历史」
                        # 点该行的「重跑」强制全量 —— 那时 force=true，不再走这条判定。
                        incremental = True
                        recon_note = (f"核对不一致：源报告 {src_total} 条、已落库 {synced_rows} 条"
                                      f" ⇒ 本次改为增量拉取")
                        logger.warning("[{}] {}", bill_type, recon_note)

            # 核对可能把本次从"全量"改成"增量"，日志的 sync_type 要跟着改
            # （verify 模式单列，不动）
            if result.sync_type != "verify":
                result.sync_type = "incremental" if incremental else "full"

            # 增量（含"核对不一致后改走增量"）：取本租户 + 本配置 + 本单据类型的上次成功时间。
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

            # 回看重叠统一放在编排层：任何源适配器都生效，而不是只有 ql361 自己减。
            # 宁可重复拉（写入是幂等 upsert），也不能因源端秒级/时区误差漏单。
            if last_sync is not None:
                try:
                    from datetime import timedelta
                    from config import settings
                    overlap = max(0, int(getattr(settings, "SYNC_WATERMARK_OVERLAP_MIN", 15)))
                    if overlap:
                        last_sync = last_sync - timedelta(minutes=overlap)
                        logger.info("增量回看重叠 {} 分钟，实际起点: {}", overlap, last_sync)
                except Exception:  # noqa: BLE001 - 配置缺失不能影响同步
                    pass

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

            if skip_reason is not None:
                # **跳过也要留痕**（写一条 status='skipped'）：用户点过这次同步，
                # 就该看得到"这一类为什么没跑" —— 否则界面会像卡住了。
                result.status = "skipped"
                result.total_records = last_total or last_synced
                result.success_count = last_synced
                result.duration_seconds = time.monotonic() - start_time
                await self.target.complete_sync_log(
                    log_id=sync_id,
                    status="skipped",
                    total=result.total_records,
                    success=last_synced,
                    error=f"本次跳过：{skip_reason}；"
                          "如需重新拉一遍，请在「同步历史」点该行的「重跑」",
                )
                logger.info("跳过 [{}]：{}", bill_type, skip_reason)
                return result

            # 续传时把"上次已同步的条数"计入本次结果，否则 records_synced 会小于 source_total，
            # 进度判定会永远停在"部分同步"（见 sync_history.source_total 的多指标核实口径）。
            result.success_count = already_synced

            # ⚠️ 源系统的页码是 **0-based**（ql361 的 reportparam.pagenumber 从 0 开始）。
            #    这里必须从 0 起步，否则会跳过第一页 —— 症状是「total 有值但一条没同步」
            #    （单据数少于 page_size 时，第 1 页恒为空，同步静默成功）。
            page = resume_page
            has_more = True
            total_reported: Optional[int] = None

            # ── 增量水位采样（本批记录里源端更新时间的最大值）──
            # 为什么用「源端更新时间」而不是「同步开始时间」：用开始时间当水位，
            # 同步过程中源端新增/修改的单据（其更新时间晚于开始时间、但本次没拉到）
            # 会被永久划到下次增量窗口之外 —— 这就是"漏数据"。
            # 只有本批**零失败**（status=success）才会拿它推进水位（见下方调用点）。
            batch_watermark: Optional[datetime] = None

            while has_more:
                # 暂停检查（**页边界**）：收到暂停就先收尾这一批，而不是被硬中断 ——
                # 页内断会留下对不上的进度，而 `pages_fetched` 正是续传要用的断点。
                # 判定按**本条配置**（全局暂停 或 本配置被单独暂停 都算停），
                # 所以"暂停租户 A"不再连带停掉租户 B。
                if is_paused(self.config_id):
                    # 走到这里说明**整页已处理完**（列表落库 + 明细 + 图片 + 业务表都做完了），
                    # 停在页边界 = 满足"当前单据完整走完所有流程"。
                    # 已完成页的进度（pages_fetched / records_synced）在上一次循环里已经
                    # `touch_sync_activity` 落库，所以这里只管把这条 history 收口为 paused。
                    logger.warning(
                        "收到暂停请求（{}）：[{}] 第 {} 页已完整处理，就此停下"
                        "（本次成功 {} 条；已记录断点，重启后点「立即同步」从这里续传）",
                        pause_registry.pause_reason(self.config_id),
                        bill_type, result.page_count, result.success_count,
                    )
                    result.status = "paused"
                    await self.target.complete_sync_log(
                        log_id=sync_id,
                        status="paused",
                        total=result.total_records,
                        success=result.success_count,
                        failed=result.failed_count,
                        error_detail="用户暂停：当前页已完整处理完；断点已记录，"
                                     "下次同步从该页续传",
                    )
                    return result

                logger.debug("拉取第 {} 页 [{}]", page + 1, bill_type)

                page_data = await self._fetch_page_with_retry(bill_type, page, last_sync)

                records = page_data.get("records", [])
                total = page_data.get("total", 0)

                if total_reported is None and total:
                    total_reported = int(total)

                if not records:
                    has_more = False
                    continue

                # ── 完结单详情跳过（用户口径 2026-12-06：完结单不会改，除非红冲）──
                # 终态单据 + 上次详情已成功 + 列表行指纹未变 ⇒ 详情没变，
                # 本轮不拉详情、也不重复写业务表；红冲会改变列表字段/状态 ⇒ 指纹变 ⇒ 仍会拉。
                # 仅在**增量**同步启用；手动全量/强制重跑不跳过。
                skipped_detail_ids: set[str] = set()
                if incremental and not self.force:
                    try:
                        skipped_detail_ids = await self.target.get_detail_skip_ids(
                            tenant_id=self.tenant_id,
                            source_name=self.source.name,
                            bill_type=bill_type,
                            records=records,
                        )
                    except Exception as e:  # noqa: BLE001 - 优化失败不能挡住同步
                        logger.debug("完结单详情跳过判定失败（不影响同步）: {}", str(e)[:160])

                need_detail_records = [
                    r for r in records
                    if self.target._extract_source_id(r) not in skipped_detail_ids
                ]
                if skipped_detail_ids:
                    logger.info(
                        "完结单详情跳过 [{}]: 本页 {} 条，按指纹跳过 {} 条详情",
                        bill_type, len(records), len(records) - len(need_detail_records),
                    )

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
                detail_map = await self._fetch_details(bill_type, need_detail_records)

                biz_ok, biz_fail, biz_errors = await self.target.import_to_business_tables(
                    tenant_id=self.tenant_id,
                    bill_type=bill_type,
                    records=need_detail_records,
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

                # 详情+业务表都成功，才把“已同步详情”标记落地；失败的下轮会重拉。
                if need_detail_records and biz_fail == 0:
                    try:
                        # 只有**详情确实拉到了**的单才标记；详情失败的不能标记，
                        # 否则下轮会被误判成“已同步”而永远不再拉详情。
                        synced_ids = [
                            self.target._extract_source_id(r) for r in need_detail_records
                        ]
                        synced_ids = [i for i in synced_ids if i and i in detail_map]
                        await self.target.mark_detail_synced(
                            tenant_id=self.tenant_id,
                            source_name=self.source.name,
                            bill_type=bill_type,
                            source_ids=synced_ids,
                        )
                    except Exception as e:  # noqa: BLE001 - 标记失败只影响下轮是否重拉
                        logger.debug("详情已同步标记写入失败（不影响同步）: {}", str(e)[:160])

                result.success_count += success
                result.failed_count += failed
                result.page_count += 1

                # 采样本页记录的源端更新时间，取整批最大值（见上方 batch_watermark 说明）。
                # 只采样**从源侧拿到的原始行**，不做任何推断；字段缺失/解析失败时就跳过该行。
                page_watermark = self._max_source_modified_at(records)
                if page_watermark is not None and (
                    batch_watermark is None or page_watermark > batch_watermark
                ):
                    batch_watermark = page_watermark

                # 盖"还有数据在动"的时间戳 + 写进度（每页一次）。
                # 时间戳用于区分"还在同步"与"卡住了"（判据是有没有活动，不是跑了多久）；
                # pages_fetched / source_total 用于回答"是全量了还是只同步了一部分"。
                #
                # ⚠️ 写进去的必须是**绝对页号**（`resume_page + 本次翻的页数`），不能是本次的相对页数：
                # 续传时 `result.page_count` 是**从 0 重新计**的，直接写会把上次的断点
                # （比如 20 页）覆盖成小值（比如 3 页）⇒ 下次又退回第 3 页重拉，
                # 断点越跑越靠前，表现就是用户报的「重新同步把前次同步的又跑了一遍」。
                if sync_id is not None:
                    await self.target.touch_sync_activity(
                        sync_id,
                        pages_fetched=resume_page + result.page_count,
                        source_total=total_reported,
                        # result.success_count 在续传开始时已经预置为 already_synced，
                        # 这里**不能再加一次** already_synced，否则续传进度会翻倍
                        # （实测 601：已落库 102,636 / 源报 118,874，界面却显示 171,728）。
                        records_synced=result.success_count,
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
                    # 页与页之间同样过一遍流量整形（见 _run_sync 里同名字段）
                    await asyncio.sleep(pacing.page_delay(self.page_delay))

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

            # ⚠️ 业务表写入失败也算失败：原先只看 failed_count（原始记录落 sync_records 的失败），
            # 于是「业务表导入完成 [903]: 0 成功, 1 失败」在同步历史里仍然显示
            # 「共 1 条，成功 1，失败 0 / success」—— 用户以为同步成功了，实际业务表一条都没落
            # （2026-10-19 日志实据）。这里把 biz_failed 并入失败数，并同步扣减成功数。
            overall_failed = result.failed_count + result.biz_failed
            overall_success = max(result.success_count - result.biz_failed, 0)
            result.status = "success" if overall_failed == 0 else "partial"
            # 把"这趟为什么是按增量跑的"记进可追溯的明细里。
            # **不写 error_message** —— 核对不一致后改走增量是**正常处置**，不是错误，
            # 挂到错误列会让人以为出了故障。
            detail_lines = list(result.error_messages[:50])
            if recon_note:
                detail_lines.insert(0, recon_note)
            await self.target.complete_sync_log(
                log_id=sync_id,
                status=result.status,
                total=result.total_records,
                success=overall_success,
                failed=overall_failed,
                error_detail="\n".join(detail_lines),
            )

            # ── 增量水位推进（只在本类**整批零失败**时做）──
            #
            # 为什么必须「status == 'success' 且失败数为 0」才推进：
            #   水位是一个**承诺**——"watermark_at 之前的数据都已完整搬过来了"。
            #   · partial（有 records_failed / biz_failed）：说明有一部分行没落库，
            #     它们的时间戳可能正好是水位候选值。此时推进水位，下次增量就从水位之后拉，
            #     那批失败的行被永久划到窗口之外 ⇒ 静默丢数据，而且再也没有机会补。
            #   · failed（异常中断）：同上，且更严重（可能整页都没落）。
            #   · skipped（本次没跑）／paused（跑到一半停下）：本批数据并不完整，
            #     更不能拿它当"已确认"的水位。
            #   ⇒ 宁可这次不推进、下次多拉一段（重复拉是幂等 UPSERT，代价只是慢一点），
            #     也绝不提前推进（漏数据是不可逆的）。源侧还有 15 分钟回看重叠兜底。
            #
            # watermark_at 取值优先级：
            #   ① 本批记录里源端更新时间（modifytime/lastmodifytime/updatetime）的最大值
            #      —— 这是"数据真实变化到什么时刻"的客观依据；
            #   ② 取不到（源侧没给这些字段/格式不认识/本批一条都没拉到）时退回 utcnow()：
            #      此时本批要么已确认无新数据，要么无法判断，用当前时刻做保守水位，
            #      再叠加源侧 15 分钟回看重叠，边界上的数据不会漏。
            #
            # 验证模式（verify_limit > 0）**不推进水位**：它只拉第一页 N 条样本，
            # 拿样本当"已同步到此刻"会让正式增量把中间的数据静默跳过。
            if result.status == "success" and self.verify_limit <= 0:
                watermark_at = batch_watermark or datetime.utcnow()
                try:
                    await self.target.record_watermark(
                        tenant_id=self.tenant_id,
                        config_id=self.config_id,
                        bill_type=bill_type,
                        source_name=self.source.name,
                        watermark_at=watermark_at,
                    )
                except Exception as e:  # noqa: BLE001 - 水位记账失败绝不影响同步结果
                    # 适配器内部已兜过一层异常；这里再兜一次，防止别的实现（或属性缺失）
                    # 把一次成功的同步拖成失败。
                    logger.warning("增量水位推进失败（不影响同步，下次会多拉一段）: {}", e)
            elif result.status == "success":
                logger.info("验证模式 [{}] 不推进增量水位（只拉了样本）", bill_type)

        except Exception as e:
            logger.error("同步 [{}] 失败: {}", bill_type, e)
            result.status = "failed"
            result.error_messages.append(str(e))

            # 落死信表：日志会滚走、容器会重建，失败必须有个可查、可重投的载体。
            # 写死信本身失败时只记日志，不能掩盖原始异常。
            # error_type / payload（V11.754.0）：让错误队列能区分"卡在拉取还是写库"，
            # 并带上失败页码与单据类型；payload 里绝不含账号口令（见 job_recorder.build_payload）。
            try:
                await record_failure(
                    tenant_id=self.tenant_id,
                    config_id=self.config_id,
                    bill_type=bill_type,
                    error=str(e),
                    error_detail="\n".join(result.error_messages[:50]),
                    payload={"pageNo": result.page_count, "syncType": result.sync_type},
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

    @staticmethod
    def _parse_source_time(value: Any) -> Optional[datetime]:
        """
        解析源端时间字段。

        源系统（ql361）给的是 `'2026-12-05 10:31:07'` 这种文本，也可能是 datetime / 毫秒时间戳。
        解析不出来就返回 None —— **绝不猜**：猜错的时间会让水位跳错位置，比不推进更糟。
        """
        if value is None or isinstance(value, bool):
            return None
        if isinstance(value, datetime):
            return value
        if isinstance(value, (int, float)):
            # 13 位毫秒 / 10 位秒都见过，按量级判断；明显不是时间戳的直接放弃
            ts = float(value)
            if ts > 1e11:
                ts /= 1000.0
            try:
                return datetime.utcfromtimestamp(ts)
            except (OverflowError, OSError, ValueError):
                return None
        s = str(value).strip()
        if not s:
            return None
        for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%dT%H:%M:%S"):
            try:
                return datetime.strptime(s[:26] if "%f" in fmt else s[:19], fmt)
            except ValueError:
                continue
        return None

    @classmethod
    def _max_source_modified_at(cls, records: List[Dict[str, Any]]) -> Optional[datetime]:
        """
        取一批记录里**源端更新时间**的最大值（增量水位候选值）。

        字段优先级 `modifytime` → `lastmodifytime` → `updatetime`：
        同一行里按顺序取**第一个能解析出时间**的（不同单据类型的字段名不一致，
        ql361 列表接口给的是 `modifytime`，明细/部分接口是 `lastmodifytime` / `updatetime`）。
        整批都没有任何可用时间 ⇒ 返回 None，由调用方退回 `datetime.utcnow()`。
        """
        best: Optional[datetime] = None
        for record in records or ():
            if not isinstance(record, dict):
                continue
            ts: Optional[datetime] = None
            for key in ("modifytime", "lastmodifytime", "updatetime"):
                ts = cls._parse_source_time(record.get(key))
                if ts is not None:
                    break
            if ts is not None and (best is None or ts > best):
                best = ts
        return best

    async def _count_source_bills(self, bill_type: str) -> Optional[int]:
        """
        向源系统问一次「这个类型总共多少条」—— 只取 1 条/页的返回里的 `total`。

        <p>用途 = 用户口径（2026-10-15）里"跳过之前先核对"的那个核对：
        「以前同步过的应该是**先核对这个类型的单据总数对不对**，对了就跳过，不对就增量更新」。</p>

        <p>**取不到就返回 None，绝不抛**：核对是"要不要省一次整批重拉"的优化，
        不能因为核对本身失败就把本该同步的数据挡住（调用方会把 None 当作
        "核对取不到数"，退回按历史状态判定）。</p>

        <p>⚠️ 注意它拿到的 total 是**源系统自己报的**（`fetch_page` 第一页返回里的 total），
        不是事实 —— 源侧少报时（实测 604 销售订单只报 51 条）这里照样"对得上"。
        要证伪源侧的 total 得靠按年切片累加（`api_server.verify_counts`）。</p>

        <p>时间窗传 None = 不限窗口，拿到的才是"这类单据的**总数**"，而不是"某段时间内的条数"。</p>
        """
        try:
            page_data = await self.source.fetch_page(
                bill_type=bill_type, page=0, page_size=1, last_sync=None,
            )
            total = page_data.get("total")
            return int(total) if total is not None else None
        except Exception as e:  # noqa: BLE001 - 核对失败不该中断同步
            logger.warning("核对源系统总数失败 [{}]（退回按历史状态判定）: {}", bill_type, e)
            return None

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
        #
        # 并发数再经 `pacing.detail_concurrency` 过一遍：流量整形档位为 conservative 时
        # 会把它压低（连续被 429 时更低），fast 时最多放回原值。`max(1, ...)` 保证
        # 环境变量填 0 / 负数时不会退化成"永不执行"。
        base_concurrency = int(os.environ.get("DETAIL_CONCURRENCY", "8"))
        concurrency = pacing.detail_concurrency(max(1, base_concurrency))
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
        """
        带重试的分页数据拉取

        重试策略（与 client.py 同一套口径，避免两层各退各的）：

        · 退避用**指数退避 + 抖动** `min(cap, base * 2**attempt) * (0.5 + random())`
          （base=1s、cap=60s），不再是原来的线性 `retry_delay * attempt`；
        · HTTP 429/503 优先读 `Retry-After`（秒数或 HTTP-date），解析失败才回落退避，
          等待时长一律受 cap 约束（不无限等）；
        · **业务 4xx 不重试**：源站明确说这条请求不合法，重试只会重复同一个错误，
          白白拖长一轮同步；
        · **熔断打开（`CircuitOpenError`）不重试**：直接上抛，让这一轮同步快速失败
          （调用方照旧落死信 / 写失败统计，数据语义不变）。
        """
        last_error: Optional[Exception] = None

        for attempt in range(1, self.max_retries + 1):
            try:
                return await self.source.fetch_page(
                    bill_type=bill_type,
                    page=page,
                    page_size=self.page_size,
                    last_sync=last_sync,
                )
            except CircuitOpenError:
                # 熔断：不重试、不等待，直接抛给 _sync_one 的失败收口
                logger.error(
                    "第 {} 页拉取被熔断阻断 [{}]（不重试，本轮同步快速失败）",
                    page, bill_type,
                )
                raise
            except (RiskControlError, DailyBudgetExceeded, HourlyBudgetExceeded) as e:
                # 风控停机 / 每日预算耗尽 / 每小时预算耗尽：**语义上不是"这次请求失败了"**，
                # 而是"现在不该再发请求了"。必须在这里单独拦下并原样上抛：
                #   · 落到下面的 `except Exception` 虽然也会因为 `_is_retryable=False` 抛出，
                #     但会先打一条"不可重试，直接放弃"的 ERROR，掩盖"需人工复位"这个关键信号；
                #   · 更重要的是**不能有任何重试/退避动作** —— 风控期间每多打一次，
                #     都是在给源站风控累积证据（重试等于帮着锁自己的账号）。
                logger.error(
                    "第 {} 页拉取被{}阻断 [{}]（不重试，本轮同步立即停止）: {}",
                    page, _error_kind(e), bill_type, e,
                )
                raise
            except Exception as e:
                last_error = e

                if not _is_retryable(e):
                    # 业务错误 / 认证错误：重试没有意义，原样抛出
                    logger.error(
                        "第 {} 页拉取失败 [{}]（{}，不可重试，直接放弃）: {}",
                        page, bill_type, _error_kind(e), e,
                    )
                    raise

                if attempt < self.max_retries:
                    wait, wait_source = self._retry_wait(e, attempt)
                    logger.warning(
                        "第 {} 页拉取失败 [{}]（{}，第{}次重试，按{}等待{:.1f}s）: {}",
                        page, bill_type, _error_kind(e), attempt, wait_source, wait, e,
                    )
                    await asyncio.sleep(wait)

        raise RuntimeError(
            f"第 {page} 页拉取失败，已重试 {self.max_retries} 次: {last_error}"
        ) from last_error

    def _retry_wait(self, exc: BaseException, attempt: int) -> Tuple[float, str]:
        """
        计算本次重试前的等待时间。

        429/503 且带 `Retry-After` ⇒ 用它（并裁到 cap）；否则指数退避
        `min(cap, base * 2**(attempt-1)) * (0.5 + random())`。

        参数口径：
          · base 固定 `BACKOFF_BASE_SECONDS`（1s）—— 与 client 层同一个公式；
          · `retry_delay`（默认 2.0s）只用来**抬高 cap 下限**：显式把它配大的调用方
            仍然能等到那么久（兼容旧的人工调慢用法），但不会偏心到只影响指数基数，
            否则同一套公式在两层之间又变成了两套参数。
        """
        base, cap_default, backoff_delay, wait_from_response = _retry_helpers()
        cap = max(cap_default, float(self.retry_delay or 0.0))
        response = getattr(exc, "response", None)
        wait, source = wait_from_response(response, max(0, attempt - 1), cap=cap)
        if source != "Retry-After":
            wait = backoff_delay(max(0, attempt - 1), base=base, cap=cap)
        return wait, source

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
