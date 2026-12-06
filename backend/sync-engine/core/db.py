"""
数据库工具

共享的数据库引擎和会话管理。
用于读取租户同步配置和管理同步记录。
"""
from __future__ import annotations

import os
import re
from typing import AsyncGenerator, Iterable

from loguru import logger
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from config import settings
from core.crypto import decrypt

_engine = None
_session_factory = None


def get_engine():
    """获取或创建异步数据库引擎"""
    global _engine
    if _engine is None:
        _engine = create_async_engine(
            settings.db_url,
            echo=False,
            # 连接池是**全进程共享**的：所有租户共用这一个池。
            # 原来是 5+10=15 —— 多租户并发同步时会互相排队（不是写错数据，是变慢）。
            # 用户口径（2026-10-15）：同意按此调整。可用环境变量覆盖，便于按租户规模调。
            pool_size=int(os.environ.get("SYNC_DB_POOL_SIZE", "10")),
            max_overflow=int(os.environ.get("SYNC_DB_MAX_OVERFLOW", "20")),
        )
    return _engine


def get_session_factory():
    """获取或创建会话工厂"""
    global _session_factory
    if _session_factory is None:
        _session_factory = async_sessionmaker(
            get_engine(), class_=AsyncSession, expire_on_commit=False,
        )
    return _session_factory


async def get_session() -> AsyncGenerator[AsyncSession, None]:
    """获取数据库会话（上下文管理器用法）"""
    factory = get_session_factory()
    async with factory() as session:
        yield session


_CONFIG_COLUMNS = """
    id, tenant_id, source_type, display_name,
    source_username, source_password,
    base_url, sync_mode, sync_cron,
    sync_windows, heartbeat_interval, bill_types, sync_direction, status, verify_limit, phase,
    auto_sync_enabled
"""

# 「系统切换阶段」取值域 —— 与迁移 V11.631.0 的 CHECK 约束、Java 侧 SyncConfigServiceImpl
# 的校验是**同一份口径**，改一处必须改三处。
#   external_primary 阶段一：外链为准（旧系统还在用，单据与基础资料都按源覆盖）
#   dual             阶段二：双系统并行（单据继续同步；库存/资金/往来余额**以本系统为准**，
#                              禁止被源的绝对量覆盖 —— 见 master_sync 的权威方闸门）
#   internal_only    阶段三：只用本系统（停止一切同步）
PHASE_EXTERNAL_PRIMARY = "external_primary"
PHASE_DUAL = "dual"
PHASE_INTERNAL_ONLY = "internal_only"

PHASES = (PHASE_EXTERNAL_PRIMARY, PHASE_DUAL, PHASE_INTERNAL_ONLY)

# 基础资料（库存/资金/往来余额）是否允许以**源系统**为准写入。
# 这是阶段二的硬约束：并行期两边都在动库存资金，旧系统的这些绝对量已经不准，
# 用它去覆盖本系统等于把并行期发生过的出入库/收付款抹掉。
# 阶段一允许（旧系统是唯一事实源）；阶段三同步整体停止，这一项已无意义。
PHASES_ALLOWING_MASTER_ABSOLUTE_WRITE = (PHASE_EXTERNAL_PRIMARY,)


