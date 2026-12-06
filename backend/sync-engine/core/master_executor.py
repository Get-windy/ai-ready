"""
基础资料同步的**串行执行器**（每次运行一个独立的私有事件循环 + 一条专属数据库连接）

════════════════════════════════════════════════════════════════════════
为什么需要这一层（历史事故根因）
════════════════════════════════════════════════════════════════════════

`run_master_sync` 是 async（HTTP 抓取走异步 client），但**写库全用阻塞 psycopg2，
直接跑在事件循环线程上**。商品 3324 / 客户 3484 / 条码 6108 / 单位 4610 这种量级时，
一条 `cur.execute` 就是几百毫秒的**阻塞**，事件循环被整段卡住 —— 表现是
`/health` 与页面所有请求超时（2026-10-29 实报，30s 全超时）。

改造只做一件事：**把整个资料同步搬到一个工作线程里跑**，线程内自建独立事件循环，
主循环只 `await` 这个线程的结果。于是：

  · 主事件循环（web / 定时器 / 取消 / 进度查询）**始终可调度**；
  · 阻塞写库仍然只是阻塞**那个工作线程**，与主循环无关。

════════════════════════════════════════════════════════════════════════
线程 / 连接 / 上下文安全（改动前请先读，这几条都是硬约束）
════════════════════════════════════════════════════════════════════════

① **一次运行 = 一个线程 + 一个事件循环 + 一条连接**，且这条连接**只在这个线程里用**。
   psycopg2 连接不是线程安全的；绝不能在多个 `asyncio.to_thread` 线程之间共享，
   也不能把它从主线程带进工作线程（那等于跨线程使用）。
   ⇒ 所以 `db_dsn` 传进来，连接由工作线程**自己**建立、自己关闭。

② **HTTP client 也在工作线程内重建**。`QLAPIClient` 的令牌桶 `RateLimiter` 与
   登录单飞锁 `_login_lock` 都是 `asyncio.Lock()`，绑定**创建它时的事件循环**
   （3.10+ 在 `acquire()` 时才真正绑定 loop）⇒ 主循环里的 client 拿到工作线程的
   循环里用会报 "is bound to a different event loop"。所以只从主循环的 source
   复制**账号密码**等标量参数，在工作线程里重新 `create_source` / `authenticate`。

③ **job_id（contextvars）必须显式复制进线程**。`asyncio.to_thread` 会顺带复制
   调用点的 context，但 `ThreadPoolExecutor.submit` 不会 —— 这里用
   `contextvars.copy_context().run` 显式带入，保证 `history_ctx` 里写的
   `sync_history.job_id` 与主循环那次作业一致（台账口径不变）。

④ **绝不使用 `core.db.get_session_factory()`**。SQLAlchemy async 引擎绑定主循环，
   在工作线程的循环里用会出事。本模块内唯一的 asyncpg/SQLAlchemy 用法是图片本地化
   （`_localize_master_images`），它**留在主循环里跑**，见 master_sync.run_master_sync
   的注释。

⑤ **异常原样冒泡**：线程把 `(True, 结果)` / `(False, 异常对象)` 放进同一个交接点，
   主循环拿到 `(False, e)` 后**直接 `raise e`** —— 同一个异常对象、同一份 traceback，
   orchestrator 的 try/except 行为不变；`CancelledError` 也不会被吞。

⑥ **串行**：任何时刻只跑一个 `master` 运行（与 `orchestrator._SYNC_LOCK`
   「同一时刻只有一个作业写库」的口径一致）。第二次提交若撞上第一个还没收尾，
   调用方会收到一个明确的 `RuntimeError` —— **绝不排队**：排队可能一等就是几十分钟，
   还会让重复点击在后台叠加出第二轮整档同步。

⑦ **取消/超时**：阻塞写库**不可中断**（psycopg2 没有取消语义）。主循环被取消时，
   这里**不会**假装线程已经停下（槽位要等线程真的结束才释放，见 `_slot_idle()`），
   所以后续运行会拿到上面那个 `RuntimeError`，而不是在旧线程仍在写库时再开一条连接。
   单条 `cur.execute` 的等待上限靠会话级 `lock_timeout`，慢查询靠 `statement_timeout`
   （见 `configure_session`）。
"""
from __future__ import annotations

import asyncio
import collections
import contextvars
import threading
import sys
import traceback
import uuid
from typing import Any, Callable, Dict, Optional, Tuple

try:                                             # 引擎里一定有 loguru；单测环境可能没有
    from loguru import logger
except Exception:                                # noqa: BLE001
    import logging

    logger = logging.getLogger(__name__)


