"""
AiReady 目标数据库模型

定义同步引擎自有的 sync_ 前缀表，与现有系统表隔离。
所有表使用 SQLAlchemy 2.0 声明式映射。

**租户隔离是本模块的第一原则**：同步过来的每一条数据都属于
「配置了这条数据源的那个租户」（见 `sync_data_source.tenant_id`）。
任何写入都必须携带 tenant_id，禁止硬编码。

表结构说明:
- `sync_history`: 同步执行日志（**与 Java 端 SyncHistory 实体共用同一张表**，
  由 Flyway 迁移 V9.26.0 建表；Python 引擎直接写它，Java 的「同步历史」页即可看到）
- `sync_records`: 通用原始数据表（JSONB 存 ql361 原始行，按租户隔离，可追溯/重放）

设计原则:
- 所有表名以 sync_ 开头，避免与现有系统表冲突
- 使用 JSONB 存储灵活的数据结构，兼容不同数据源
- 每条记录记录来源（tenant_id, source_name, source_id），支持 upsert 幂等
- 关联 sync_id 追踪数据来源批次
"""
from __future__ import annotations

from datetime import datetime
from typing import Any, Dict, Optional

from sqlalchemy import (
    BigInteger,
    Column,
    DateTime,
    Index,
    Integer,
    String,
    Text,
    func,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class SyncBase(DeclarativeBase):
    """声明式基类"""


class SyncHistory(SyncBase):
    """
    同步执行日志（映射到 Java 端已建的 sync_history 表）

    ⚠️ 本表由 Java 侧 Flyway 迁移建表并拥有；Python 只负责 INSERT / UPDATE 自己创建的行。
    两端共用一张表，避免出现「Python 写 sync_journal、Java 读 sync_history」的日志黑洞。
    """

    __tablename__ = "sync_history"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    tenant_id: Mapped[int] = mapped_column(BigInteger, nullable=False, comment="所属租户（同步数据归属）")
    config_id: Mapped[int] = mapped_column(BigInteger, nullable=False, comment="sync_data_source.id")
    config_name: Mapped[Optional[str]] = mapped_column(String(200), nullable=True)
    source_type: Mapped[Optional[str]] = mapped_column(String(50), nullable=True, comment="外部系统类型")
    sync_direction: Mapped[Optional[str]] = mapped_column(String(20), nullable=True, comment="固定 inbound")
    sync_type: Mapped[str] = mapped_column(String(20), nullable=False, comment="full/incremental")
    bill_type: Mapped[Optional[str]] = mapped_column(String(50), nullable=True)
    status: Mapped[str] = mapped_column(String(20), nullable=False, default="running")
    start_time: Mapped[datetime] = mapped_column(DateTime, nullable=False, server_default=func.now())
    end_time: Mapped[Optional[datetime]] = mapped_column(DateTime, nullable=True)
    duration_ms: Mapped[Optional[int]] = mapped_column(BigInteger, nullable=True)
    records_total: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    records_synced: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    records_created: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    records_updated: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    records_skipped: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    records_failed: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    error_message: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    error_detail: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    trigger_type: Mapped[Optional[str]] = mapped_column(String(20), nullable=True, comment="manual/cron")
    create_by: Mapped[Optional[int]] = mapped_column(BigInteger, nullable=True)
    create_time: Mapped[Optional[datetime]] = mapped_column(DateTime, nullable=True, server_default=func.now())


class SyncRecord(SyncBase):
    """
    通用原始数据表

    每个 (tenant_id, source_name, source_id) 唯一 —— 重跑同一批数据是幂等的 UPSERT。
    """

    __tablename__ = "sync_records"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    tenant_id: Mapped[int] = mapped_column(BigInteger, nullable=False, comment="所属租户")
    config_id: Mapped[int] = mapped_column(BigInteger, nullable=False, default=0, comment="配置ID")
    source_name: Mapped[str] = mapped_column(String(50), nullable=False, comment="数据源类型: ql361/yonyou/...")
    source_id: Mapped[str] = mapped_column(String(200), nullable=False, comment="源系统记录 ID")
    bill_type: Mapped[str] = mapped_column(String(50), nullable=False, comment="单据类型代码")
    sync_id: Mapped[int] = mapped_column(BigInteger, nullable=False, comment="同步日志 ID")
    data: Mapped[Dict[str, Any]] = mapped_column(JSONB, nullable=False, comment="原始数据（JSON）")
    # 最近一次同步按映射写入业务表的 status。
    # repair 的安全基线：只有业务表当前 status 仍等于它（同步后没人改过），才允许回写；
    # 本地审核/审批改过 status 后，两者不再相等，repair 会跳过而不是覆盖。
    mapped_status: Mapped[Optional[int]] = mapped_column(
        Integer, nullable=True, comment="同步时按映射写入业务表的 status（repair 安全基线）"
    )
    created_at: Mapped[datetime] = mapped_column(
        DateTime, server_default=func.now(), comment="创建时间"
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime, server_default=func.now(), onupdate=func.now(), comment="更新时间"
    )

    __table_args__ = (
        # 幂等键必须带 tenant_id：不同租户可能同步同一个源系统的同一条记录
        Index("idx_record_tenant_uid", "tenant_id", "source_name", "source_id", unique=True),
        Index("idx_record_bill_type", "bill_type"),
        Index("idx_record_sync_id", "sync_id"),
    )