def _row_to_config(row) -> dict:
    import json

    bill_types = []
    if row.bill_types:
        try:
            bill_types = json.loads(row.bill_types)
        except (json.JSONDecodeError, TypeError):
            bill_types = []

    # 取值域兜底：CHECK 约束已经挡住非法值，这里防的是「列里被手工塞了怪值」。
    # NULL 也回落 external_primary —— 与迁移默认值一致，即行为与改造前相同。
    # 注：如果 V11.631.0 还没跑，是上面的 SELECT 先报「列不存在」，不靠这里兜。
    phase = row.phase or PHASE_EXTERNAL_PRIMARY
    if phase not in PHASES:
        phase = PHASE_EXTERNAL_PRIMARY

    return {
        "id": row.id,
        "tenant_id": row.tenant_id,
        "source_type": row.source_type,
        "display_name": row.display_name,
        "source_username": row.source_username,
        # 库里可能存的是密文（Java 写侧加密，见 core/crypto.py）—— 引擎拿这个口令去登录源系统，
        # 所以在这里解密成明文；无 enc:v1: 前缀的存量明文原样通过。
        "source_password": decrypt(row.source_password),
        "base_url": row.base_url or "",
        # 同步方向固定为 inbound（用户裁定：外部平台只读，绝不回写）
        "sync_direction": "inbound",
        # 0=停用 1=启用（迁移完成后由租户自行停用，见 orchestrator.sync_config 的校验）
        "status": row.status,
        # 是否允许**后台定时自动同步**：0 否（默认）/ 1 是。与 status 是两件事（见 V11.634.0）。
        # 只有它为 1，调度器才会为该配置注册 cron 作业 —— 这是"不能跑租户不知情的同步"的落点。
        "auto_sync_enabled": int(row.auto_sync_enabled or 0),
        "sync_mode": row.sync_mode or "incremental",
        "sync_cron": row.sync_cron or "",
        "sync_windows": row.sync_windows or "",
        "heartbeat_interval": row.heartbeat_interval or 300,
        "bill_types": bill_types,
        # 验证同步：每类单据最多同步的条数（0=不限）。见 pipeline.SyncPipeline.verify_limit
        "verify_limit": int(row.verify_limit or 0),
        # 系统切换阶段（见上方 PHASES 注释）
        "phase": phase,
        # 阶段派生的行为开关，供 master_sync 的权威方闸门直接消费，
        # 免得下游各自再判一次 phase（判两遍就会有不一致的可能）
        "master_absolute_write_allowed": phase in PHASES_ALLOWING_MASTER_ABSOLUTE_WRITE,
    }


async def get_tenant_configs() -> list[dict]:
    """
    从数据库读取所有启用的租户同步配置

    Returns:
        [{
            "id": 1,
            "tenant_id": 2,
            "source_type": "ql361",
            "source_username": "xxx",
            "source_password": "xxx",
            "base_url": "https://www.ql361.com",
            "sync_mode": "incremental",
            "sync_cron": "*/30 * * * *",
            "sync_windows": "",
            "bill_types": ["601", "604", "504", "801"],
            "heartbeat_interval": 300,
        }, ...]
    """
    async with get_session_factory()() as session:
        result = await session.execute(
            text(f"""
                SELECT {_CONFIG_COLUMNS}
                FROM sync_data_source
                WHERE status = 1 AND deleted = 0
                  -- 阶段三（internal_only）= 停止一切同步。在 SQL 层就排掉，
                  -- 免得定时调度还去为它跑一轮空转 / 误同步
                  AND COALESCE(phase, '{PHASE_EXTERNAL_PRIMARY}') <> '{PHASE_INTERNAL_ONLY}'
                ORDER BY tenant_id
            """)
        )
        rows = result.fetchall()

    return [_row_to_config(row) for row in rows]


async def get_auto_sync_configs() -> list[dict]:
    """
    **定时调度器专用**：只返回「租户已显式开启自动同步」的配置。

    与 `get_tenant_configs()` 的唯一差别是多一个 `AND auto_sync_enabled = 1`。

    为什么要拆成两个函数（而不是给原函数加个参数）：
      · **手动触发**（前端「立即同步」、死信重投的显式重跑）要用**全部启用**的配置 ——
        租户点一次就该跑一次，不该被"自动同步关着"挡住；
      · **定时调度**只能用**显式开启自动同步**的配置 —— 这是 2026-10-15 的用户口径：
        「外链同步必须由租户从自己的管理前端启动，不能自动运行租户不知情的同步」。
      两个用途的过滤条件不同，混在一处必然有一边出错。

    默认返回空列表：升级到 V11.634.0 后没有任何配置开启自动同步
    ⇒ 引擎常驻但**不自动做任何事**，直到租户在前端显式打开开关。
    """
    async with get_session_factory()() as session:
        result = await session.execute(
            text(f"""
                SELECT {_CONFIG_COLUMNS}
                FROM sync_data_source
                WHERE status = 1 AND deleted = 0
                  AND auto_sync_enabled = 1
                  -- 阶段三（internal_only）= 停止一切同步，定时调度同样要排除
                  AND COALESCE(phase, '{PHASE_EXTERNAL_PRIMARY}') <> '{PHASE_INTERNAL_ONLY}'
                ORDER BY tenant_id
            """)
        )
        rows = result.fetchall()

    return [_row_to_config(row) for row in rows]


