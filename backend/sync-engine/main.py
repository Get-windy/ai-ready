#!/usr/bin/env python
"""
同步引擎主入口

启动同步引擎，支持以下运行模式:
1. **daemon**: 以守护进程模式运行，按调度计划自动执行所有租户的同步（默认）
2. **full**: 立即对所有租户执行一次全量同步后退出
3. **incremental**: 立即对所有租户执行一次增量同步后退出
4. **once**: 使用环境变量中的单个租户配置执行一次同步（传统模式）

用法:
    python main.py                       # 守护进程模式
    python main.py --mode full           # 对所有租户全量同步
    python main.py --mode incremental    # 对所有租户增量同步
    python main.py --mode once           # 使用 SOURCE_USERNAME/PASSWORD 单次同步
"""
from __future__ import annotations

import argparse
import asyncio
import os
import signal
import sys
import threading
import time
from datetime import datetime
from typing import List, Optional

from loguru import logger

from config import settings
from core.pipeline import SyncPipeline
from logger import setup_logger

# 调度器全局锁的 key（见 core/distributed_lock.py）。
# 多副本部署时**只有一个副本**能持有它：只有持有者注册 cron / 死信重投 / 对账等定时作业，
# 其余副本只提供 HTTP API。不这么做的话，N 个副本各跑一份 cron ⇒ 同一配置被重复同步 N 次。
SCHEDULER_LOCK_KEY = "sync:scheduler"


async def _init_engine_state_tables() -> None:
    """
    建引擎内部状态表：**配额**（跨副本令牌桶 / 每日预算 / AIMD）与**风控**（kill switch 表）。

    <p>为什么放在启动流程里：这两张表是"多副本 / 重启后仍然记得"的唯一载体 ——
    配额不落库，N 个副本各按自己的速率打源站；风控不落库，某个副本识别到挑战并重启后
    "忘了"，又继续对外发请求，而源站那边的风控记忆还在。</p>

    <p>⚠️ **失败不影响启动**：两个 `init_schema()` 自身都是失败安全的（内部只 warning），
    这里再包一层是因为"建表"这件事本身也调用外部模块 —— 保护性设施不该有能力拦住引擎启动。
    没建成时它们各自降级（配额只走进程内、风控只走本地文件），同步照跑。</p>

    <p>调用点在 `run_once_legacy()` / `run_daemon()` **最前面**：两条主链路都要有，
    不能只在 daemon 里建（once 模式与 daemon 共用同一批状态表）。</p>
    """
    from core import quota, risk_guard

    for mod, name in ((quota, "配额"), (risk_guard, "风控")):
        try:
            await mod.init_schema()
        except Exception as e:  # noqa: BLE001
            logger.warning("{}内部表初始化失败（不影响启动）: {}", name, e)


async def run_once_legacy(
    bill_types: Optional[List[str]],
    full: bool = False,
) -> None:
    """
    传统单租户模式：使用环境变量中的 SOURCE_USERNAME/PASSWORD 执行同步

    仅在没有 sync_data_source 表或需要测试单个配置时使用。

    :param full: **强制全量重拉**，不看增量水位。补历史数据（例如给早年导入的单据
        回填明细）必须用它：默认的 incremental 会先查 `get_last_sync_time`，
        而 once 模式用的是 `SOURCE_CONFIG_ID`（默认 0）—— 第一次跑完就留下了
        sync_history，第二次起水位生效、直接"成功=0 条"，看起来跑通了其实一条没重拉
        （2026-09-30 实测踩到）。
    """
    from adapters.sources import create_source
    from adapters.targets.ai_ready import AiReadyTargetAdapter
    from core import relay

    # 本地中转同步：启动后台轮询（每 5s 读一次 sync_relay_config）。
    # 放在**最前面** —— 下面第一件事就是 `source.authenticate()`（登录），
    # 登录走的就是 ql361 的 HTTP 客户端，必须在那之前知道要不要走代理。
    # relay.start 自身幂等且失败安全（读不到表就保持直连），不会阻塞同步。
    await relay.start()

    # 先建内部状态表（配额 / 风控），再读配置、登录 —— 失败安全，不阻断启动。
    # 放在**最前面**的原因：后面每一步都可能对外发请求（登录就是第一个），
    # 而风控表/配额表是"跨副本、跨重启"的唯一记忆载体，能建就先建。
    await _init_engine_state_tables()

    username = settings.SOURCE_USERNAME
    password = settings.SOURCE_PASSWORD

    if not username or not password:
        print(
            "错误: 请设置 SOURCE_USERNAME 和 SOURCE_PASSWORD 环境变量\n"
            "或创建 .env 文件"
        )
        sys.exit(1)

    # 同步数据必须归属某个租户：once 模式必须显式给出 SOURCE_TENANT_ID
    if int(settings.SOURCE_TENANT_ID or 0) <= 0:
        print(
            "错误: once 模式必须设置 SOURCE_TENANT_ID（同步数据要归属的租户）\n"
            "多租户场景请改用 --mode incremental/full（配置取自 sync_data_source 表）"
        )
        sys.exit(1)

    source = create_source(
        settings.SOURCE_TYPE,
        username=username,
        password=password,
        base_url=settings.SOURCE_BASE_URL,
    )
    target = AiReadyTargetAdapter(db_url=settings.db_url)

    pipeline = SyncPipeline(
        source=source,
        target=target,
        tenant_id=settings.SOURCE_TENANT_ID,
        config_id=settings.SOURCE_CONFIG_ID,
        config_name="once-mode",
        trigger_type="manual",
        page_size=settings.PAGE_SIZE,
        page_delay=settings.PAGE_DELAY,
        max_retries=settings.MAX_RETRIES,
        retry_delay=settings.RETRY_DELAY,
    )

    try:
        await source.authenticate()
        results = (await pipeline.run_full_sync(bill_types) if full
                   else await pipeline.run_incremental_sync(bill_types))
        total_success = sum(r.success_count for r in results.values())
        total_failed = sum(r.failed_count for r in results.values())
        logger.info("同步完成{}: 成功={}, 失败={}", "（全量重拉）" if full else "",
                    total_success, total_failed)
    finally:
        await source.close()
        await target.close()


