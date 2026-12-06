"""
多租户同步编排器

从数据库读取租户的同步配置（`sync_data_source`），为每条配置创建
SourceAdapter + TargetAdapter，执行同步。

**数据隔离策略**：每条同步记录、每一行业务数据都关联配置所属的 tenant_id。
同步只做入站（外部平台 → 本系统），绝不回写外部平台。
"""
from __future__ import annotations

import asyncio
import contextvars
from typing import Any, Dict, List, Optional

from loguru import logger

from adapters.mapping import BILL_TYPE_TABLE_MAPPING
from core.db import (analyze_tables, get_config_by_id, get_tenant_configs,
                     phase_allows_sync, touch_last_sync_time)
from core.pipeline import SyncPipeline, SyncResult

# 每条配置一把锁：手动触发与定时任务可能同时打到同一配置上，
# 没有它会出现两条流水同时写同一租户的同一批单据（重复明细、进度互相覆盖）。
_config_locks: Dict[int, asyncio.Lock] = {}

# **引擎全局单飞**：同一时刻只跑一个同步作业。
#
# 为什么每配置一把锁还不够（2026-10-29 实报，页面全部请求 30s 超时）：
# 基础资料走 `psycopg2`（阻塞式，直接跑在事件循环线程上），单据同步走 asyncpg。
# 两条作业并发写同一批表时，psycopg2 在行锁上等，而持锁的 async 事务又需要
# 事件循环去 commit ⇒ 互等，事件循环永久卡死，连 `/health` 都不响应。
# 这一层保证"同一时刻只有一个作业在写库"，把并发面收掉。
_SYNC_LOCK = asyncio.Lock()

# 递归标记：`sync_config` 持锁后会调用 `sync_master`，不能让它再抢一次锁。
_IN_SYNC: contextvars.ContextVar[bool] = contextvars.ContextVar("_IN_SYNC", default=False)

# 前面那些锁都是**进程内**的（asyncio.Lock），多副本部署时互不相识。所以拿到进程内锁之后，
# 还要再抢一把 **PostgreSQL advisory lock**（config 级，key = `sync:config:<id>`），
# 让同一配置在所有副本上只跑一份（见 core/distributed_lock.py）。抢不到就**直接返回
# "另一副本正在同步该配置"**，不排队、不标失败 —— 排队可能一等几小时。
#
# ⚠️ 本次只解决"重复同步"：跨副本的 pause / cancel 仍然不共享（core/pause.py 是纯内存的）。


async def _acquire_config_lock(config_id: int):
    """
    抢 config 级跨副本锁。

    Returns:
        (kind, handle)：
          · ("acquired", AdvisoryLock) —— 抢到了，**必须在 finally 里** `_release_config_lock`
          · ("busy", None)             —— 另一副本持有该配置，本次不执行
          · ("degraded", None)         —— 锁服务异常/不可用，退回进程内锁语义（照常执行）
    """
    from core.distributed_lock import acquire_async, config_lock_key

    key = config_lock_key(config_id)
    try:
        lock = await acquire_async(key)
    except Exception as e:                      # noqa: BLE001
        # 锁服务本身出问题（缺 psycopg2、驱动异常…）不该把同步全停：退化成单副本语义。
        logger.warning("跨副本锁不可用（{}），配置 {} 退回进程内锁语义: {}",
                       key, config_id, str(e)[:200])
        return "degraded", None

    if lock is None:
        # 既可能是「另一副本持有」，也可能是「连不上库」（AdvisoryLock.acquire 已打 warning）。
        # 两种都按"本次不执行"处理 —— 进程内锁已经拿到，说明本副本没有并发在跑；
        # 此时连库都连不上，同步本来也跑不成（取配置、写库都要库）。
        return "busy", None

    return "acquired", lock


async def _release_config_lock(lock) -> None:
    """释放 config 级跨副本锁（异常只记 warning，绝不影响同步结果）"""
    if lock is None:
        return
    from core.distributed_lock import release_async

    try:
        await release_async(lock)
    except Exception as e:                      # noqa: BLE001
        logger.warning("释放跨副本配置锁失败（进程退出/会话断开时 PG 会自动回收）: {}",
                       str(e)[:200])


