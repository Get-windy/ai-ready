"""
同步调度器

基于 APScheduler。**按每条同步配置自己的 cron 定时**（租户级调度），
而不是所有租户共用一个全局 cron —— 不同的外部平台/客户对同步频率的要求不同。

调度源仍是 `sync_data_source`：配置页改了 cron 或启停配置后，
最长 `SCHEDULE_REFRESH_INTERVAL` 秒内自动生效（无需重启引擎）。
"""
from __future__ import annotations

import asyncio
import json
import os
import random
import time
from datetime import datetime
from typing import Any, Dict, List, Optional, Set, Tuple
from zoneinfo import ZoneInfo

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.cron import CronTrigger
from apscheduler.triggers.interval import IntervalTrigger
from loguru import logger

from config import settings
from core.db import get_auto_sync_configs
from core.dead_letter import (
    alert_dead_letters,
    due_dead_letters,
    mark_attempted,
    new_dead_letters_since,
    rollback_attempted,
)
from core.job_recorder import (TRIGGER_CRON, finish_job, job_context,
                               new_job_id, start_job, stats_from_master,
                               summarize_results)
from core.orchestrator import TenantSyncOrchestrator

# 每个配置的作业 id 前缀
_JOB_PREFIX = "cfg_"

# 死信重投：单轮最多派发多少组 (config_id, bill_type)。
# 为什么要限：一轮把几十个组同时打到同一个源站等于自造限流/封号风险；
# 超出的组**不标记**、自然留到下一轮（间隔 DEAD_LETTER_RETRY_INTERVAL_MINUTES 分钟）。
MAX_GROUPS_PER_RUN = 10

# 组间礼貌间隔（秒）：给源站喘息，避免连续请求触发限流。
_GROUP_DISPATCH_GAP_SECONDS = 0.2

# ── cron 抖动 ────────────────────────────────────────────────────────
# 为什么需要：多租户常常填同一个 cron（如 "0 * * * *"），整点一到所有配置**同时**触发，
# 同一秒里几十个租户一起打源站 —— 对外是自造限流/封号风险，对内是连接池瞬间打满。
# 让每次触发在 [0, jitter) 内随机延迟一段，就把同一时刻的流量摊成一段窗口内的均匀分布。
# 上限 600 秒：再大就会明显拖后同步的时效，且可能超出作业的 misfire_grace_time 语义边界。
CRON_JITTER_ENV = "SYNC_CRON_JITTER_SECONDS"
DEFAULT_CRON_JITTER_SECONDS = 180.0
MAX_CRON_JITTER_SECONDS = 600.0


def cron_jitter_seconds() -> float:
    """
    cron 抖动上限（秒），来自环境变量 ``SYNC_CRON_JITTER_SECONDS``（默认 180）。

    非法值/负数一律返回 0（关闭抖动），上限截断到 600。
    **调用时读取**环境变量，不在 import 时固化 —— 运维改 env 后无需重启即可生效，
    测试也才能用 monkeypatch 覆盖。
    """
    raw = (os.environ.get(CRON_JITTER_ENV) or "").strip()
    if not raw:
        return DEFAULT_CRON_JITTER_SECONDS
    try:
        value = float(raw)
    except (TypeError, ValueError):
        logger.warning("{} 不是合法数字（{}），本次不做抖动", CRON_JITTER_ENV, raw)
        return 0.0
    if value != value or value <= 0:      # NaN / 负数 / 0 → 关闭
        return 0.0
    return min(value, MAX_CRON_JITTER_SECONDS)


def _parse_hhmm(value: Any) -> Optional[int]:
    """把 "08:30" 解析成当天分钟数；非法返回 None。"""
    try:
        hh, mm = str(value).strip().split(":", 1)
        hour, minute = int(hh), int(mm)
        if 0 <= hour <= 23 and 0 <= minute <= 59:
            return hour * 60 + minute
    except (ValueError, TypeError):
        return None
    return None


def parse_sync_windows(raw: Any) -> List[Dict[str, int]]:
    """解析 sync_windows JSON，返回 [{start,end,interval}]（分钟/秒）。"""
    if not raw:
        return []
    try:
        data = json.loads(raw) if isinstance(raw, str) else raw
    except (json.JSONDecodeError, TypeError):
        logger.warning("sync_windows 不是合法 JSON，已忽略: {}", str(raw)[:120])
        return []
    if not isinstance(data, list):
        return []
    out: List[Dict[str, int]] = []
    for item in data:
        if not isinstance(item, dict):
            continue
        start = _parse_hhmm(item.get("start"))
        end = _parse_hhmm(item.get("end"))
        try:
            interval = int(item.get("interval"))
        except (TypeError, ValueError):
            continue
        if start is None or end is None or interval < 5 or interval > 86400:
            continue
        out.append({"start": start, "end": end, "interval": interval})
    return out