async def run_multi_tenant(mode: str) -> None:
    """多租户模式：从数据库读取所有启用配置，逐租户同步"""
    from core import relay

    # 本地中转同步：先起轮询（每 5s 读一次 sync_relay_config），再登录/发请求。
    # 幂等，与 once / daemon 共用同一个后台任务。
    await relay.start()

    # 与 once / daemon 一致：先把配额与风控的内部状态表建好（失败安全）。
    await _init_engine_state_tables()

    from core.orchestrator import TenantSyncOrchestrator

    orchestrator = TenantSyncOrchestrator(
        page_size=settings.PAGE_SIZE,
        page_delay=settings.PAGE_DELAY,
        max_retries=settings.MAX_RETRIES,
        retry_delay=settings.RETRY_DELAY,
    )

    if mode == "full":
        await orchestrator.run_full_sync()
    else:
        await orchestrator.run_incremental_sync()


async def run_daemon() -> None:
    """守护进程模式：按调度计划自动同步所有租户

    **多副本语义**（见 core/distributed_lock.py）：

        · HTTP API **每个副本都起**（后端负载均衡打到哪个副本都能受理请求）；
        · 调度器（cron / 死信重投 / 对账等定时作业）**只由一个副本起** ——
          启动前先抢 PostgreSQL advisory lock `sync:scheduler`，
          抢到的副本才 `scheduler.start()`；抢不到的副本只提供 API。
          否则 N 个副本各跑一份 cron，同一配置被重复同步 N 次。

    ⚠️ 已知限制（本次不做）：
        · 跨副本的 pause / cancel 不共享 —— 暂停/停止只作用在**本副本**正在跑的作业上；
        · 调度权不迁移：持有调度锁的副本退出后，其余副本**不会**自动接管，
          要等到该副本重启（重新抢锁）或人工重启另一个副本。
    """
    from scheduler import SyncScheduler

    scheduler = SyncScheduler()
    stop_event = asyncio.Event()

    # 本地中转同步：起轮询任务（每 5s 读一次 sync_relay_config），必须早于任何对外请求。
    # 幂等：run_once / run_multi_tenant 已经起过就直接复用同一个后台任务。
    from core import relay

    await relay.start()

    # 建内部状态表（配额 / 风控）—— 放在最前面，失败安全、不阻断启动。
    # 多副本下每个副本都要建：它们各自要与同一批表对齐（CREATE IF NOT EXISTS 幂等）。
    await _init_engine_state_tables()

    # 调度器全局锁（整个进程生命周期持有；PG 会话断开 = 自动释放）
    sched_lock = None

    def _handle_stop() -> None:
        logger.info("收到停止信号，正在关闭...")
        scheduler.stop()
        stop_event.set()

    if os.name != "nt":
        loop = asyncio.get_event_loop()
        for sig in (signal.SIGINT, signal.SIGTERM):
            loop.add_signal_handler(sig, _handle_stop)

    # 启动 HTTP API 服务器
    from api_server import run_api_server, set_shutdown_hook

    # 让后端能**优雅停掉**引擎（用户口径：外链同步按需使用，用完要能停）。
    # 不注册这个回调的话，停止只能靠 kill —— 那会留下"跑了一半的作业 + 半截状态"。
    set_shutdown_hook(_handle_stop)
    api_task = asyncio.create_task(run_api_server())

    def _on_api_task_done(task: "asyncio.Task") -> None:
        """API 起不来就退出，别留一个**没有 HTTP 接口的空壳**常驻。

        典型场景（2026-10-29 实报）：上一个假死进程还占着 9800，新进程绑端口失败，
        却继续跑调度器 ⇒ 后端每次探活失败又 spawn 一个，堆积成 4 个 python 进程，
        问题反而更难定位。
        """
        if task.cancelled():
            return
        exc = task.exception()
        if exc is None:
            # 正常返回 = `run_api_server` 已完成 `site.start()`，监听由 aiohttp 的 runner 保持，
            # 这不是"服务停止"，不能据此退出（否则引擎一起来就自杀）。
            return
        logger.error("HTTP API 服务启动/运行失败，引擎退出: {}", exc)
        _handle_stop()

    api_task.add_done_callback(_on_api_task_done)

    # ── 事件循环卡死看门狗 ──
    # 同步写库用的是阻塞式 psycopg2，一旦卡在行锁等待上，事件循环（含 /health）就不再推进，
    # 但进程还占着端口。这里用**独立线程**盯着协程心跳：超过阈值没推进就强制退出进程、
    # 把端口让出来，后端下一次热启动才能重新拉起来。
    tick = {"at": time.monotonic()}
    stall_seconds = int(os.environ.get("SYNC_LOOP_STALL_SECONDS", "180"))

    async def _loop_ticker() -> None:
        while not stop_event.is_set():
            tick["at"] = time.monotonic()
            await asyncio.sleep(1.0)

    def _loop_watchdog() -> None:
        while not stop_event.is_set():
            time.sleep(5)
            silent = time.monotonic() - tick["at"]
            if silent > stall_seconds:
                logger.error("事件循环已卡死 {:.0f}s（>{}s），强制退出进程以释放端口",
                             silent, stall_seconds)
                os._exit(1)

    asyncio.create_task(_loop_ticker())
    threading.Thread(target=_loop_watchdog, name="loop-watchdog", daemon=True).start()

    async def backend_watchdog() -> None:
        """
        看门狗：**系统平台（后端）停了，引擎也跟着停**。

        用户口径（2026-10-15）：「外链同步如果系统平台停止了，这个外链同步也停止」——
        同步能力是系统的一部分，平台都没了、引擎还在后台连外部平台拉数据，是不可接受的。

        ⚠️ **只对"受管模式"生效**：只有**收到过后端心跳**才受管。
        手动 `python main.py` 起引擎时没人发心跳（`backend_silent_seconds()` 返回 -1），
        看门狗不管它 —— 否则调试时最需要它活着，它反而自己退了。
        """
        from api_server import backend_silent_seconds

        timeout = int(os.environ.get("SYNC_BACKEND_TIMEOUT_SECONDS", "90"))
        while not stop_event.is_set():
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=30)
                return                      # 收到停止信号，正常退出
            except asyncio.TimeoutError:
                pass
            silent = backend_silent_seconds()
            if silent < 0:
                continue                    # 从未收到心跳 = 手动模式，不受管
            if silent > timeout:
                logger.warning("系统平台已停止（静默 {:.0f}s > {}s），同步引擎随之退出",
                               silent, timeout)
                _handle_stop()
                return

    async def idle_autostop() -> None:
        """
        **同步跑完就停引擎** —— 外链同步按需使用、用完就停（用户口径 2026-10-16）。

        为什么要有：原先只有「手动点停止」与「平台停了连带停」两条停机路径，同步跑完引擎
        会一直挂着 ⇒ 用户看到「同步完成了它不自动停止」。引擎常驻没有意义：它是被后端
        按需拉起来的，下一次同步时后端会再热启动它（SyncEngineLauncher#ensureRunning）。

        三道闸，缺一不可，否则会误停：
          ① 本进程**至少跑完过一次作业**（刚被拉起、触发请求还在路上的不能停）；
          ② 当前没有正在跑的作业，且距上次结束已超过宽限期
             （`SYNC_IDLE_TIMEOUT_SECONDS`，默认 120s —— 给"用户马上又点一次"留余量）；
          ③ **没有任何配置开着定时同步** —— 调度器注册了 cron 作业时不能停，
             否则等于把租户的定时同步静默关掉（`_registered` 非空即有此情况）。
        """
        from api_server import has_running_jobs, seconds_since_last_job

        grace = int(os.environ.get("SYNC_IDLE_TIMEOUT_SECONDS", "120"))
        while not stop_event.is_set():
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=15)
                return                      # 收到停止信号，正常退出
            except asyncio.TimeoutError:
                pass
            if scheduler._registered:        # 有定时作业 ⇒ 引擎必须活着
                continue
            if has_running_jobs():
                continue
            idle = seconds_since_last_job()
            if idle is None or idle < grace:
                continue                     # 还没跑过作业，或刚跑完还在宽限期内
            logger.info("同步已空闲 {:.0f}s（>{}s）且无定时作业，引擎自动退出（按需使用）",
                        idle, grace)
            _handle_stop()
            return

    watchdog_task = asyncio.create_task(backend_watchdog())
    autostop_task = asyncio.create_task(idle_autostop())

    try:
        # ── 抢调度器全局锁（多副本：只有一个副本能拿到）──
        #
        # 必须在 `scheduler.start()` **之前**抢：先注册 cron 再判定就晚了（作业已经在跑）。
        # 抢锁走 asyncio.to_thread（psycopg2 是阻塞的，不能在事件循环里 connect）。
        # 抢到后这条**专用连接**整个进程生命周期保持打开 —— 会话级锁，连接断 = 锁释放，
        # 进程被 kill 时 PG 自动回收，不留僵尸锁。
        from core.distributed_lock import acquire_async, release_async

        sched_lock = await acquire_async(SCHEDULER_LOCK_KEY)
        is_scheduler_owner = sched_lock is not None

        # 先把上一轮进程遗留的「进行中」日志标成失败 —— 否则同步历史会一直显示"执行中"，
        # 用户既看不出那次同步其实早就断了，也看不出它究竟跑了多久
        # （2026-10-15：一次同步在 905 上转了 20 小时，历史上一直挂着"执行中"）。
        #
        # ⚠️ 多副本注意：这条 UPDATE 按 `start_time < 本进程启动时刻` 收口，**不区分副本**。
        #    若另一个副本此刻正在同步（它的行 start_time 早于本进程启动），会被本副本标成
        #    失败。所以只让**持调度锁的副本**做清理；其余副本只记日志不写库。
        if is_scheduler_owner:
            try:
                from adapters.targets.ai_ready import AiReadyTargetAdapter
                _target = AiReadyTargetAdapter(db_url=settings.db_url)
                n = await _target.mark_interrupted_running_logs(datetime.now())
                if n:
                    logger.warning("清理遗留的『执行中』同步日志：{} 条已标记为「中断」", n)
                await _target.close()
            except Exception as e:                        # noqa: BLE001
                logger.warning("清理遗留同步日志失败（不阻断引擎启动）: {}", e)
        else:
            logger.debug("本副本不持有调度器锁，跳过遗留『执行中』日志清理（由调度副本负责）")

        if is_scheduler_owner:
            scheduler.start()
            logger.info("同步引擎已启动（守护进程模式，本副本持有调度器锁）")
        else:
            # 只提供 API：不注册 cron、不跑死信重投/对账等定时作业。
            # 注意 `_registered` 会保持为空 ⇒ idle_autostop 的「有定时作业就不能停」那道闸
            # 对非调度副本不起作用（它本来就是按需副本，空闲退出是对的）。
            logger.warning("另一个副本持有调度器锁，本副本只提供 API，不注册 cron")

        if os.name == "nt":
            try:
                await stop_event.wait()
            except KeyboardInterrupt:
                _handle_stop()
        else:
            await stop_event.wait()

    finally:
        api_task.cancel()
        scheduler.stop()
        # 释放调度器锁（先关连接 = PG 也会自动释放；显式释放便于日志确认）
        if sched_lock is not None:
            try:
                await release_async(sched_lock)
                logger.info("已释放调度器锁 {}", SCHEDULER_LOCK_KEY)
            except Exception as e:                        # noqa: BLE001
                logger.warning("释放调度器锁失败（进程退出后 PG 会自动回收）: {}", e)
        from core.db import close_engine
        await close_engine()
        logger.info("同步引擎已关闭")


def _parse_args() -> argparse.Namespace:
    """解析命令行参数"""
    parser = argparse.ArgumentParser(
        description="通用数据同步引擎 - AI-Ready",
    )
    parser.add_argument(
        "--mode",
        choices=["daemon", "full", "incremental", "once"],
        default="daemon",
        help="运行模式（默认: daemon）",
    )
    parser.add_argument(
        "--bill-types",
        nargs="*",
        help="要同步的单据类型代码（仅 once 模式有效）",
    )
    parser.add_argument(
        "--full",
        action="store_true",
        help="仅 once 模式：强制全量重拉，不看增量水位（补历史数据/回填明细时用）",
    )
    return parser.parse_args()


async def main() -> None:
    """主函数"""
    setup_logger()
    args = _parse_args()

    logger.info("同步引擎启动 [mode={}]", args.mode)

    if args.mode == "daemon":
        await run_daemon()
    elif args.mode == "once":
        await run_once_legacy(args.bill_types, full=args.full)
    else:
        await run_multi_tenant(args.mode)


if __name__ == "__main__":
    asyncio.run(main())