def phase_allows_sync(phase: str | None) -> bool:
    """
    该阶段是否还允许从外链同步。

    阶段三 internal_only 的语义就是「停止一切同步」（旧系统已弃用，本系统是唯一事实源），
    所以定时调度与手动触发都必须拒绝 —— 否则租户以为切完了，旧系统的数据还在往里灌。
    """
    return (phase or PHASE_EXTERNAL_PRIMARY) != PHASE_INTERNAL_ONLY


def phase_allows_master_absolute_write(phase: str | None) -> bool:
    """
    该阶段是否允许基础资料（库存/资金/往来余额）以**源系统**为准做绝对量写入。

    只有阶段一允许。阶段二的理由是硬事实：并行期两边都在动库存资金，
    旧系统的绝对量已经不准，拿它覆盖本系统等于把并行期发生过的出入库/收付款抹掉
    （库存这条尤其快 —— Java 侧 30 秒就会把镜像草稿过账，见 StockAdjustmentServiceImpl）。
    """
    return (phase or PHASE_EXTERNAL_PRIMARY) in PHASES_ALLOWING_MASTER_ABSOLUTE_WRITE


async def get_config_by_id(config_id: int) -> dict | None:
    """按 id 读取单条同步配置（忽略启用状态，供手动触发使用；阶段守卫由调用方做）"""
    async with get_session_factory()() as session:
        result = await session.execute(
            text(f"""
                SELECT {_CONFIG_COLUMNS}
                FROM sync_data_source
                WHERE id = :cid AND deleted = 0
            """),
            {"cid": config_id},
        )
        row = result.fetchone()

    return _row_to_config(row) if row else None


async def touch_last_sync_time(config_id: int) -> None:
    """更新配置的最后同步时间（Java 端「外链同步」列表要展示）"""
    async with get_session_factory()() as session:
        await session.execute(
            text("UPDATE sync_data_source SET last_sync_time = NOW() WHERE id = :cid"),
            {"cid": config_id},
        )
        await session.commit()


async def close_engine() -> None:
    """关闭数据库引擎"""
    global _engine
    if _engine:
        await _engine.dispose()
        _engine = None


# 表名白名单：ANALYZE 后面是直接拼表名的（PG 不接受把表名当参数占位符），
# 所以必须自己挡注入。表名本来都来自代码里的映射常量，这里再兜一道，
# 不合规就跳过并告警。
_ANALYZE_TABLE_RE = re.compile(r"^[a-z_][a-z0-9_]*$")


async def analyze_tables(tables: Iterable[str]) -> int:
    """
    对给定的表各执行一次 ANALYZE，刷新 PostgreSQL 统计信息。

    为什么需要它：同步是**批量大写入**（实测出库明细 34.6 万行 / 会计凭证 20.8 万行），
    而 autovacuum 的 analyze 会滞后好几轮；统计陈旧时规划器会选错计划
    （实测同一条排行 SQL：陈旧 420ms 走 Parallel Seq Scan，ANALYZE 后 302ms 走索引）。
    同步收尾时主动刷一次，让计划不再靠"赌 autovacuum 及时"。

    - 去重，每张表只 ANALYZE 一次（绝不按行/按页）；
    - 表名做白名单校验，非法则跳过并告警（`logger.warning`）；
    - **任何异常都被吞掉**：ANALYZE 只是优化，失败绝不能让同步结果变失败。

    Returns:
        实际成功 ANALYZE 的表数量。
    """
    names: list[str] = []
    for t in tables:
        if not t or not isinstance(t, str):
            continue
        if not _ANALYZE_TABLE_RE.match(t):
            logger.warning("跳过 ANALYZE：表名不合法 {}", t)
            continue
        if t not in names:                     # 去重：同一表只刷一次
            names.append(t)
    if not names:
        return 0

    names.sort()
    done = 0
    try:
        engine = get_engine()
        for name in names:
            try:
                # 每张表单独一个事务（ANALYZE 允许在事务内执行）：
                # 某张表失败不会连累其余表，也不会污染同一个事务。
                async with engine.begin() as conn:
                    await conn.execute(text(f"ANALYZE {name}"))
                done += 1
            except Exception as e:             # noqa: BLE001
                logger.warning("ANALYZE {} 失败（不影响同步）: {}", name, e)
    except Exception as e:                     # noqa: BLE001
        logger.warning("刷新统计信息失败（不影响同步）: {}", e)
        return done

    if done:
        logger.info("统计信息已刷新：{} 张表", done)
    return done
