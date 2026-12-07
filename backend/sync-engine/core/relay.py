"""
本地中转同步开关（relay）

背景
----
生产服务器出口 IP 被源站（ql361 前面的腾讯 EdgeOne）按安全策略拦截 / 限流时，
可以把 ql361 的请求**改走一条本地 HTTP CONNECT 代理链**出去：

    引擎(python) ──CONNECT──▶ 生产 172.17.0.1:7890 ──SSH 反向隧道──▶ 本地 Docker 代理 ──▶ ql361

代理由本地 Docker 提供，经 SSH 反向隧道送到生产宿主机的 `172.17.0.1:7890`。
是否启用由**后端**在「外链同步」页上的开关决定，状态落在生产库表：

    sync_relay_config(id = 1, enabled boolean, proxy_url text, updated_at timestamptz)

本模块只做一件事：**周期性地把那个开关读进进程内状态**，供 `QLAuthManager.client`
在建 httpx 客户端时决定 `proxy=` 传什么。

设计要点
--------
* **绝不阻塞同步**。读表失败（表还没迁移、DB 不可用、权限不够）时**保持当前状态**
  （进程刚起来时即 disabled = 直连，与改造前行为完全一致），只 warning，
  且同一原因 60s 内最多一条 —— 5s 一次轮询如果每次都打一条日志，一小时就是 720 条噪声。
* **失败方向是「直连」**：read 失败不改变状态；默认状态也是 disabled。
  也就是说中转链路坏了，引擎退化成改造前的行为，而不是「一条请求都发不出去」。
* **状态变化才算版本**：`version()` 只在 `(enabled, proxy_url)` 真的变化时 +1，
  避免每 5s 都让上层误以为要重建客户端。
* **进程内状态**，与 pause / 熔断同口径：多副本各自轮询同一张表，最坏情况下
  各副本切换时刻相差一个轮询周期（≤5s），这是可接受的。

上层用法（见 adapters/sources/ql361/auth.py 的 client 属性）::

    from core import relay

    v = relay.version()
    if self._client is not None and v != self._proxy_version:
        ...  # 关掉旧客户端，新建时带上 relay.proxy_url()
"""
from __future__ import annotations

import asyncio
import time
from typing import Optional, Tuple

from loguru import logger

__all__ = [
    "start",
    "stop",
    "proxy_url",
    "version",
    "enabled",
    "reset_for_tests",
    "_set_state_for_tests",
]

#: 轮询间隔（秒）
POLL_INTERVAL = 5.0

#: 同一个失败原因最多每多少秒告警一次
WARN_INTERVAL = 60.0

#: 单次查询超时（秒）。轮询是后台任务，DB 卡住时不能把它挂死在那儿。
QUERY_TIMEOUT = 10.0

_SELECT_SQL = "SELECT enabled, proxy_url FROM sync_relay_config WHERE id = 1"

# ── 进程内状态 ──────────────────────────────────────────────────
# 默认 disabled / 无代理 ⇒ 行为与「没有中转同步这个功能」完全一致。
_state: Tuple[bool, Optional[str]] = (False, None)
_version: int = 0
_task: Optional["asyncio.Task"] = None
_last_warn_at: float = 0.0
_last_warn_reason: str = ""


def enabled() -> bool:
    """当前是否启用本地中转（只读快照，给诊断接口用）"""
    return _state[0]


def proxy_url() -> Optional[str]:
    """
    当前生效的代理地址。

    Returns:
        enabled 且 proxy_url 非空时返回该地址（如 ``http://172.17.0.1:7890``），
        否则返回 ``None``（= 服务端直连）。
    """
    is_on, url = _state
    if not is_on:
        return None
    return url or None


def version() -> int:
    """
    状态版本号：`(enabled, proxy_url)` 每变化一次 +1。

    上层（`QLAuthManager.client`）用它判断「要不要重建 httpx 客户端」——
    只在版本变化时重建，避免每次取 client 都重建（那会把连接池和 WAF cookie 全丢掉，
    反过来触发源站风控）。
    """
    return _version


def _apply(new_state: Tuple[bool, Optional[str]]) -> None:
    """写入状态；只有真的变化才 +1 版本并记日志"""
    global _state, _version
    if new_state == _state:
        return
    old = _state
    _state = new_state
    _version += 1
    if new_state[0]:
        logger.warning(
            "本地中转同步：已启用，ql361 请求改走代理 {}（原状态: enabled={}, proxy_url={}）",
            new_state[1], old[0], old[1],
        )
    else:
        logger.warning(
            "本地中转同步：已关闭，ql361 请求服务端直连（原状态: enabled={}, proxy_url={}）",
            old[0], old[1],
        )


