"""
数据库工具

共享的数据库引擎和会话管理。
用于读取租户同步配置和管理同步记录。
"""
from __future__ import annotations

from typing import AsyncGenerator

from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from config import settings

_engine = None
_session_factory = None


def get_engine():
    """获取或创建异步数据库引擎"""
    global _engine
    if _engine is None:
        _engine = create_async_engine(
            settings.db_url,
            echo=False,
            pool_size=5,
            max_overflow=10,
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
    heartbeat_interval, bill_types, sync_direction, status, verify_limit
"""


def _row_to_config(row) -> dict:
    import json

    bill_types = []
    if row.bill_types:
        try:
            bill_types = json.loads(row.bill_types)
        except (json.JSONDecodeError, TypeError):
            bill_types = []

    return {
        "id": row.id,
        "tenant_id": row.tenant_id,
        "source_type": row.source_type,
        "display_name": row.display_name,
        "source_username": row.source_username,
        "source_password": row.source_password,
        "base_url": row.base_url or "",
        # 同步方向固定为 inbound（用户裁定：外部平台只读，绝不回写）
        "sync_direction": "inbound",
        # 0=停用 1=启用（迁移完成后由租户自行停用，见 orchestrator.sync_config 的校验）
        "status": row.status,
        "sync_mode": row.sync_mode or "incremental",
        "sync_cron": row.sync_cron or "",
        "heartbeat_interval": row.heartbeat_interval or 300,
        "bill_types": bill_types,
        # 验证同步：每类单据最多同步的条数（0=不限）。见 pipeline.SyncPipeline.verify_limit
        "verify_limit": int(row.verify_limit or 0),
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
                ORDER BY tenant_id
            """)
        )
        rows = result.fetchall()

    return [_row_to_config(row) for row in rows]


async def get_config_by_id(config_id: int) -> dict | None:
    """按 id 读取单条同步配置（忽略启用状态，供手动触发使用）"""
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
