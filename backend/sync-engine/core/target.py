"""
目标适配器 - 抽象基类

负责把源系统的数据写入本系统。

⚠️ **租户隔离是硬约束**：所有写入方法都必须显式接收 `tenant_id`，
目标适配器不得自行猜测或回退到默认租户。同步过来的数据只属于
「配置了这条数据源的那个租户」（`sync_data_source.tenant_id`）。

⚠️ **单向只读是硬约束**：目标适配器只向本系统写入，绝不回调源系统
（见 `SourceAdapter` 的类注释与 `core/readonly.py`）。
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from typing import Any, Dict, List, Optional, Tuple


class TargetAdapter(ABC):
    """目标适配器抽象基类"""

    @property
    @abstractmethod
    def name(self) -> str:
        """目标系统名称"""
        ...

    @abstractmethod
    async def init_storage(self) -> None:
        """初始化存储（建表等）"""
        ...

    @abstractmethod
    async def upsert_records(
        self,
        *,
        tenant_id: int,
        config_id: int,
        bill_type: str,
        records: List[Dict[str, Any]],
        source_name: str,
        sync_id: int,
    ) -> Tuple[int, int, List[str]]:
        """
        批量写入/更新原始数据（幂等）

        Returns:
            (成功数, 失败数, 错误消息列表)
        """
        ...

    @abstractmethod
    async def get_last_sync_time(
        self,
        *,
        tenant_id: int,
        config_id: int,
        source_name: str,
        bill_type: str,
    ) -> Optional[str]:
        """
        获取指定租户/配置/单据类型的最后成功同步时间

        必须按 tenant_id + config_id 限定，否则会拿到别的租户的进度，
        导致本租户增量同步「跳过头一段数据」。

        Returns:
            ISO 格式时间字符串，或 None
        """
        ...

    @abstractmethod
    async def create_sync_log(
        self,
        *,
        tenant_id: int,
        config_id: int,
        config_name: Optional[str],
        source_type: str,
        sync_direction: str,
        sync_type: str,
        bill_type: str,
        bill_type_name: str,
        trigger_type: str,
    ) -> int:
        """创建同步日志，返回日志 ID"""
        ...

    @abstractmethod
    async def complete_sync_log(
        self,
        *,
        log_id: int,
        status: str,
        total: int = 0,
        success: int = 0,
        created: int = 0,
        updated: int = 0,
        skipped: int = 0,
        failed: int = 0,
        error: str = "",
        error_detail: str = "",
    ) -> None:
        """完成同步日志"""
        ...

    @abstractmethod
    async def import_to_business_tables(
        self,
        *,
        tenant_id: int,
        bill_type: str,
        records: List[Dict[str, Any]],
        source_name: str,
    ) -> Tuple[int, int, List[str]]:
        """
        把源系统数据写入本系统的业务表（erp_* 等）

        所有写入的 tenant_id 必须是传入的租户，禁止硬编码。

        Returns:
            (成功数, 失败数, 错误消息列表)
        """
        ...

    async def close(self) -> None:
        """关闭连接"""
        pass
