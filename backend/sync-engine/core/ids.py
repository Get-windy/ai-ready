"""
主键生成器（雪花 ID）

**为什么需要它**：本系统绝大多数表的主键由应用层生成
（MyBatis-Plus 的 `IdType.ASSIGN_ID` = 雪花），DB 里**没有** nextval 默认值。
实测 `erp_sale_order` / `erp_purchase_order` / `erp_supplier` 的 id 列
`column_default = null` —— 同步引擎不给 id 就直接 `null value in column "id"
violates not-null constraint`。

算法与 Java 侧同构（MyBatis-Plus 默认 Sequence：41 位毫秒时间戳 + 5 位数据中心
+ 5 位机器 + 12 位序列，起始纪元 1288834974657），保证 id 落在同一量级且不互撞。
同步引擎占用数据中心 31 / 机器 31 这一组槽位，与 Java 实例（默认取本机标识）错开。
"""
from __future__ import annotations

import threading
import time

_EPOCH = 1288834974657  # MyBatis-Plus Sequence 默认 twepoch

_DATACENTER_ID = 31
_WORKER_ID = 31


class SnowflakeGenerator:
    """线程安全的雪花 ID 生成器"""

    def __init__(self, datacenter_id: int = _DATACENTER_ID, worker_id: int = _WORKER_ID):
        self._datacenter_id = datacenter_id & 0x1F
        self._worker_id = worker_id & 0x1F
        self._sequence = 0
        self._last_timestamp = -1
        self._lock = threading.Lock()

    def next_id(self) -> int:
        with self._lock:
            timestamp = int(time.time() * 1000)
            if timestamp == self._last_timestamp:
                self._sequence = (self._sequence + 1) & 0xFFF
                if self._sequence == 0:
                    # 当前毫秒序列用尽，自旋到下一毫秒
                    while timestamp <= self._last_timestamp:
                        timestamp = int(time.time() * 1000)
            else:
                self._sequence = 0
            self._last_timestamp = timestamp

            return (
                ((timestamp - _EPOCH) << 22)
                | (self._datacenter_id << 17)
                | (self._worker_id << 12)
                | self._sequence
            )


_generator = SnowflakeGenerator()


def next_id() -> int:
    """生成一个雪花 ID"""
    return _generator.next_id()