def active_interval(windows: List[Dict[str, int]], now: datetime) -> Optional[int]:
    """当前时刻命中的分段间隔（秒）；没有命中返回 None。"""
    minute = now.hour * 60 + now.minute
    for win in windows:
        start, end = win["start"], win["end"]
        if start == end:
            continue
        if start < end:
            hit = start <= minute < end
        else:  # 跨午夜，如 18:00-08:00
            hit = minute >= start or minute < end
        if hit:
            return win["interval"]
    return None


class SyncScheduler:
    """
    多租户同步调度器

    为每条启用的 `sync_data_source` 配置注册一个 cron 作业，作业执行时
    只同步该配置对应的租户（租户隔离由 orchestrator 保证）。

    Examples:
        >>> scheduler = SyncScheduler()
        >>> scheduler.start()
    """

    def __init__(self):
        self._orchestrator = TenantSyncOrchestrator(
            page_size=settings.PAGE_SIZE,
            page_delay=settings.PAGE_DELAY,
            max_retries=settings.MAX_RETRIES,
            retry_delay=settings.RETRY_DELAY,
        )
        self._scheduler = AsyncIOScheduler()
        self._running: Set[int] = set()          # 正在执行的 config_id
        self._registered: Dict[int, str] = {}    # config_id -> "cron:..." / "window:N"（用于检测变更）
        self._window_map: Dict[int, List[Dict[str, int]]] = {}
        self._window_last_run: Dict[int, float] = {}
        self._refresh_task: Optional[asyncio.Task] = None
        self._started = False
        # 上次死信告警的时间点：只对「新转入 dead」的记录告警，避免每轮重复通知
        self._last_dead_alert_at: datetime = datetime.now()

    def start(self) -> None:
        """启动调度器，注册定时任务并开启配置热刷新"""
        logger.info("启动同步调度器")
        self._scheduler.start()
        self._started = True

        # 死信重投：与租户 cron 相互独立，按固定间隔扫描到期死信
        interval = max(1, min(59, int(settings.DEAD_LETTER_RETRY_INTERVAL_MINUTES)))
        self._scheduler.add_job(
            self._retry_dead_letters,
            CronTrigger(minute=f"*/{interval}"),
            id="dead_letter_retry",
            name="同步死信重投",
            replace_existing=True,
            max_instances=1,
            misfire_grace_time=300,
        )
        logger.info("已注册死信重投任务：每 {} 分钟一次", interval)

        # 单据来源引用巡检：与租户 cron 相互独立，按固定间隔检查「来源单号解析不到源单」。
        # 它是「导入顺序错」唯一可观测的量 —— 下游单先于源单同步时，source_order 有值但
        # 补不出 source_order_id，这里按 >0 告警（见 core/source_ref.py）。
        ref_interval = max(1, min(59, int(settings.SOURCE_REF_CHECK_INTERVAL_MINUTES)))
        self._scheduler.add_job(
            self._check_source_refs,
            CronTrigger(minute=f"*/{ref_interval}"),
            id="source_ref_check",
            name="单据来源引用巡检",
            replace_existing=True,
            max_instances=1,
            misfire_grace_time=300,
        )
        logger.info("已注册来源引用巡检任务：每 {} 分钟一次", ref_interval)

        # 运行看门狗：收口「引擎重启/进程卡死/长时间无活动」留下的 running 台账。
        # 启动时先跑一次，清掉上一个进程的孤儿行；之后每 10 分钟扫描一次。
        self._scheduler.add_job(
            self._reap_stale_runs,
            "interval",
            minutes=10,
            id="run_reaper",
            name="同步运行看门狗",
            replace_existing=True,
            max_instances=1,
            misfire_grace_time=300,
        )
        # 启动时**强制收口**：新进程里不可能还有上一个进程的内存作业，
        # 所有 running/queued 都是孤儿行（否则会一直显示“正在同步”并挡住下一次触发）。
        asyncio.create_task(self._reap_stale_runs(force_all=True))
        logger.info("已注册运行看门狗：启动时 + 每 10 分钟一次")

        # 凭据可解性巡检：密钥错位/容器重建后密钥丢失时，所有配置都会“登录失败”，
        # 但报错指向账号密码，极难定位。启动时先把不可解的口令列出来。
        asyncio.create_task(self._check_credentials())

        # 同步异常自检：引擎已有死信 webhook 和 /metrics，但**没有东西在评估这些信号**。
        # 这里每 N 分钟跑一轮 4 类只读检查（零记录 / 水位停滞 / 凭据失效 / DLQ 增长），
        # 命中即推 webhook（进程内按事件+对象去重，见 core/alerts.py）。
        # 启动后**先跑一次** —— 容器刚重启正是最需要知道「现在是不是本来就坏了」的时刻。
        alert_interval = max(1, int(settings.SYNC_ALERT_CHECK_INTERVAL_MINUTES))
        self._scheduler.add_job(
            self._scan_sync_alerts,
            "interval",
            minutes=alert_interval,
            id="sync_alert_scan",
            name="同步异常自检",
            replace_existing=True,
            max_instances=1,
            misfire_grace_time=300,
        )
        asyncio.create_task(self._scan_sync_alerts())
        logger.info("已注册同步异常自检任务：每 {} 分钟一次（启动时先跑一次）", alert_interval)

        # 台账保留清理：每日一次，删掉超过保留期的 sync_history / sync_records。
        # 放在凌晨 4:10（本地业务时区）—— 与租户 cron 的整点/半点错开，
        # 避免和同步写入抢锁；分批删除，见 core/retention.py。
        self._scheduler.add_job(
            self._purge_retention,
            CronTrigger(hour=4, minute=10, timezone=settings.SCHEDULE_TIMEZONE),
            id="sync_retention",
            name="同步台账保留清理",
            replace_existing=True,
            max_instances=1,
            misfire_grace_time=3600,
        )
        logger.info(
            "已注册台账保留清理任务：每日 04:10（history {} 天 / records {} 天）",
            settings.SYNC_HISTORY_RETENTION_DAYS, settings.SYNC_RECORDS_RETENTION_DAYS,
        )

        # 删除对账（只告警，绝不删数据）：每日一次，扫「本地有、源端不可见」的单据主键，
        # 有候选就推 webhook（见 core/deletion.py 的 scan_and_alert_deletions）。
        # 为什么放在凌晨 03:20：它是**翻源端主键全集**的重活，与租户 cron 的整点/半点
        # 错开，也别和 04:10 的台账清理挨着。默认关闭，由租户显式打开
        # （SYNC_DELETE_RECONCILE_ENABLED）—— 无确认就不连源站翻全集。
        if getattr(settings, "SYNC_DELETE_RECONCILE_ENABLED", False):
            self._scheduler.add_job(
                self._scan_deletions,
                CronTrigger(
                    hour=max(0, min(23, int(settings.SYNC_DELETE_RECONCILE_HOUR))),
                    minute=20,
                    timezone=settings.SCHEDULE_TIMEZONE,
                ),
                id="sync_deletion_scan",
                name="源端删除对账",
                replace_existing=True,
                max_instances=1,
                misfire_grace_time=3600,
            )
            logger.info(
                "已注册源端删除对账任务：每日 {:02d}:20（最多 {} 类 / 每类 {} 页；只告警不删数据）",
                int(settings.SYNC_DELETE_RECONCILE_HOUR),
                settings.SYNC_DELETE_RECONCILE_MAX_TYPES,
                settings.SYNC_DELETE_RECONCILE_MAX_PAGES,
            )
        else:
            logger.info("源端删除对账任务未启用（SYNC_DELETE_RECONCILE_ENABLED=false）")

        # 资料（基础资料）删除对账（**只告警，绝不删数据**）：每日一次，扫商品/客户/供应商/
        # 物流/仓库/品牌/单位/区域/标签的「本地有、源端不可见」编码，有候选就推 webhook
        # （见 core/master_deletion.py 的 scan_and_alert_master_deletions）。
        # 为什么和单据对账分开：资料落档案表、幂等键是业务编码，不进 sync_records，
        # 单据那套对账永远看不到资料（源端删了客户，本地档案照旧、单据还能选到）。
        # 放在 03:40（默认）：与 03:20 的单据对账错开，也别和 04:10 的台账清理挨着。
        if getattr(settings, "SYNC_MASTER_DELETE_RECONCILE_ENABLED", False):
            self._scheduler.add_job(
                self._scan_master_deletions,
                CronTrigger(
                    hour=max(0, min(23, int(settings.SYNC_MASTER_DELETE_RECONCILE_HOUR))),
                    minute=max(0, min(59, int(settings.SYNC_MASTER_DELETE_RECONCILE_MINUTE))),
                    timezone=settings.SCHEDULE_TIMEZONE,
                ),
                id="sync_master_deletion_scan",
                name="资料删除对账",
                replace_existing=True,
                max_instances=1,
                misfire_grace_time=3600,
            )
            logger.info(
                "已注册资料删除对账任务：每日 {:02d}:{:02d}（最多 {} 类；只告警不删数据）",
                int(settings.SYNC_MASTER_DELETE_RECONCILE_HOUR),
                int(settings.SYNC_MASTER_DELETE_RECONCILE_MINUTE),
                settings.SYNC_MASTER_DELETE_MAX_KINDS,
            )
        else:
            logger.info("资料删除对账任务未启用（SYNC_MASTER_DELETE_RECONCILE_ENABLED=false）")

        # 首次加载 + 周期刷新
        self._refresh_task = asyncio.create_task(self._refresh_loop())

    async def _check_credentials(self) -> None:
        """启动时检查启用配置里的口令能否用本机密钥解开（只记日志，不改数据）。"""
        try:
            from sqlalchemy import text

            from core.crypto import decrypt
            from core.db import get_session_factory

            async with get_session_factory()() as session:
                rows = (await session.execute(text(
                    "SELECT id, source_password FROM sync_data_source "
                    "WHERE status = 1 AND deleted = 0"))).all()
            bad = []
            for cid, pwd in rows:
                try:
                    decrypt(pwd)
                except Exception as e:                  # noqa: BLE001
                    bad.append((int(cid), str(e)[:80]))
            if bad:
                logger.error(
                    "凭据巡检：{} 条启用配置的口令无法解密（密钥不一致或密文损坏）: {}",
                    len(bad), bad[:5])
            else:
                logger.info("凭据巡检：{} 条启用配置的口令均可解密", len(rows))
        except Exception as e:                          # noqa: BLE001
            logger.warning("凭据巡检失败（不影响调度）: {}", str(e)[:160])

    async def _reap_stale_runs(self, force_all: bool = False) -> None:
        """收口无活动的 running 运行/步骤（不阻断调度）。"""
        try:
            from core.run_reaper import reap_stale_runs
            await reap_stale_runs(force_all=force_all)
        except Exception as e:                       # noqa: BLE001
            logger.warning("运行看门狗执行失败: {}", str(e)[:160])

    async def _purge_retention(self) -> None:
        """
        每日清理过期的同步台账（`sync_history` / `sync_records`）。

        <p>保留期读 `SYNC_HISTORY_RETENTION_DAYS` / `SYNC_RECORDS_RETENTION_DAYS`，
        分批删除的具体做法见 `core/retention.py`（分批避免长时间持锁）。</p>

        <p>清理纯属运维性任务：**失败只 warning**，绝不让调度器为此挂掉或影响同步作业；
        真正的删除明细由 retention 模块自己记日志，这里只补一条汇总。</p>
        """
        try:
            from core.retention import purge_expired

            result = await purge_expired()
            if result.get("error"):
                logger.warning("台账保留清理未完成: {}", result["error"])
            elif result.get("history") or result.get("records"):
                logger.info(
                    "台账保留清理完成：history={} 行, records={} 行",
                    result.get("history"), result.get("records"),
                )
            else:
                logger.debug("台账保留清理：没有过期数据")
        except Exception as e:                       # noqa: BLE001
            logger.warning("台账保留清理执行失败（不影响调度）: {}", str(e)[:200])

    async def _refresh_loop(self) -> None:
        """周期性把 DB 里的配置同步到调度器"""
        interval = max(10, int(settings.SCHEDULE_REFRESH_INTERVAL))
        while self._started:
            try:
                await self._reload_jobs()
            except Exception as e:
                logger.error("刷新同步调度配置失败: {}", e)
            await asyncio.sleep(interval)

    async def _reload_jobs(self) -> None:
        # 只调度「租户已显式开启自动同步」的配置（见 V11.634.0 与 core/db.get_auto_sync_configs）。
        # ⚠️ 不要改回 get_tenant_configs()：那个会把"只配了 cron、但没开启自动同步"的配置
        #    也注册成定时作业，等于绕过租户的显式开关 —— 正是 2026-10-15 要根治的问题
        #    （当时一次手动触发的全量同步无人值守跑了 20 小时，反复挤掉租户的同步账号）。
        configs = await get_auto_sync_configs()
        active_config_ids = set()

        for config in configs:
            config_id = int(config["id"])
            active_config_ids.add(config_id)
            sync_type = "incremental"  # 自动同步固定走增量（全量只能人工触发）

            windows = parse_sync_windows(config.get("sync_windows"))
            if windows:
                # 分时段：按最小间隔注册一个 tick，每次 tick 再看当前时段是否到点。
                # 这样白天 30s / 夜间 600s 可以共用同一个 job，不需要动态改 trigger。
                min_interval = max(5, min(w["interval"] for w in windows))
                key = f"window:{min_interval}"
                self._window_map[config_id] = windows
                if self._registered.get(config_id) == key:
                    continue
                self._window_last_run.setdefault(
                    config_id, time.monotonic() - min_interval)
                self._scheduler.add_job(
                    self._run_windowed_config,
                    IntervalTrigger(seconds=min_interval),
                    id=f"{_JOB_PREFIX}{config_id}",
                    name=f"分时同步[{config.get('display_name') or config['source_type']}]租户{config['tenant_id']}",
                    args=[config_id],
                    replace_existing=True,
                    misfire_grace_time=min(300, min_interval),
                    max_instances=1,
                )
                self._registered[config_id] = key
                logger.info(
                    "注册分时同步作业: configId={}, tenantId={}, tick={}s, windows={}",
                    config_id, config["tenant_id"], min_interval,
                    [(w["start"], w["end"], w["interval"]) for w in windows],
                )
                continue

            # 没有分时段配置：保持原有 cron 行为
            self._window_map.pop(config_id, None)
            self._window_last_run.pop(config_id, None)
            cron = (config.get("sync_cron") or "").strip() or settings.DEFAULT_TENANT_CRON
            key = f"cron:{cron}"
            if self._registered.get(config_id) == key:
                continue  # 无变化

            try:
                # 按业务时区解释 cron（容器/服务器通常是 UTC）
                trigger = CronTrigger.from_crontab(
                    cron, timezone=settings.SCHEDULE_TIMEZONE)
            except (ValueError, TypeError) as e:
                logger.warning(
                    "配置 {} 的 cron 表达式非法（{}），跳过调度: {}",
                    config_id, cron, e,
                )
                continue

            self._scheduler.add_job(
                self._run_config,
                trigger,
                id=f"{_JOB_PREFIX}{config_id}",
                name=f"同步[{config.get('display_name') or config['source_type']}]租户{config['tenant_id']}",
                args=[config_id, sync_type],
                replace_existing=True,
                misfire_grace_time=300,
                max_instances=1,
            )
            self._registered[config_id] = key
            logger.info(
                "注册同步作业: configId={}, tenantId={}, type={}, cron={}",
                config_id, config["tenant_id"], sync_type, cron,
            )

        # 清理已停用/删除的配置的作业
        for stale_id in set(self._registered) - active_config_ids:
            job_id = f"{_JOB_PREFIX}{stale_id}"
            if self._scheduler.get_job(job_id):
                self._scheduler.remove_job(job_id)
            self._registered.pop(stale_id, None)
            self._window_map.pop(stale_id, None)
            self._window_last_run.pop(stale_id, None)
            logger.info("移除已停用的同步作业: configId={}", stale_id)

    async def _run_windowed_config(self, config_id: int) -> None:
        """分时段 tick：只有当前时段到点且不在运行中，才真正触发同步。"""
        if config_id in self._running:
            return
        windows = self._window_map.get(config_id) or []
        if not windows:
            return
        try:
            tz = ZoneInfo(settings.SCHEDULE_TIMEZONE)
        except Exception:  # noqa: BLE001 - 时区配置异常时退回 UTC
            from datetime import timezone
            tz = timezone.utc
        interval = active_interval(windows, datetime.now(tz))
        if interval is None:
            return
        now_mono = time.monotonic()
        last = self._window_last_run.get(config_id, 0.0)
        if now_mono - last < interval:
            return
        self._window_last_run[config_id] = now_mono
        try:
            # 分时 tick 自己就是节流器（按 interval 到点才跑），**不能再叠加 cron 抖动**：
            # 白天最小间隔可能只有 30s，而抖动默认 180s，叠上去会把 30s 的节奏拖成 3 分钟。
            await self._run_config(config_id, "incremental", jitter=False)
        finally:
            # 同步耗时超过 interval 时，下一轮从“结束时刻”重新计时，避免立刻补跑。
            self._window_last_run[config_id] = time.monotonic()

    async def _run_config(self, config_id: int, sync_type: str, jitter: bool = True) -> None:
        """执行单个配置的同步（防同配置并发）

        Args:
            jitter: 是否叠加 cron 随机抖动。cron 触发为 True（多租户整点错峰）；
                分时窗口 tick 传 False —— tick 本身已经按 interval 节流，
                再叠一段 0~180s 的抖动会把短间隔节奏彻底打乱。

        <p><b>运行元数据（V11.754.0）</b>：cron 触发**没有**调用方给的 jobId，
        这里用 `new_job_id("cron_<configId>")` 生成一个（形如
        `cron_7_20260101120000_ab12cd34`，人能看出「定时、哪条配置、何时」），
        登记 `sync_job`（trigger_type=cron），并把它放进 contextvar ——
        期间写出的 `sync_history` / 死信都会带上，从而一次定时运行可归组。</p>

        <p>登记与收尾都只记日志，绝不影响同步本身（旧库没跑 V11.754 时自动降级）。</p>
        """
        if config_id in self._running:
            logger.warning("配置 {} 的同步正在执行中，跳过本次调度", config_id)
            return

        # 租户要等 sync_config 内部才读配置，这里先取配置只为拿 tenant_id（job 归属）。
        tenant_id: Optional[int] = None
        cfg: Dict[str, Any] = {}
        try:
            from core.db import get_config_by_id

            cfg = await get_config_by_id(config_id) or {}
            if cfg:
                tenant_id = int(cfg["tenant_id"])
        except Exception as e:                              # noqa: BLE001
            logger.warning("读取配置 {} 的租户失败（运行元数据将跳过）: {}", config_id, e)

        job_id = new_job_id(f"cron_{config_id}")
        self._running.add(config_id)
        try:
            # ── cron 抖动 ────────────────────────────────────────────────
            # 放在 `_running.add` 之后：抖动期间该配置已被标记为在跑，热刷新/重复触发
            # 不会再派一次，也不会出现「抖动中控制台看不到它」的并发窗口。
            # 放在「定时同步开始」日志之前：日志里的开始时刻就是真正开始干活的时刻。
            # 手动触发走 orchestrator.sync_config，不经过这里，因此不受抖动影响。
            jitter_seconds = cron_jitter_seconds() if jitter else 0.0
            if jitter_seconds > 0:
                delay = random.uniform(0, jitter_seconds)
                logger.debug("定时同步抖动 configId={} 延迟 {:.1f}s", config_id, delay)
                await asyncio.sleep(delay)
            logger.info("=== 定时同步开始 configId={} jobId={} ===", config_id, job_id)
            with job_context(job_id):
                if tenant_id:
                    try:
                        await start_job(
                            tenant_id=tenant_id, config_id=config_id, job_id=job_id,
                            source_type=(cfg or {}).get("source_type"),
                            sync_type=sync_type, trigger_type=TRIGGER_CRON,
                            bill_types=(cfg or {}).get("bill_types") or [],
                        )
                    except Exception as e:                  # noqa: BLE001
                        logger.warning("登记定时同步运行失败（不影响同步）: {}", e)

                result: Dict[str, Any] = {}
                try:
                    result = await self._orchestrator.sync_config(
                        config_id=config_id,
                        sync_type=sync_type,
                        trigger_type="cron",
                    )
                except Exception as e:
                    logger.error("定时同步异常 configId={}: {}", config_id, e)
                    result = {"success": False, "message": str(e), "results": {}}
                finally:
                    if tenant_id:
                        try:
                            summary = summarize_results(result.get("results"))
                            status = summary["status"]
                            # 一件都没跑（配置停用/被占用）→ cancelled；异常 → failed
                            if not result.get("results"):
                                status = ("cancelled" if not result.get("error")
                                          else "failed")
                            await finish_job(
                                tenant_id=tenant_id, job_id=job_id,
                                status=status,
                                stats={**summary["stats"],
                                       **stats_from_master(result.get("master"))},
                                error=(result.get("error") or summary["error"]
                                       or result.get("message")),
                            )
                        except Exception as e:              # noqa: BLE001
                            logger.warning("写定时同步运行汇总失败（不影响同步）: {}", e)
            logger.info("=== 定时同步结束 configId={} ===", config_id)
        finally:
            self._running.discard(config_id)

    async def _retry_dead_letters(self) -> None:
        """
        扫描到期的死信，按 **(config_id, bill_type)** 分组精准重投。

        <p><b>精准到单据类型（本轮改造）</b>：旧实现按 config_id 去重，然后触发整个配置的
        增量同步 —— 一件「收款单」失败会把该配置的 28 类单据全重跑一遍，既打源站接口，
        又把本已正常的类型重新拉一遍。现在改为按 (config_id, bill_type) 分组，
        每组只触发 `bill_types=[该类型]` 的增量同步（trigger_type=retry）。</p>

        <p><b>单条重放仍未实现</b>：源适配器没有「按单号拉取单张单据」的通用契约
        （各平台接口形态不同，逐条重放得为每个平台各写一套），所以这里做到的是
        「按单据类型精准重投」—— 粒度是一类单据，不是一张单据。切勿把本方法
        当成单条重放使用。</p>

        <p><b>每轮上限</b> `MAX_GROUPS_PER_RUN`：一轮最多派发 10 组，避免一次把源站打爆；
        超出的组**不标记**，下一轮（间隔
        `DEAD_LETTER_RETRY_INTERVAL_MINUTES` 分钟）继续。</p>

        <p><b>标记策略</b>：
        <ul>
          <li>配置正在跑（`self._running`）→ 跳过且**不标记**，下一轮再试，
              而不是像旧实现那样先全局 mark_attempted 再跳过（等于白等一个退避窗口）；</li>
          <li>派发成功后 → 对该组的死信 id 调 `mark_attempted`（推后一个退避窗口）；</li>
          <li>派发抛异常 → 调 `rollback_attempted` 把 `next_retry_at` 拉回当前，
              下一轮立刻重试（attempts 不扣减，由 record_failure 维护，
              只有真正再失败才会累加并最终转 dead 告警）。</li>
        </ul></p>

        <p>无论有无派发，最后都跑 `_alert_new_dead()`（行为保留）。</p>
        """
        try:
            pending = await due_dead_letters()
        except Exception as e:
            logger.error("读取待重投死信失败: {}", e)
            return

        # ── 按 (config_id, bill_type) 分组；无 config_id 或 bill_type 的行无从精准重投 ──
        groups: Dict[Tuple[int, str], List[int]] = {}
        ungroupable = 0
        for row in pending:
            config_id = row.get("config_id")
            bill_type = (row.get("bill_type") or "").strip()
            if not config_id or not bill_type:
                ungroupable += 1
                continue
            groups.setdefault((int(config_id), bill_type), []).append(int(row["id"]))

        if ungroupable:
            logger.warning(
                "死信重投：{} 条记录缺少 config_id/bill_type，无法按类型重投（保持 pending 等人工处理）",
                ungroupable,
            )

        total_groups = len(groups)
        # 只取前 MAX_GROUPS_PER_RUN 组；其余留到下一轮（不标记）
        batch = list(groups.items())[:MAX_GROUPS_PER_RUN]
        dispatched = 0
        skipped_running = 0

        for (config_id, bill_type), ids in batch:
            # 同一 config 在跑 → 本轮不派发、不标记，下一轮自然再被扫到
            if config_id in self._running:
                skipped_running += 1
                logger.info(
                    "配置 {} 正在同步，本轮跳过死信重投：billType={} 条数={}",
                    config_id, bill_type, len(ids),
                )
                continue

            try:
                await self._orchestrator.sync_config(
                    config_id=config_id,
                    sync_type="incremental",
                    trigger_type="retry",
                    bill_types=[bill_type],
                )
            except Exception as e:
                # 派发本身失败（没跑起来）→ 回滚时间闸门，下一轮立即重试
                logger.error(
                    "死信重投派发失败 configId={} billType={} 条数={}: {}",
                    config_id, bill_type, len(ids), e,
                )
                try:
                    await rollback_attempted(ids)
                except Exception as e2:                      # noqa: BLE001
                    logger.error("回滚死信重投标记失败（下一轮将延后）: {}", e2)
                continue

            # 只有真正派发出去才标记；标记失败不影响下一组继续跑
            try:
                await mark_attempted(ids)
            except Exception as e:                           # noqa: BLE001
                logger.error(
                    "标记死信已重投失败 configId={} billType={}: {}",
                    config_id, bill_type, e,
                )
            dispatched += 1

            # 礼貌间隔：组间给源站喘息，避免被限流
            await asyncio.sleep(_GROUP_DISPATCH_GAP_SECONDS)

        logger.info(
            "死信重投：本轮 groups={} dispatched={} skipped-running={} skipped-limit={}",
            total_groups, dispatched, skipped_running, max(0, total_groups - len(batch)),
        )

        await self._alert_new_dead()

    async def _check_source_refs(self) -> None:
        """
        周期巡检「单据来源引用」：`source_order` 有值却解析不到源单的行 >0 即告警。

        **只读**：只扫描与告警，不改数据；补引用由同步管线末步负责（见 core/source_ref.py）。
        巡检失败（如库暂时不可用）只记日志，绝不影响调度器其它作业。
        """
        try:
            from core.source_ref import check_and_alert_dangling_source_refs

            await check_and_alert_dangling_source_refs()
        except Exception as e:
            logger.error("单据来源引用巡检失败: {}", e)

    async def _scan_sync_alerts(self) -> None:
        """
        周期自检同步异常（零记录 / 水位停滞 / 凭据失效 / DLQ 增长）并推 webhook。

        <p>**只读**：具体检查与去重都在 `core/alerts.py`（见 `check_anomalies`）。</p>

        <p>这里**只 warning**：告警自检属于观测能力，任何异常（库暂时连不上、
        `sync_watermark` 未建表…）都不该让调度器报错刷屏或影响同步作业 ——
        因为「看门狗自己出错」而干扰业务同步，是本末倒置。</p>
        """
        try:
            from core.alerts import check_anomalies

            result = await check_anomalies()
            if result.get("alerts"):
                logger.warning(
                    "同步异常自检发出 {} 条告警（{}）",
                    result["alerts"], result.get("findings"),
                )
        except Exception as e:                       # noqa: BLE001
            logger.warning("同步异常自检执行失败（不影响调度）: {}", str(e)[:200])

    async def _scan_deletions(self) -> None:
        """
        每日「源端删除对账」：扫出「本地有、源端不可见」的单据主键并告警。

        <p><b>只告警，绝不删数据</b>：`core/deletion.py` 的 `scan_and_alert_deletions`
        只做只读对账 + `send_alert`，一个 UPDATE/DELETE 都没有。真正的软删只发生在
        人工确认后调用的 `POST /api/sync/deletion/soft-delete`。</p>

        <p>为什么原因不能自动推断：源端"看不见"可能是删除，也可能是权限收窄、
        红冲后原单消失、报表口径变化，或我们只翻了几页（`truncated`）。
        把"看不见"当"不存在"去删 = 不可逆的数据损失。</p>

        <p>异常只 warning：这是观测任务，失败不能影响同步调度。</p>
        """
        try:
            from core.deletion import scan_and_alert_deletions

            result = await scan_and_alert_deletions()
            if result.get("totalMissing"):
                logger.warning(
                    "源端删除对账：{} 条配置共发现 {} 条候选（告警 {} 条，未删除任何数据）",
                    result.get("configs"), result.get("totalMissing"), result.get("alerted"),
                )
            else:
                logger.debug("源端删除对账：未发现候选（{} 条配置）", result.get("configs"))
        except Exception as e:                       # noqa: BLE001
            logger.warning("源端删除对账执行失败（不影响调度）: {}", str(e)[:200])

    async def _scan_master_deletions(self) -> None:
        """
        每日「资料删除对账」：扫出商品/客户/供应商/物流/仓库/品牌/单位/区域/标签里
        「本地有、源端不可见」的编码并告警。

        <p><b>只告警，绝不删数据</b>：`core/master_deletion.py` 的
        `scan_and_alert_master_deletions` 只做只读差集 + `send_alert`，一个 UPDATE 都没有。
        真正的软删只发生在人工确认后调用的
        `POST /api/sync/master-deletion/soft-delete`（需 dry_run=false +
        confirm=MASTER_SOFT_DELETE）。</p>

        <p>为什么资料不能自动删：源端\"看不见\"可能是删除，也可能是权限收窄、分页截断、
        源接口口径变化。把\"看不见\"当\"不存在\"去删 = 不可逆的数据损失（档案被软删后，
        历史单据的引用会一起\"消失\"）。</p>

        <p>异常只 warning：这是观测任务，失败不能影响同步调度。</p>
        """
        try:
            from core.master_deletion import scan_and_alert_master_deletions

            result = await scan_and_alert_master_deletions()
            if result.get("totalMissing"):
                logger.warning(
                    "资料删除对账：{} 条配置共发现 {} 条候选（告警 {} 条，未删除任何数据）",
                    result.get("configs"), result.get("totalMissing"), result.get("alerted"),
                )
            else:
                logger.debug("资料删除对账：未发现候选（{} 条配置）", result.get("configs"))
        except Exception as e:                       # noqa: BLE001
            logger.warning("资料删除对账执行失败（不影响调度）: {}", str(e)[:200])

    async def _alert_new_dead(self) -> None:
        """把「上一轮之后新转入 dead」的记录发一次告警（同一条不重复通知）。"""
        try:
            records = await new_dead_letters_since(self._last_dead_alert_at)
            if records:
                await alert_dead_letters(records)
            self._last_dead_alert_at = datetime.now()
        except Exception as e:
            logger.error("死信告警检查失败: {}", e)

    async def run_once_full(self) -> Dict[str, Any]:
        """手动执行一次全量同步（所有启用配置）"""
        return await self._orchestrator.run_full_sync()

    async def run_once_incremental(self) -> Dict[str, Any]:
        """手动执行一次增量同步（所有启用配置）"""
        return await self._orchestrator.run_incremental_sync()

    def stop(self) -> None:
        """停止调度器"""
        self._started = False
        if self._refresh_task and not self._refresh_task.done():
            self._refresh_task.cancel()
        if self._scheduler.running:
            self._scheduler.shutdown(wait=False)
            logger.info("调度器已停止")