def _warn_throttled(reason: str, exc: object) -> None:
    """
    同一原因 60s 内最多 warning 一次。

    「同一原因」按异常文本的头 160 字判等 —— psycopg 的错误消息里带表名/列名，
    表没迁移和连接被拒会是两条不同的文本，各自节流，不会互相盖掉。
    """
    global _last_warn_at, _last_warn_reason
    now = time.monotonic()
    if reason == _last_warn_reason and now - _last_warn_at < WARN_INTERVAL:
        logger.debug("本地中转同步：读取开关失败（已节流，{:.0f}s 后才会再告警）: {}",
                     WARN_INTERVAL - (now - _last_warn_at), exc)
        return
    _last_warn_at = now
    _last_warn_reason = reason
    logger.warning(
        "本地中转同步：读取 sync_relay_config 失败，保持当前状态（enabled={}，"
        "不影响同步）: {}",
        _state[0], exc,
    )


async def _read_from_db() -> Optional[Tuple[bool, Optional[str]]]:
    """
    读一次表。

    Returns:
        ``(enabled, proxy_url)``；行不存在时返回 ``(False, None)``（= 直连）；
        **读失败返回 None**（调用方据此「保持当前状态」，不做任何切换）。
    """
    from sqlalchemy import text as sql_text

    from core.db import get_session_factory      # 惰性 import：避免循环依赖

    factory = get_session_factory()
    async with factory() as session:
        row = (await session.execute(sql_text(_SELECT_SQL))).first()
    if row is None:
        # 表在但 id=1 那一行还没写入 ⇒ 视作关闭（与前端默认关一致）
        return (False, None)
    raw_enabled = row[0]
    raw_url = row[1]
    url = (raw_url or "").strip() or None
    return (bool(raw_enabled), url)


async def _poll_once() -> None:
    """单次轮询。**任何异常都不上抛** —— 后台任务不能因为一次读失败就死掉。"""
    try:
        state = await asyncio.wait_for(_read_from_db(), timeout=QUERY_TIMEOUT)
    except asyncio.CancelledError:
        raise
    except Exception as e:  # noqa: BLE001 - 读失败保持当前状态，绝不阻塞同步
        _warn_throttled(str(e)[:160], e)
        return
    if state is None:
        return
    _apply(state)


async def _loop() -> None:
    """每 5s 轮询一次；启动首刷由 start() 负责，这里先等一个周期"""
    logger.info("本地中转同步：开始轮询 sync_relay_config（每 {:.0f}s 一次）", POLL_INTERVAL)
    await asyncio.sleep(POLL_INTERVAL)
    while True:
        await _poll_once()
        await asyncio.sleep(POLL_INTERVAL)


async def start() -> None:
    """
    幂等启动后台轮询任务。

    * 已有任务在跑 ⇒ 直接返回（多入口 main.py 的 run_once/run_daemon/run_multi_tenant
      都会调它，重复调用无害）；
    * 没有运行中的事件循环 ⇒ 直接返回（同步上下文里调用不应该炸，此时状态保持默认 disabled，
      上层按直连处理）。
    """
    global _task
    if _task is not None and not _task.done():
        return
    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:
        logger.debug("本地中转同步：没有运行中的事件循环，跳过启动（按直连处理）")
        return

    async def _runner() -> None:
        global _task
        try:
            await _loop()
        except asyncio.CancelledError:
            logger.debug("本地中转同步：轮询任务已取消")
            raise
        except Exception as e:  # noqa: BLE001 - 轮询任务意外退出也绝不拖住同步
            logger.warning("本地中转同步：轮询任务意外退出（保持当前状态）: {}", e)

    # 启动时**先同步读一次**再交给后台任务：否则「登录」这类启动后的第一批请求
    # 可能赶在首次轮询之前发生，会在中转已开启的情况下误走直连。
    try:
        await _poll_once()
    except asyncio.CancelledError:
        raise
    except Exception as e:  # noqa: BLE001 - 首刷失败保持默认直连，绝不阻塞启动
        logger.debug("本地中转同步：启动首刷失败（保持默认直连）: {}", e)

    _task = loop.create_task(_runner(), name="relay-config-poller")
    logger.info("本地中转同步：轮询任务已启动（当前 enabled={}，proxy_url={}）",
                _state[0], _state[1])


async def stop() -> None:
    """停止轮询任务（进程退出/测试清理用；未启动时无副作用）"""
    global _task
    task, _task = _task, None
    if task is None or task.done():
        return
    task.cancel()
    try:
        await task
    except (asyncio.CancelledError, Exception):  # noqa: BLE001
        pass


def reset_for_tests() -> None:
    """
    恢复默认状态（disabled / 无代理 / version=0）并丢弃轮询任务引用（不等待）。

    生产路径不要调 —— 它会把版本号清零，等于让已建好的客户端误以为「状态变了」。
    """
    global _state, _version, _task, _last_warn_at, _last_warn_reason
    _state = (False, None)
    _version = 0
    _task = None
    _last_warn_at = 0.0
    _last_warn_reason = ""


def _set_state_for_tests(is_enabled: bool, url: Optional[str]) -> None:
    """直接置位（测试用；走 `_apply`，所以版本号语义与生产一致）"""
    _apply((bool(is_enabled), (url or None)))
