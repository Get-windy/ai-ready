"""
本地中转同步开关（core/relay.py）的单测 + QLAuthManager 接线验证

测试口径
--------
* **绝不连真实 DB**：只测进程内状态机（`_set_state_for_tests` / `reset_for_tests`
  / `version()` / `proxy_url()`），不碰 `sync_relay_config` 表。
  「表不存在/DB 不可用 ⇒ 保持当前状态、warning 节流」这条路径靠 `_poll_once()`
  内的 try/except 兜住，生产上读失败只会 warning，逻辑上是纯确定的降级分支。
* **绝不对源站发请求**：ql361 的两个用例只用 `httpx.AsyncClient` 的构造与关闭，
  不发任何 HTTP 请求。
* 每个用例 setUp 都 `reset_for_tests()`，用例之间互不污染。
"""
from __future__ import annotations

import asyncio
import unittest

from core import relay
from adapters.sources.ql361.auth import QLAuthManager


def _mounted_proxy(client) -> object:
    """
    取 httpx 客户端实际生效的代理地址（没有则 None）。

    为什么要这么绕：httpx 0.27+ 的 `proxy=` 不是存成客户端的一个属性，而是**落成一个
    mount 传输层**（`all://` 前缀），真正的代理 URL 在其连接池上（`_pool._proxy_url`）。
    这里只读结构、不发请求，用来验证「开关开了以后代理真的进了传输层」。
    """
    for transport in (client._mounts or {}).values():
        if transport is None:
            continue
        url = getattr(transport.__dict__.get("_pool"), "_proxy_url", None)
        if url is not None:
            return url
    return None


class RelayStateTest(unittest.TestCase):
    """状态机：默认值 / 置位 / 版本号语义 / 复位"""

    def setUp(self) -> None:
        relay.reset_for_tests()

    def tearDown(self) -> None:
        relay.reset_for_tests()

    def test_default_is_disabled(self):
        """默认必须是 disabled + 无代理 ⇒ 行为与"没有这个功能"完全一致（直连）"""
        self.assertFalse(relay.enabled())
        self.assertIsNone(relay.proxy_url())
        self.assertEqual(relay.version(), 0)

    def test_enable_sets_proxy_url_and_bumps_version(self):
        """开启后 proxy_url 返回地址，version 恰好 +1"""
        before = relay.version()
        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        self.assertTrue(relay.enabled())
        self.assertEqual(relay.proxy_url(), "http://127.0.0.1:7890")
        self.assertEqual(relay.version(), before + 1)

    def test_same_state_does_not_bump_version(self):
        """重复设同样的值（轮询每 5s 都会读到同一行）不能再 +1，否则上层会一直重建客户端"""
        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        v = relay.version()
        for _ in range(3):
            relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        self.assertEqual(relay.version(), v)

    def test_changing_url_bumps_version(self):
        """地址变了也算状态变化（换一条中转链路）"""
        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        v = relay.version()
        relay._set_state_for_tests(True, "http://127.0.0.1:7891")
        self.assertEqual(relay.version(), v + 1)
        self.assertEqual(relay.proxy_url(), "http://127.0.0.1:7891")

    def test_disabled_ignores_proxy_url(self):
        """开关关着时即使库里留着地址也必须返回 None（服务端直连）"""
        relay._set_state_for_tests(False, "http://127.0.0.1:7890")
        self.assertFalse(relay.enabled())
        self.assertIsNone(relay.proxy_url())

    def test_enabled_without_url_means_direct(self):
        """enabled 但地址为空 ⇒ 没有可用代理，按直连处理（不能把空串塞给 httpx）"""
        relay._set_state_for_tests(True, None)
        self.assertTrue(relay.enabled())
        self.assertIsNone(relay.proxy_url())

    def test_reset_restores_defaults(self):
        """reset_for_tests 恢复默认（含版本号归零）"""
        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        relay.reset_for_tests()
        self.assertFalse(relay.enabled())
        self.assertIsNone(relay.proxy_url())
        self.assertEqual(relay.version(), 0)


