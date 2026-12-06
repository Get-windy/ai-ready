"""
跨副本互斥锁（PostgreSQL advisory lock）

为什么要这个东西
----------------
引擎的互斥此前只有**进程内**那一套（`core/orchestrator.py` 的 `_SYNC_LOCK` 与
`_config_locks`）。单进程部署时够用，但引擎一旦跑成**多副本**（k8s 多 pod、容器重启时
新旧两个进程短暂并存、后端重复拉起……），两个进程各自的 `asyncio.Lock` 互不相识：

    · 两个副本各自注册 cron ⇒ 同一配置在同一分钟被跑两遍（重复拉取、进度互相覆盖）；
    · 一个副本手动点同步、另一个副本的定时任务同时打同一条配置 ⇒ 同上。

PostgreSQL 的 **会话级 advisory lock** 正好覆盖这个面：锁挂在**数据库会话**上，
所有副本连的是同一个库，谁先 `pg_try_advisory_lock` 抢到谁干活；进程被 kill 时
PG 会话断开，锁自动释放 —— 不需要任何额外的租约/心跳机制。

⚠️ 为什么是**专用连接**
----------------------
会话级 advisory lock 的持有者是"那条连接"：

    · 如果用连接池（SQLAlchemy / asyncpg pool），锁可能被还回池里、或被另一个线程复用，
      语义立刻错乱（甚至把锁带到别的逻辑里）；
    · 所以 `AdvisoryLock` 自己 `psycopg2.connect()` 一条**专用连接**，只用来持锁，
      **绝不**在这条连接上跑别的查询，也**不**进任何连接池。

锁 key
------
两侧算法必须一致：

    · 调度器全局锁：`sync:scheduler`
    · 配置级锁：    `sync:config:<config_id>`

统一用 SQL 侧的 `hashtext(%s)` 把字符串转成 32 位整数，再走
`pg_try_advisory_lock(int)` 的单参数重载（单参数重载 = 两参数带 0，语义都一样，
选单参数是为了不引入"命名空间"这个额外约定）。**全是 SQL 侧计算**，
Python 这边不做哈希，不存在"两边哈希算法不一致"的可能。

明确不做的事（本次范围）
------------------------
· **跨副本的 pause / cancel 不共享**：暂停、取消仍是各副本进程内的状态
  （见 `core/pause.py`；本模块**不**改 pause，也不把暂停落库）。
· **不排队**：抢不到就立刻返回失败/跳过，绝不阻塞等待 —— 同步作业可能跑几小时，
  排队等于把请求挂死。
· 本次只解决"**同一配置被重复同步**"，不做跨副本的公平调度、优先级、配额。
· 锁是"**尽力而为**"的互斥：锁服务（DB）连不上时，调用方退回进程内锁语义
  （见 `core/orchestrator.py` 的 `_acquire_config_lock`），宁可退化成单副本语义，
  也不能因为锁服务抖动把同步全停。
"""
from __future__ import annotations

import asyncio
from typing import Any, Optional

from loguru import logger

from config import settings

# 调度器全局锁的 key：只有一个副本能持有它，其余副本只提供 API（见 main.py）
SCHEDULER_LOCK_KEY = "sync:scheduler"


def config_lock_key(config_id: Any) -> str:
    """配置级锁 key：`sync:config:<config_id>`（同一配置在所有副本上算出同一个 key）"""
    return f"sync:config:{int(config_id)}"


def _require_psycopg2():
    """延迟导入 psycopg2（依赖里已有 psycopg2-binary；缺它属于部署错误，报清楚点）"""
    try:
        import psycopg2  # noqa: F401
    except ImportError as e:  # pragma: no cover - 部署环境问题
        raise RuntimeError(
            "缺少 psycopg2：跨副本锁依赖它（requirements.txt 里的 psycopg2-binary）"
        ) from e
    return psycopg2