#: 单条语句在库内的最长执行时间（毫秒）。`lock_timeout` 只挡**等锁**，
#: 一条全表 UPDATE（如 `_bridge_crm_customers` 的 INSERT…SELECT）不撞锁也能跑几十秒 ——
#: 而这段时间里主循环里的「取消」是传达不下去的（见模块头 ⑦）。
#: 宁可让它失败（该 kind 记一条 `失败:` 台账），也不要拖着工作线程不放。
STATEMENT_TIMEOUT_MS = 300000


# ══════════════════════════════════════════════════════════════════
# 运行登记（进程内，供可观测性 / 测试断言）
# ══════════════════════════════════════════════════════════════════

#: run_id → (状态, 名字, 线程名, 线程对象)。只留最近 N 条，避免长跑进程无限增长。
_RUNS: "collections.OrderedDict[str, Tuple[str, str, str, threading.Thread]]" = (
    collections.OrderedDict())
_RUNS_MAX = 16
_RUNS_LOCK = threading.Lock()


def _remember(run_id: str, status: str, label: str,
              thread_name: Optional[str] = None,
              thread: Optional[threading.Thread] = None) -> None:
    """登记/更新一次运行的状态（只用于日志与可观测性，不参与控制流）。"""
    with _RUNS_LOCK:
        old = _RUNS.get(run_id)
        t_name = thread_name or (old[2] if old else threading.current_thread().name)
        t_obj = thread or (old[3] if old else threading.current_thread())
        _RUNS[run_id] = (status, label, t_name, t_obj)
        while len(_RUNS) > _RUNS_MAX:
            _RUNS.popitem(last=False)


def run_states() -> Dict[str, Tuple[str, str, str]]:
    """当前/最近的 master 运行状态快照 `{run_id: (status, label, thread)}`（调试与自测用）。"""
    with _RUNS_LOCK:
        return {rid: (v[0], v[1], v[2]) for rid, v in _RUNS.items()}


# ══════════════════════════════════════════════════════════════════
# 串行判定：只看「上一个工作线程是否真的退出了」
# ══════════════════════════════════════════════════════════════════
#
# 为什么不用 Future/信号量来判定"忙"：主循环被取消（CancelledError）或超时时，
# await 会立刻返回，但线程还在写库 —— 若那时就把槽位释放掉，下一次运行会再开一条
# 连接并发写同一批档案表。这里以**线程存活**为准：线程是 daemon，`is_alive()`
# 在进程退出时也不会拦住任何东西。

def _live_threads() -> list:
    """存活的 master 工作线程 `[(run_id, (状态, 名字, 线程名, 线程对象)), ...]`。"""
    with _RUNS_LOCK:
        runs = list(_RUNS.items())
    return [(rid, v) for rid, v in runs if v[3] is not None and v[3].is_alive()]


def _slot_idle() -> bool:
    """上一个 master 工作线程是否已经退出（退出了才算空闲）。"""
    return not _live_threads()


def _slot_owner() -> Tuple[str, str]:
    """占用者 `(run_id, label)`，没有则 `("-", "-")`。"""
    live = _live_threads()
    if not live:
        return "-", "-"
    rid, v = live[-1]
    return rid, v[1]


# ══════════════════════════════════════════════════════════════════
# 线程内：连接会话参数
# ══════════════════════════════════════════════════════════════════

def configure_session(cur, conn, *, statement_timeout_ms: int = STATEMENT_TIMEOUT_MS) -> None:
    """
    给这条（工作线程独占的）连接设**语句级上限**。

    · `lock_timeout = 10s`：沿用改造前的口径 —— 宁可这一条失败回滚，也不要无限期卡住；
    · `statement_timeout`：新增。写库搬到线程后不再会卡死事件循环，但一条慢语句仍会
      让这个线程一直占着槽位、且主循环里的取消传达不进去（见模块头 ⑦）。
    """
    # ⚠️ 不能用参数化 `SET statement_timeout = %s`：PG 的 SET 不接受绑定参数
    #    （syntax error at or near "$1"）。这里是**代码内常量**，不存在注入面。
    try:
        cur.execute("SET lock_timeout = '10s'")
    except Exception as e:                           # noqa: BLE001
        logger.warning("设置 lock_timeout 失败（继续执行）: {}", str(e)[:100])
    try:
        cur.execute("SET statement_timeout = {}".format(int(statement_timeout_ms)))
    except Exception as e:                           # noqa: BLE001
        logger.warning("设置 statement_timeout 失败（继续执行）: {}", str(e)[:100])
    try:
        conn.commit()                # 会话级 SET 立刻生效，不随首个写事务一起回滚
    except Exception:                # noqa: BLE001
        pass


# ══════════════════════════════════════════════════════════════════
# 对外：把一次「资料阶段」丢进工作线程
# ══════════════════════════════════════════════════════════════════