async def _acquire_sync_lock() -> bool:
    """**非阻塞**地拿全局同步锁（同步作业可能跑几小时，绝不排队等）。"""
    try:
        await asyncio.wait_for(_SYNC_LOCK.acquire(), timeout=0.05)
        return True
    except asyncio.TimeoutError:
        return False


def active_config_ids() -> List[int]:
    """
    当前**正在同步**的配置 id（锁被持有的那些）。

    <p>供「同一时段多个租户跑同一个外链平台」的提示用（见 api_server.list_active）：
    各租户账号不同、本可并行，但都从**同一个出口 IP** 出去 ——
    平台一旦按 IP 限流，后起的那个会被前面那个拖慢甚至打挂。</p>
    """
    return [cid for cid, lock in _config_locks.items() if lock.locked()]


def sync_busy() -> bool:
    """当前是否有同步作业在跑（供 API 层在**派发作业前**就拒绝并发触发，给出准确提示）。"""
    return _SYNC_LOCK.locked()


class TenantSyncOrchestrator:
    """
    多租户同步编排器

    Args:
        page_size: 每页记录数
        page_delay: 翻页间隔秒数
        max_retries: 每页最大重试次数
        retry_delay: 重试间隔秒数

    Examples:
        >>> orchestrator = TenantSyncOrchestrator()
        >>> results = await orchestrator.run_incremental_sync()
        >>> await orchestrator.sync_config(config_id=7, sync_type="incremental", trigger_type="manual")
    """

    def __init__(
        self,
        page_size: int = 100,
        page_delay: float = 0.5,
        max_retries: int = 3,
        retry_delay: float = 2.0,
    ):
        self.page_size = page_size
        self.page_delay = page_delay
        self.max_retries = max_retries
        self.retry_delay = retry_delay

    # ==================== 对外入口 ====================

    async def run_incremental_sync(
        self,
        tenant_ids: Optional[List[int]] = None,
    ) -> Dict[str, Any]:
        """对所有（或指定）租户执行增量同步"""
        return await self._run_sync(incremental=True, tenant_ids=tenant_ids, trigger_type="cron")

    async def run_full_sync(
        self,
        tenant_ids: Optional[List[int]] = None,
    ) -> Dict[str, Any]:
        """对所有（或指定）租户执行全量同步"""
        return await self._run_sync(incremental=False, tenant_ids=tenant_ids, trigger_type="cron")

    async def sync_config(
        self,
        config_id: int,
        sync_type: str = "incremental",
        trigger_type: str = "manual",
        bill_types: Optional[List[str]] = None,
        force: bool = False,
    ) -> Dict[str, Any]:
        """
        执行**单条配置**的同步（手动触发走这里）

        与定时任务的差别只在 trigger_type 与是否被调度器并发门控。

        Args:
            bill_types: **本次只跑这些单据类型**（None = 按配置的 bill_types）。
                用途（用户口径 2026-10-15）：同步历史里某一条（如"收款单"）失败了，
                要能**只重跑那一类**，而不是把整批 28 类全跑一遍。
            force: **强制重拉**（默认 False）。False 时，全量同步会跳过
                "上次已完整同步过"的单据类型 —— 用户口径「前面批次同步过的不能再重复同步」；
                只有用户显式点「重跑这条」才置 True（那时他要的就是从头再拉一遍）。
                增量同步不受此参数影响（它本来就只拉水位之后的新数据）。

        Returns:
            {
                "configId": ...,
                "tenantId": ...,
                "sourceType": ...,
                "syncType": ...,
                "results": {bill_type: SyncResult.to_dict()},
                "success": bool,
            }
        """
        if not _IN_SYNC.get():
            if not await _acquire_sync_lock():
                return {
                    "configId": config_id,
                    "success": False,
                    "message": "引擎正在执行其它同步作业，请稍后再试",
                    "results": {},
                }
            token = _IN_SYNC.set(True)
            try:
                return await self.sync_config(
                    config_id=config_id, sync_type=sync_type,
                    trigger_type=trigger_type, bill_types=bill_types, force=force)
            finally:
                _IN_SYNC.reset(token)
                _SYNC_LOCK.release()

        config = await get_config_by_id(config_id)
        if config is None:
            return {
                "configId": config_id,
                "success": False,
                "message": "同步配置不存在",
                "results": {},
            }

        # 迁移完成后租户可停用同步（status=0）：停用即不再手动/定时同步
        if int(config.get("status") or 0) != 1:
            return {
                "configId": config_id,
                "success": False,
                "message": "该同步已停用，如需继续同步请先在「外链同步」中启用",
                "results": {},
            }

        # 阶段三（internal_only）＝ 已弃用旧系统 ⇒ 拒绝一切同步，含手动触发。
        # 与 db.get_tenant_configs 的 SQL 过滤同一口径：那边让定时调度看不到它，
        # 这里拦住手动触发，两条入口都堵上。
        if not phase_allows_sync(config.get("phase")):
            return {
                "configId": config_id,
                "success": False,
                "message": "当前处于「只用本系统」阶段，同步已停止；"
                           "如需再次同步，请先把切换阶段调整为「外链为准」或「双系统并行」",
                "results": {},
            }

        lock = _config_locks.setdefault(config_id, asyncio.Lock())  # noqa: E501
        if lock.locked():
            return {
                "configId": config_id,
                "success": False,
                "message": "该配置的同步正在进行中，请稍后再试",
                "results": {},
            }

        async with lock:
            # ── ⓪ 跨副本锁（config 级）──
            # 进程内锁只挡住"同一进程里的并发"；另一副本（另一个 pod / 重启时的新旧进程）
            # 完全不认识它。这里再抢一把 PG advisory lock，让**同一配置**在所有副本上
            # 同一时刻只跑一份。抢不到就立刻返回（不排队、不标失败）。
            # 锁连接在整个同步期间保持打开（会话级锁：连接断 = 锁释放），结束时 finally 释放。
            lock_kind, dlock = await _acquire_config_lock(config_id)
            if lock_kind == "busy":
                logger.info("配置 {} 正被另一副本同步，本副本不重复执行", config_id)
                return {
                    "configId": config_id,
                    "tenantId": config.get("tenant_id"),
                    "success": False,
                    "busy": True,
                    "message": "另一副本正在同步该配置，请稍后再试",
                    "results": {},
                }
            try:
                return await self._sync_config_locked(
                    config=config, config_id=config_id, sync_type=sync_type,
                    trigger_type=trigger_type, bill_types=bill_types, force=force,
                )
            finally:
                await _release_config_lock(dlock)

    async def _sync_config_locked(
        self,
        *,
        config: dict,
        config_id: int,
        sync_type: str,
        trigger_type: str,
        bill_types: Optional[List[str]],
        force: bool,
    ) -> Dict[str, Any]:
        """`sync_config` 的实体（已持进程内锁 + 跨副本锁）"""
        # ── ① 暂停闸门（按**本条配置**判定，见 core/pause.py）──
        #
        # 页边界那次检查在 pipeline 里；这里堵的是"暂停期间又点了一次同步"：
        # 不拦的话会重新拉第一批、把断点（pages_fetched）往回写，用户看到的是
        # "明明暂停了还在跑"。被暂停时直接返回、不建 job、不碰台账 ——
        # 断点留在上一次那条 paused 的 sync_history 上，点「继续」后照常续传。
        #
        # ⚠️ 暂停状态**仍是进程内的**（core/pause.py 纯内存）：本次只解决"重复同步"，
        #    跨副本的暂停/取消不在范围内 —— 在 A 副本点暂停，不会让 B 副本停下来。
        from core.pause import pause_reason

        reason = pause_reason(config_id)
        if reason is not None:
            logger.warning(
                "配置 {} 处于暂停状态（{}），本次同步不执行（断点保留，点「继续」后照常续传）",
                config_id, reason,
            )
            return {
                "configId": config_id,
                "tenantId": config.get("tenant_id"),
                "success": False,
                "paused": True,
                "message": "该同步已暂停：请先点「继续」再同步（已完成页的断点已保留）",
                "results": {},
            }

        logger.info(
            "触发同步: configId={}, tenantId={}, source={}, type={}, trigger={}",
            config_id, config["tenant_id"], config["source_type"], sync_type, trigger_type,
        )
        # ── ② 先跑**基础资料**（只在整批同步时）──
        #
        # 用户口径（2026-10-15）：「一定要先同步基础数据，再同步，这样业务数据才有落点！」
        #
        # 为什么必须排在最前：业务单据的 `customer_id` / `product_id` / `supplier_id` /
        # `warehouse_id` / `salesman_id` / `handler_id` 全部指向**资料表**。资料不在库里时，
        # `resolve_record_fks` 只能把它们解析成 0 —— 页面表现为"客户、商品是空的"，
        # 而且**不报错**（清库前实测：库里只有 1981 条商品、1595 条往来单位，
        # 业务单据却写了 5 万多行，外键大面积为 0）。
        #
        # 只在 **bill_types 为空**（整批同步）时跑：用户点某一条的「重跑」时，
        # 不该顺带把几万条资料再拉一遍。
        master_result: Optional[Dict[str, Any]] = None
        if bill_types is None:
            try:
                # **增量**跑基础资料：刚同步成功过的资料项直接跳过。
                # 用户口径（2026-10-18）：重复点「立即同步」不该把整档资料再拉一遍
                # （商品/客户/供应商几万条，纯属冗余）。首次同步没有台账 ⇒ 仍会全跑；
                # 单项刷新走 /api/sync/master 的显式 kinds（不受 TTL 限制）。
                # schedule_images=False：图片本地化要等**单据同步结束后**再跑，
                # 否则和单据写入并发更新 erp_product 会互相死锁（2026-12-06 实测：
                # 本地化事务被 deadlock 打成 aborted，几百张图与部分明细一起失败）。
                master_result = await self.sync_master(config_id, trigger_type=trigger_type,
                                                       incremental=True,
                                                       schedule_images=False)
                logger.info("基础资料先行同步完成: {}", master_result.get("results"))
            except Exception as e:      # noqa: BLE001
                # 资料失败**不阻断**单据同步：能落的先落，资料下次再补。
                # 但要在返回值里留痕，绝不静默吞掉。
                logger.error("基础资料同步失败（不阻断后续单据同步）: {}", e)
                master_result = {"success": False, "message": str(e), "results": {}}

        # ── ③ 再跑业务单据 ──
        results = await self._sync_tenant(config, incremental=(sync_type != "full"),
                                          trigger_type=trigger_type,
                                          bill_types=bill_types,
                                          force=force)

        # 单据同步结束后再在后台补商品图片：此时没有并发写 erp_product 的事务，
        # 不会死锁；台账仍是 `master:image`，进度照常可见。
        try:
            from core.master_sync import _schedule_image_localization

            _schedule_image_localization(int(config["tenant_id"]), {
                "tenant_id": int(config["tenant_id"]),
                "config_id": config_id,
                "config_name": config.get("display_name") or config.get("source_type"),
                "source_type": config.get("source_type"),
                "trigger_type": trigger_type,
                "sync_type": sync_type,
            })
        except Exception as e:                      # noqa: BLE001
            logger.warning("启动商品图片本地化失败（不影响同步）: {}", str(e)[:160])
        return {
            "configId": config_id,
            "tenantId": config["tenant_id"],
            "sourceType": config["source_type"],
            "syncType": sync_type,
            # `partial` 不能算成功：它表示有失败行（含业务表写入失败）。
            # 原先只排除 `failed`，导致「业务表 0 成功 1 失败」的批次在任务状态里仍是 success。
            "success": all(r.status == "success" for r in results.values()) if results else False,
            "results": {bt: r.to_dict() for bt, r in results.items()},
            # 基础资料的同步结果一并回传（前端可据此告知"资料先同步了多少"）
            "master": master_result,
        }

    async def sync_master(
        self,
        config_id: int,
        kinds: Optional[List[str]] = None,
        trigger_type: str = "manual",
        incremental: bool = False,
        schedule_images: bool = True,
    ) -> Dict[str, Any]:
        """
        执行**基础资料**同步（商品/客户/供应商/仓库/银行账户/分类/标签/等级/价格关联）

        与单据同步分开的原因：单据同步只能顺带建出被单据用到的资料（实测商品 28、
        客户 15），而真实档案是商品 3283 / 客户 3357 —— 没被单据用到的资料一条也进不来。
        用户要的「配好账号密码就能完整同步」必须单独跑这一步。

        ⚠️ **本步骤不受 `bill_types` 控制**，两者是不同的东西：`bill_types` 管的是
        "同步哪些**单据**类型"，而这里是"同步哪些**基础资料**"（商品/客户/库存/账户…），
        由 `kinds` 参数或 `MASTER_ORDER` 决定。别以为改了 bill_types 就能关掉它。

        ⚠️ **但其中三项受 `phase`（系统切换阶段）控制**：`MASTER_ABSOLUTE_KINDS`
        （partybalance / acctbalance / stock）会拿旧系统的**绝对量**覆盖本系统，阶段二起
        一律跳过 —— 理由见 core/db.py 的 phase_allows_master_absolute_write。

        Returns:
            {"configId":..., "tenantId":..., "success":bool, "results": {kind: 描述}}
        """
        if not _IN_SYNC.get():
            if not await _acquire_sync_lock():
                return {
                    "configId": config_id,
                    "success": False,
                    "message": "引擎正在执行其它同步作业，请稍后再试",
                    "results": {},
                }
            token = _IN_SYNC.set(True)
            try:
                return await self.sync_master(
                    config_id=config_id, kinds=kinds,
                    trigger_type=trigger_type, incremental=incremental)
            finally:
                _IN_SYNC.reset(token)
                _SYNC_LOCK.release()

        # ⚠️ 进程内锁之上**不再**抢 config 级跨副本锁（`sync:config:<id>`）：
        #    · 本方法由 `sync_config` 在**同一任务**里调用（`_IN_SYNC` 已置位），那边
        #      已经持着该配置的跨副本锁；advisory lock 是**按会话**计的，同一连接重复抢
        #      同一 key 也会返回 true 并叠加计数，却让"谁该释放"变得含糊 —— 只在一处持有；
        #    · 另外 `sync_config` 在跑业务单据前会主动忽略本方法的 busy 返回（资料失败
        #      不阻断单据同步），这里返回"另一副本在同步"反而会被误当成资料失败。
        #    直接调用本方法（API `/api/sync/master`）的路径由进程内 `_SYNC_LOCK` 兜底。
        lock = _config_locks.setdefault(config_id, asyncio.Lock())
        if lock.locked():
            return {"configId": config_id, "success": False,
                    "message": "该配置的同步正在进行中，请稍后再试", "results": {}}

        async with lock:
            return await self._sync_master_locked(
                config_id=config_id, kinds=kinds, trigger_type=trigger_type,
                incremental=incremental, schedule_images=schedule_images,
            )

    async def _sync_master_locked(
        self,
        *,
        config_id: int,
        kinds: Optional[List[str]],
        trigger_type: str,
        incremental: bool,
        schedule_images: bool,
    ) -> Dict[str, Any]:
        """`sync_master` 的实体（已持进程内锁）"""
        config = await get_config_by_id(config_id)
        if config is None:
            return {"configId": config_id, "success": False, "message": "同步配置不存在", "results": {}}
        if int(config.get("status") or 0) != 1:
            return {"configId": config_id, "success": False,
                    "message": "该同步已停用", "results": {}}
        # 阶段三拒绝一切同步（与 sync_config 同一口径）
        if not phase_allows_sync(config.get("phase")):
            return {"configId": config_id, "success": False,
                    "message": "当前处于「只用本系统」阶段，同步已停止", "results": {}}

        # 资料同步同样尊重**按配置**的暂停（手动点「同步资料」时不再硬闯暂停）。
        from core.pause import pause_reason

        _reason = pause_reason(config_id)
        if _reason is not None:
            return {"configId": config_id, "success": False, "paused": True,
                    "message": "该同步已暂停：请先点「继续」再同步资料", "results": {}}

        from adapters.sources import create_source
        from config import settings
        from core.master_sync import MASTER_SYNC_TABLES

        tenant_id = int(config["tenant_id"])
        source = create_source(
            config["source_type"],
            username=config["source_username"] or "",
            password=config["source_password"] or "",
            base_url=config["base_url"] or None,
            bill_types=None,
        )
        try:
            await source.authenticate()
            client = getattr(source, "client", None)
            if client is None:
                return {"configId": config_id, "success": False,
                        "message": "该数据源未实现基础资料同步", "results": {}}
            # phase 决定 MASTER_ABSOLUTE_KINDS（库存/资金/往来余额）放不放行 ——
            # 阶段二起它们会被跳过，见 run_master_sync 的说明与 core/db.py 的权威方口径。
            # 台账上下文：基础资料阶段也要能被「同步历史」看见 —— 原先**一条都不记**，
            # 用户点完「立即同步」去翻历史是空的，分不清"没启动"还是"正在跑"（2026-10-16）。
            master_history_ctx = {
                "tenant_id": tenant_id,
                "config_id": config_id,
                "config_name": config.get("display_name") or config.get("source_type"),
                "source_type": config.get("source_type"),
                "trigger_type": trigger_type,
                # 整批同步走增量（跳过最近已成功的资料项）；显式 kinds 仍是整档刷新
                "sync_type": "incremental" if incremental else "full",
                # 资料项也按该配置选的映射方案读已发布映射（default = 平台通用）
                "mapping_profile": config.get("mapping_profile") or "default",
            }
            results = await self._run_master_stage(
                client=client,
                source_type=config["source_type"],
                source_username=config["source_username"] or "",
                source_password=config["source_password"] or "",
                base_url=config["base_url"] or None,
                tenant_id=tenant_id,
                config_id=config_id,
                kinds=kinds,
                phase=config.get("phase"),
                history_ctx=master_history_ctx,
                incremental=incremental,
                db_dsn=settings.db_url_sync,
            )
            # 基础资料也是批量写入（run_master_sync 内部多次 commit），统计会陈旧；
            # 按本次**真的写过**的表刷新一次（跳过"跳过"=被权威方闸门拦下、没写）。
            master_tables: set = set()
            for k, v in results.items():
                if str(v).startswith("跳过"):
                    continue
                master_tables.update(MASTER_SYNC_TABLES.get(k, ()))
            await analyze_tables(master_tables)
            failed = [k for k, v in results.items() if str(v).startswith("失败")]
            logger.info("基础资料同步完成: {} 项，失败 {}", len(results), len(failed))
            # 独立触发的基础资料同步（/api/sync/master）结束时也补图片；
            # 显式点名 image 时已经同步跑过，不再重复调度。
            if schedule_images and (not kinds or "image" not in kinds):
                try:
                    from core.master_sync import _schedule_image_localization
                    _schedule_image_localization(tenant_id, master_history_ctx)
                except Exception as e:                  # noqa: BLE001
                    logger.warning("启动商品图片本地化失败（不影响同步）: {}", str(e)[:160])
            return {
                "configId": config_id, "tenantId": tenant_id,
                "success": not failed, "results": results,
                "failed": failed,
            }
        finally:
            await source.close()

    async def _run_master_stage(
        self,
        *,
        client,
        source_type: str,
        source_username: str,
        source_password: str,
        base_url: Optional[str],
        tenant_id: int,
        config_id: int,
        kinds: Optional[List[str]],
        phase: Optional[str],
        history_ctx: Dict[str, Any],
        incremental: bool,
        db_dsn: str,
    ) -> Dict[str, str]:
        """
        跑一次**资料阶段**（`core.master_sync.run_master_sync` 在工作线程里执行）。

        ⚠️ **为什么不能直接把主循环的 `client` 递进去**（2026-10-29 事故的修法）：

        资料同步的写库是阻塞 psycopg2 —— 直接在事件循环线程上跑，几万条商品/条码会把
        事件循环整段卡死，`/health` 与页面全部请求超时。现在整段搬到工作线程的**私有
        事件循环**里（见 core/master_executor.py），而 psycopg2 连接与 HTTP client
        **都必须在该线程内新建**：

          · psycopg2 连接不能跨线程使用（`run_master_sync` 自己按 db_dsn 建连接，OK）；
          · `QLAPIClient` 的令牌桶 `RateLimiter`、`QLAuthManager._login_lock` 都是
            `asyncio.Lock()`，绑定**创建它时的事件循环** ⇒ 主循环里的 client 拿到工作
            线程的循环里用会抛 "is bound to a different event loop"。

        所以这里只用配置里的**标量参数**在工作线程内重建 source + 登录；
        主循环那份 `source` 保持不动（它的 `finally` 里照常 close），
        两边各自一个会话，**不会**互相踢下线 —— ql361 的「后登录踢前登录」只发生在
        用**同一账号重新登录**时，而这里只是各自持有自己的 tok/sign。

        唯一例外是 `kinds=["image"]`（同步历史里「同步此项 → 商品图片」）：
        它走 SQLAlchemy async 会话、绑定主循环的引擎，**不能进线程**，
        直接在主循环里用主循环的 client 跑。
        """
        from core.master_sync import run_master_sync

        only_image = bool(kinds) and [str(k) for k in kinds] == ["image"]
        if only_image:
            return await run_master_sync(client, db_dsn, tenant_id, kinds,
                                         phase=phase, history_ctx=history_ctx,
                                         incremental=incremental)

        from adapters.sources import create_source
        from core.master_executor import run_in_worker

        async def _in_thread() -> Dict[str, str]:
            """工作线程内：新建 source（含自己的 client）→ 登录 → 跑资料同步。"""
            worker_source = create_source(
                source_type,
                username=source_username,
                password=source_password,
                base_url=base_url,
                bill_types=None,
            )
            try:
                await worker_source.authenticate()
                worker_client = getattr(worker_source, "client", None)
                if worker_client is None:
                    raise RuntimeError("该数据源未实现基础资料同步")
                return await run_master_sync(worker_client, db_dsn, tenant_id, kinds,
                                             phase=phase, history_ctx=history_ctx,
                                             incremental=incremental)
            finally:
                # 工作线程内的 HTTP 会话必须在**它自己的循环**里关，不能丢给主循环
                try:
                    await worker_source.close()
                except Exception as e:                  # noqa: BLE001
                    logger.warning("关闭资料同步工作线程的数据源失败: {}", str(e)[:160])

        return await run_in_worker(_in_thread, label=f"tenant={tenant_id} config={config_id}")

    # ==================== 内部实现 ====================

    async def _run_sync(
        self,
        incremental: bool,
        tenant_ids: Optional[List[int]],
        trigger_type: str = "cron",
    ) -> Dict[str, Any]:
        """通用同步逻辑"""
        sync_type = "incremental" if incremental else "full"
        logger.info("多租户{}同步开始", sync_type)

        configs = await get_tenant_configs()
        if not configs:
            logger.warning("没有启用的租户同步配置")
            return {}

        if tenant_ids:
            wanted = {int(t) for t in tenant_ids}
            configs = [c for c in configs if int(c["tenant_id"]) in wanted]

        if not configs:
            logger.warning("没有匹配的租户配置")
            return {}

        all_results: Dict[str, Any] = {}
        # 本轮所有租户实际写过的目标表（去重、跨租户合并），收尾 ANALYZE 用
        sync_tables: set = set()

        for config in configs:
            tenant_id = config["tenant_id"]
            source_type = config["source_type"]

            # 定时轮次也要尊重**按配置**的暂停（见 core/pause.py）：
            # 被暂停的配置整轮跳过，只跳过它自己 —— 其余配置照常。断点不动。
            from core.pause import pause_reason

            _reason = pause_reason(int(config["id"]))
            if _reason is not None:
                logger.info(
                    "配置 {} 已暂停（{}），本轮定时同步跳过（其余配置不受影响）",
                    config["id"], _reason,
                )
                all_results[f"tenant_{tenant_id}_{source_type}"] = {
                    "paused": True, "message": "该配置已暂停，本轮跳过",
                }
                continue

            logger.info(
                "开始同步 租户={}, 来源={}, 账号={}",
                tenant_id, source_type, config["source_username"],
            )

            try:
                # 定时任务也必须过全局单飞：否则会和手动触发的作业并发写库（见 _SYNC_LOCK）。
                # 拿不到就**跳过本轮**，不排队 —— 排队可能一等就是几小时，下一轮又到了。
                if not await _acquire_sync_lock():
                    logger.warning("引擎正在执行其它同步作业，本轮定时同步跳过租户={}", tenant_id)
                    all_results[f"tenant_{tenant_id}_{source_type}"] = {"error": "引擎忙，本轮跳过"}
                    continue
                try:
                    results = await self._sync_tenant(config, incremental, trigger_type)
                finally:
                    _SYNC_LOCK.release()
                all_results[f"tenant_{tenant_id}_{source_type}"] = {
                    bt: r.to_dict() for bt, r in results.items()
                }
                # 本次真正同步过的单据类型 → 主表 + 明细表（BILL_TYPE_TABLE_MAPPING[bill_type]）
                for bt in results:
                    sync_tables.update(BILL_TYPE_TABLE_MAPPING.get(bt) or ())
            except Exception as e:
                logger.error("租户 {} 同步失败: {}", tenant_id, e)
                all_results[f"tenant_{tenant_id}_{source_type}"] = {"error": str(e)}

        # 单据是批量大写入，autovacuum 的统计刷新会滞后 ⇒ 收尾时按本次写过的表主动 ANALYZE 一次，
        # 否则规划器拿陈旧统计选错计划（实测同一 SQL 420ms vs 302ms）。
        await analyze_tables(sync_tables)

        logger.info("多租户{}同步完成: {} 个配置", sync_type, len(configs))
        return all_results

    async def _sync_tenant(
        self,
        config: dict,
        incremental: bool,
        trigger_type: str = "cron",
        bill_types: Optional[List[str]] = None,
        force: bool = False,
    ) -> Dict[str, SyncResult]:
        """执行单条配置的同步（数据源由注册表按 source_type 创建）"""
        from adapters.sources import create_source
        from adapters.targets.ai_ready import AiReadyTargetAdapter
        from config import settings

        source_type = config["source_type"]
        tenant_id = int(config["tenant_id"])
        config_id = int(config["id"])

        if tenant_id <= 0:
            logger.error("配置 {} 的 tenant_id 非法（{}），跳过同步", config_id, tenant_id)
            return {}

        source = create_source(
            source_type,
            username=config["source_username"] or "",
            password=config["source_password"] or "",
            base_url=config["base_url"] or None,
            bill_types=config.get("bill_types") or None,
        )

        target = AiReadyTargetAdapter(db_url=settings.db_url)

        pipeline = SyncPipeline(
            source=source,
            target=target,
            tenant_id=tenant_id,
            config_id=config_id,
            config_name=config.get("display_name") or source_type,
            # 该配置选的映射方案（`sync_data_source.mapping_profile`，缺省 default = 平台通用）
            mapping_profile=config.get("mapping_profile") or "default",
            trigger_type=trigger_type,
            page_size=self.page_size,
            page_delay=self.page_delay,
            max_retries=self.max_retries,
            retry_delay=self.retry_delay,
            # 验证模式：配置里填了 >0 时，每类单据最多同步这么多条（见 SyncPipeline.verify_limit）
            verify_limit=config.get("verify_limit") or 0,
            # 强制重拉（见 SyncPipeline.force）：只有"重跑这条"才为 True，
            # 其余一律 False ⇒ 已完整同步过的类型不再重复拉。
            force=force,
        )

        try:
            await source.authenticate()

            # 本次要跑的类型：**入参优先**（"只重跑这一类"），否则按配置里的 bill_types
            effective_bill_types = bill_types or config.get("bill_types") or None
            if incremental:
                results = await pipeline.run_incremental_sync(effective_bill_types)
            else:
                results = await pipeline.run_full_sync(effective_bill_types)

            await touch_last_sync_time(config_id)
            return results

        finally:
            await source.close()
            await target.close()
