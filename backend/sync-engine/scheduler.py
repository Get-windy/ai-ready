"""
同步调度器

基于 APScheduler。**按每条同步配置自己的 cron 定时**（租户级调度），
而不是所有租户共用一个全局 cron —— 不同的外部平台/客户对同步频率的要求不同。

调度源仍是 `sync_data_source`：配置页改了 cron 或启停配置后，
最长 `SCHEDULE_REFRESH_INTERVAL` 秒内自动生效（无需重启引擎）。
"""
from __future__ import annotations

import asyncio
from datetime import datetime
from typing import Any, Dict, List, Optional, Set

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.cron import CronTrigger
from loguru import logger

from config import settings
from core.db import get_auto_sync_configs
from core.dead_letter import (
    alert_dead_letters,
    due_dead_letters,
    mark_attempted,
    new_dead_letters_since,
)
from core.job_recorder import (TRIGGER_CRON, finish_job, job_context,
                               new_job_id, start_job, stats_from_master,
                               summarize_results)
from core.orchestrator import TenantSyncOrchestrator

# 每个配置的作业 id 前缀
_JOB_PREFIX = "cfg_"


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
        self._registered: Dict[int, str] = {}    # config_id -> cron（用于检测变更）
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

            cron = (config.get("sync_cron") or "").strip() or settings.DEFAULT_TENANT_CRON
            if self._registered.get(config_id) == cron:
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

            # 自动同步**固定走增量**（用户口径 2026-10-18：「自动同步以后就定时执行
            # 自动增量更新」）。`sync_mode=full` 只影响手动入口的默认值，不再让定时
            # 任务整批重灌 —— 全量重拉必须由人显式触发（页面「重跑」）。
            sync_type = "incremental"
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
            self._registered[config_id] = cron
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
            logger.info("移除已停用的同步作业: configId={}", stale_id)

    async def _run_config(self, config_id: int, sync_type: str) -> None:
        """执行单个配置的同步（防同配置并发）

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
        扫描到期的死信并重新触发其所属配置的同步。

        设计取舍：**不逐条精确重投单张单据** —— 源适配器没有「按单号拉取」的通用契约，
        逐条重投得为每个平台各写一套。改为重新触发该配置的增量同步：增量窗口会覆盖
        失败的记录；重投后若仍失败，`record_failure` 会把 attempts 累加，
        达到 `DEAD_LETTER_MAX_ATTEMPTS` 自动转 dead 并告警。
        """
        try:
            pending = await due_dead_letters()
        except Exception as e:
            logger.error("读取待重投死信失败: {}", e)
            return

        if pending:
            # 同一配置只重跑一次，不必按死信条数跑 N 次
            config_ids = sorted({int(r["config_id"]) for r in pending if r.get("config_id")})
            await mark_attempted([int(r["id"]) for r in pending])
            logger.info("死信重投：待处理 {} 条，涉及 {} 个配置", len(pending), len(config_ids))
            for config_id in config_ids:
                if config_id in self._running:
                    logger.info("配置 {} 正在同步，本轮死信重投跳过", config_id)
                    continue
                try:
                    await self._orchestrator.sync_config(
                        config_id=config_id,
                        sync_type="incremental",
                        trigger_type="cron",
                    )
                except Exception as e:
                    logger.error("死信重投执行失败 configId={}: {}", config_id, e)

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