class AdvisoryLock:
    """
    一条**专用** PostgreSQL 连接上的会话级 advisory lock。

    用法：

        lock = AdvisoryLock("sync:config:7")
        if not lock.acquire():
            ...          # 另一副本持有
        try:
            ...          # 干活
        finally:
            lock.release()

    或者：

        with AdvisoryLock("sync:scheduler") as lock:
            if lock.acquired:
                ...

    ⚠️ 持有期间这条连接必须一直开着（会话级锁：连接断 = 锁没了）；
       所以 `acquire()` 之后**不要**在别处复用这条连接，也不要把锁对象放进连接池。
    """

    def __init__(self, key: str, *, application_name: str = "sync-engine-lock"):
        self.key = str(key)
        self.acquired = False
        self._conn: Optional[Any] = None
        self._application_name = application_name

    # ── 内部：建连接 ──

    def _open_connection(self):
        """
        新建一条专用连接（**不复用**任何池）。

        连接失败直接抛异常，由 `acquire()` 转成 False + warning —— 调用方据此
        退回进程内锁语义，不把整个同步链路停掉。
        """
        psycopg2 = _require_psycopg2()
        return psycopg2.connect(
            host=settings.DB_HOST,
            port=int(settings.DB_PORT),
            user=settings.DB_USER,
            password=settings.DB_PASSWORD,
            dbname=settings.DB_NAME,
            # 便于 DBA 在 pg_locks / pg_stat_activity 里认出这条持锁连接
            application_name=self._application_name,
            # 连接阶段别无限等：抢锁是**尽力而为**，等太久会把"抢不到"变成"卡住"
            connect_timeout=10,
        )

    # ── 抢锁 / 放锁 ──

    def acquire(self, key: Optional[str] = None, blocking: bool = False) -> bool:
        """
        抢锁。

        Args:
            key: 覆盖构造时的 key（一般不用传）。
            blocking: True 时用 `pg_advisory_lock`（**会阻塞**，慎用）；
                默认 False 用 `pg_try_advisory_lock`，立刻返回结果。

        Returns:
            True = 本连接已持有该锁；False = 已被其它会话/副本持有，或连接失败
            （连接失败的细节写 warning 日志；语义上都是"没抢到"）。
        """
        if self.acquired:
            return True

        lock_key = str(key if key is not None else self.key)
        try:
            conn = self._open_connection()
        except Exception as e:  # noqa: BLE001 - 连不上锁服务：返回 False，调用方降级
            logger.warning("跨副本锁：连接数据库失败（key={}），本次按进程内锁语义处理: {}",
                           lock_key, e)
            return False

        self._conn = conn
        try:
            # autocommit：advisory lock 与会话绑定，不需要事务；开着显式事务会让
            # 这条持锁连接一直挂着一个 idle in transaction，既占资源又容易被误杀。
            conn.autocommit = True
            with conn.cursor() as cur:
                if blocking:
                    cur.execute("SELECT pg_advisory_lock(hashtext(%s))", (lock_key,))
                    got = True
                else:
                    # 单参数重载 = 两参数重载的 key 命名空间 0；两侧算法一致即可
                    cur.execute("SELECT pg_try_advisory_lock(hashtext(%s))", (lock_key,))
                    row = cur.fetchone()
                    got = bool(row and row[0])
        except Exception as e:  # noqa: BLE001
            logger.warning("跨副本锁：抢锁失败（key={}）: {}", lock_key, e)
            self._close_quietly()
            return False

        if not got:
            # 抢不到就把这条连接立刻还掉：不留空连接（连接数很贵，且它啥也没干）
            self._close_quietly()
            logger.info("跨副本锁：key={} 已被其它副本持有，本副本不执行", lock_key)
            return False

        self.acquired = True
        self.key = lock_key
        logger.debug("跨副本锁：已获取 key={}", lock_key)
        return True

    def release(self) -> None:
        """
        释放锁并关闭这条专用连接。

        先 `pg_advisory_unlock` 再 close：显式解锁能确认锁真的放掉了（并打日志），
        比"靠 close 让 PG 自动回收"更可观测；两条路都走，任一步失败也不抛
        （进程正要退出时抛异常毫无意义）。
        """
        conn = self._conn
        was_acquired = self.acquired
        self.acquired = False
        self._conn = None
        if conn is None:
            return

        if was_acquired:
            try:
                with conn.cursor() as cur:
                    cur.execute("SELECT pg_advisory_unlock(hashtext(%s))", (self.key,))
                    row = cur.fetchone()
                    if not (row and row[0]):
                        # 正常情况下会话还活着就一定持有；False 说明锁已被 PG 回收
                        logger.debug("跨副本锁：key={} 解锁返回 false（可能已被回收）", self.key)
            except Exception as e:  # noqa: BLE001
                logger.warning("跨副本锁：解锁失败（key={}），靠关闭连接回收: {}", self.key, e)

        self._close_quietly(conn)

    def _close_quietly(self, conn: Optional[Any] = None) -> None:
        """关连接，吞掉所有异常（连接可能已断）"""
        target = conn if conn is not None else self._conn
        if target is None:
            return
        try:
            target.close()
        except Exception:  # noqa: BLE001
            pass
        if conn is None:
            self._conn = None

    # ── 上下文管理器 ──

    def __enter__(self) -> "AdvisoryLock":
        self.acquire()
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.release()

    def __repr__(self) -> str:  # pragma: no cover - 调试用
        return f"AdvisoryLock(key={self.key!r}, acquired={self.acquired})"


# ==================== 异步包装 ====================
#
# psycopg2 是**阻塞式**的：connect() 在库不可达时能卡到超时、执行也要等网络往返。
# 直接放进协程会卡死事件循环（本引擎的 /health 靠事件循环心跳，卡了就会被看门狗杀掉），
# 所以获取与释放在 `asyncio.to_thread` 里跑。


async def acquire_async(key: str, blocking: bool = False) -> Optional[AdvisoryLock]:
    """
    异步抢锁。

    Returns:
        抢到 → 返回**必须**在结束时 `release_async(lock)` 的锁对象；
        抢不到（或锁服务不可用）→ 返回 None。
    """
    lock = AdvisoryLock(key)
    got = await asyncio.to_thread(lock.acquire, None, blocking)
    if not got:
        return None
    return lock


async def release_async(lock: Optional[AdvisoryLock]) -> None:
    """异步释放（配套 `acquire_async`）；传 None 是安全的空操作"""
    if lock is None:
        return
    await asyncio.to_thread(lock.release)