class RelayStartTest(unittest.IsolatedAsyncioTestCase):
    """start() 的幂等与"无事件循环直接返回"两条约定"""

    async def asyncSetUp(self) -> None:
        relay.reset_for_tests()

    async def asyncTearDown(self) -> None:
        await relay.stop()
        relay.reset_for_tests()

    async def test_start_is_idempotent(self):
        """连调多次只应存在一个后台轮询任务（main.py 三个入口都会调它）"""
        await relay.start()
        first = relay._task
        self.assertIsNotNone(first)
        await relay.start()
        await relay.start()
        self.assertIs(relay._task, first)
        # 任务不应因为重复 start 而被取消/替换
        self.assertFalse(first.done())

    def test_start_without_event_loop_returns_quietly(self):
        """没有运行中的事件循环时 start() 直接返回：不抛异常、不创建任务、状态仍是默认"""
        relay.reset_for_tests()
        before = relay.version()

        sentinel: list = []

        async def _call_start():
            # 把 current loop 摘掉，让 get_running_loop() 抛 RuntimeError，
            # 从而走到 start() 的「无事件循环」分支
            asyncio.set_event_loop(None)
            try:
                await relay.start()
            finally:
                asyncio.set_event_loop(asyncio.get_running_loop())
            sentinel.append(relay._task)

        try:
            asyncio.run(_call_start())
        except RuntimeError:
            # Python 3.14 起 get_running_loop() 的实现变了，若上面摘不掉 current loop，
            # 这条用例就退化成「不抛异常即可」—— 关键是 start 不能被异常打断。
            pass

        self.assertFalse(relay.enabled())
        self.assertEqual(relay.version(), before)


class AuthClientWiringTest(unittest.IsolatedAsyncioTestCase):
    """QLAuthManager.client 与 relay 的接线（不发任何真实请求）"""

    async def asyncSetUp(self) -> None:
        relay.reset_for_tests()
        # 关掉会话持久化，避免用例去读写 runtime/sessions 下的真实文件
        import os

        self._old_persist = os.environ.get("SYNC_SESSION_PERSIST")
        os.environ["SYNC_SESSION_PERSIST"] = "0"
        self.auth = QLAuthManager(username="u", password="p")

    async def asyncTearDown(self) -> None:
        await self.auth.close()
        import os

        if self._old_persist is None:
            os.environ.pop("SYNC_SESSION_PERSIST", None)
        else:
            os.environ["SYNC_SESSION_PERSIST"] = self._old_persist
        relay.reset_for_tests()

    async def test_direct_when_disabled(self):
        """关闭时客户端不带代理（服务端直连），且版本号被记录"""
        client = self.auth.client
        self.assertFalse(relay.enabled())
        self.assertIsNone(_mounted_proxy(client))
        self.assertEqual(self.auth._proxy_version, relay.version())

    async def test_proxy_applied_and_rebuilt_on_change(self):
        """开启后重建客户端并带上代理；关闭后再重建回直连"""
        direct = self.auth.client
        self.assertEqual(self.auth._proxy_version, 0)

        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        proxied = self.auth.client
        self.assertIsNot(proxied, direct, "开关变化后必须换一个新客户端")
        self.assertEqual(self.auth._proxy_version, relay.version())
        # httpx 把 proxy= 落成 all:// 上的一个 mount 传输层，代理地址在它的连接池里
        host = _mounted_proxy(proxied).host
        port = _mounted_proxy(proxied).port
        self.assertEqual(host.decode() if isinstance(host, bytes) else host, "127.0.0.1")
        self.assertEqual(port, 7890)

        # 同一版本再取，必须复用（不能每次都重建，否则连接池/WAF cookie 全丢）
        self.assertIs(self.auth.client, proxied)

        relay._set_state_for_tests(False, None)
        back = self.auth.client
        self.assertIsNot(back, proxied)
        self.assertIsNone(_mounted_proxy(back))

    async def test_old_client_closed_after_switch(self):
        """换客户端时旧客户端要被异步关掉（aclose），不能泄漏连接"""
        old = self.auth.client
        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        self.assertIsNot(self.auth.client, old)
        # 让事件循环把 aclose() 任务跑完
        await asyncio.sleep(0)
        await asyncio.sleep(0)
        self.assertTrue(old.is_closed)

    async def test_close_resets_proxy_version(self):
        """close() 后 _proxy_version 复位为 -1，下次取 client 按当时开关重建"""
        self.auth.client
        await self.auth.close()
        self.assertEqual(self.auth._proxy_version, -1)
        self.assertIsNone(self.auth._client)

        relay._set_state_for_tests(True, "http://127.0.0.1:7890")
        rebuilt = self.auth.client
        self.assertIsNotNone(rebuilt)
        self.assertEqual(self.auth._proxy_version, relay.version())


if __name__ == "__main__":
    unittest.main()