async def run_in_worker(
    maker: Callable[[], Any],
    *,
    label: str = "master",
) -> Any:
    """
    在工作线程的新事件循环里执行 `maker()` 返回的协程，返回其结果。

    Args:
        maker: **无参可调用**，在被调用时（已处于工作线程内）返回要 await 的协程。
               写成可调用而不是直接传协程：协程对象在**主线程**创建就会把某些资源
               绑在主循环上，放到线程里才创建才是干净的做法。
        label: 日志/登记用的名字。

    Returns:
        `maker()` 协程的返回值。异常按原样抛出（见模块头 ⑤）。

    Raises:
        RuntimeError: 另一个 master 运行还没收尾（绝不排队，见模块头 ⑥）。
    """
    if not callable(maker):
        raise TypeError("maker 必须是无参可调用对象（不要在调用方先创建协程）")

    run_id = uuid.uuid4().hex[:12]
    # ★ 显式复制 contextvars：ThreadPoolExecutor/asyncio.to_thread 会顺带复制，
    #   裸 threading.Thread **不会** —— 不复制的话工作线程里 current_job_id() 是 None，
    #   `sync_history.job_id` 就挂不到本次作业上了。
    ctx = contextvars.copy_context()
    box: list = []          # 线程 → 主循环的唯一交接点：[0] = (ok, payload)

    def _target() -> Any:
        """工作线程入口：新建**私有**事件循环，跑完即关（3.10+ 的 asyncio.run 也负责收尾）。"""
        _remember(run_id, "running", label, threading.current_thread().name)
        try:
            # ⚠️ maker() 必须在这里（线程内）调用：协程、psycopg2 连接、HTTP client
            #    都要在本线程的循环里诞生，绝不能在主循环创建后带进来。
            return asyncio.run(maker())
        except asyncio.CancelledError:
            _remember(run_id, "cancelled", label)
            raise
        except BaseException as e:                   # noqa: BLE001 - 只登记状态，异常继续上抛
            _remember(run_id, "failed", f"{label}:{type(e).__name__}")
            raise
        else:
            _remember(run_id, "success", label)

    def _thread() -> None:
        """工作线程：把结果/异常原样放进 box（异常绝不在这里吞掉）。"""
        try:
            box.append((True, ctx.run(_target)))
        except BaseException as e:                   # noqa: BLE001 - 原样搬运
            _log_thread_exception(e)
            box.append((False, e))

    if not _slot_idle():
        owner_id, owner_label = _slot_owner()
        raise RuntimeError(
            "基础资料同步仍在收尾（上一轮未结束：{} / {}），本次不重复启动"
            .format(owner_id, owner_label))

    thread = threading.Thread(target=_thread, name=f"master-sync-{run_id}", daemon=True)
    try:
        thread.start()
    except BaseException as e:
        _remember(run_id, "failed", f"{label}:{type(e).__name__}")
        raise RuntimeError(f"无法启动基础资料同步线程: {e}") from e

    # 登记线程对象：串行判定看的是"这个线程还活着吗"（见 _slot_idle）
    _remember(run_id, "running", label, thread.name, thread)
    logger.info("基础资料阶段转入工作线程（run={} thread={} label={}）",
                run_id, thread.name, label)

    # 用短轮询把"一个线程"变成"可 await 的结果"：
    #   · 不用 future.result() 直接 await —— 那样取消要等线程跑完才返回；
    #   · 这里取消会立刻回到调用方，但线程**照常在后台把写事务收尾**（psycopg2 不可中断），
    #     槽位也等它真的退出才释放，所以不会出现两条连接并发写同一批档案表。
    while True:
        if box:
            ok, payload = box[0]
            break
        await asyncio.sleep(0.02)

    if ok:
        return payload
    raise payload                     # 原对象、原 traceback，调用方的 try/except 行为不变


def _log_thread_exception(e: BaseException) -> None:
    """
    记一条**带首个抛出点**的日志。

    <p>线程里 re-raise 的异常，其 `__traceback__` 是完整的；主循环 `raise e` 重新抛出后，
    从 raise 点往上才是线程内的栈，日志里逐帧打出来才好看清"卡在哪句 SQL"。
    异常本身**不做任何包装或降级**，只是额外打日志（try/except 行为不变）。</p>
    """
    if isinstance(e, (asyncio.CancelledError, SystemExit, KeyboardInterrupt)):
        return
    try:
        frames = traceback.extract_tb(e.__traceback__)
        where = " <- ".join(
            "{}:{}:{}".format(*(f.filename.rsplit("/", 1)[-1].rsplit("\\", 1)[-1],
                                f.lineno, f.name))
            for f in frames[-4:])
        logger.warning("基础资料工作线程异常 [{}]: {}（{}）",
                       type(e).__name__, str(e)[:160], where)
    except Exception:                                # noqa: BLE001
        print("master worker failed: {!r}".format(e), file=sys.stderr)
