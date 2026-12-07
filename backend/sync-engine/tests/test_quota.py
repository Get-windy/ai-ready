"""
`core/quota.py` 的单元测试（stdlib unittest，**不连数据库**）

测试策略
--------
配额层有三种状态来源：数据库共享状态、进程内降级状态、以及"DB 挂了"的切换点。
真实数据库不在单测范围内（需要 PG 实例，且 CI 里没有），所以这里全部走
`SYNC_QUOTA_DB_ENABLED=0` 这条**生产上真实存在**的路径（`init_schema` 之外的
所有函数都支持它），进程内状态与 DB 版本的语义是一致的（同一套公式），
因此这里覆盖的就是配额语义本身。

时间相关的断言一律用**宽松下界**：令牌桶的实现里有抖动（0~50ms）和分段 sleep，
断言写死具体毫秒数会在慢机器上随机失败。这里只断言"必须等过多久"，
不断言"最多等多久"—— 后者是性能指标，不是正确性。
"""
from __future__ import annotations

import asyncio
import os
import unittest

from core import quota


class QuotaKeyTest(unittest.TestCase):
    """bucket key：稳定性 / 差异性 / 不泄露明文账号"""

    def test_same_account_same_key(self) -> None:
        """同 (类型, host, 账号) 必须算出同一个 key —— 否则跨副本各算一个桶，共享就失效了"""
        a = quota.account_bucket_key("ql361", "22stable.ql361.com", "alice")
        b = quota.account_bucket_key("ql361", "22stable.ql361.com", "alice")
        self.assertEqual(a, b)
        self.assertTrue(a.startswith("ql361|22stable.ql361.com|"))

    def test_different_host_or_account_differs(self) -> None:
        base = quota.account_bucket_key("ql361", "22stable.ql361.com", "alice")
        self.assertNotEqual(base, quota.account_bucket_key("ql361", "other.ql361.com", "alice"))
        self.assertNotEqual(base, quota.account_bucket_key("ql361", "22stable.ql361.com", "bob"))
        self.assertNotEqual(base, quota.account_bucket_key("qilan", "22stable.ql361.com", "alice"))

    def test_username_not_in_plaintext(self) -> None:
        """账号必须在 key 里被哈希掉：这张表会被 DBA 直接查、key 会进日志"""
        key = quota.account_bucket_key("ql361", "22stable.ql361.com", "secret_user_name")
        self.assertNotIn("secret_user_name", key)
        self.assertEqual(len(key.rsplit("|", 1)[1]), 12)

    def test_empty_parts_fall_back_to_placeholder(self) -> None:
        """空值不能拼出 "ql361||" 这种彼此碰撞的 key"""
        self.assertEqual(quota.account_bucket_key("", "", ""), "?|?|" + "e3b0c44298fc")


class LocalQuotaTestBase(unittest.IsolatedAsyncioTestCase):
    """所有异步用例的公共基类：强制走本地路径 + 清空进程内状态"""

    async def asyncSetUp(self) -> None:
        self._saved_env = dict(os.environ)
        os.environ["SYNC_QUOTA_DB_ENABLED"] = "0"
        quota.reset_local_state()

    async def asyncTearDown(self) -> None:
        quota.reset_local_state()
        os.environ.clear()
        os.environ.update(self._saved_env)


class TokenBucketTest(LocalQuotaTestBase):
    """令牌桶：首次立即成功、第二次按速率等待、等不到就抛 QuotaUnavailable"""

    async def test_first_acquire_is_immediate(self) -> None:
        """新建桶即满桶：第一次必须 0 等待（否则每轮同步开头都要空等一次）"""
        key = quota.account_bucket_key("ql361", "h1", "u1")
        waited = await quota.acquire(key, rate=2.0)
        self.assertEqual(waited, 0.0)

    async def test_second_acquire_waits_for_refill(self) -> None:
        """
        capacity=1 时连取两次：第一次 0 等待，第二次至少要等约 1/rate 秒。

        断言只取下界（1/rate - 抖动余量）：实现里有 jitter 与 sleep 粒度，
        上界在慢机器上不可靠；但"没等够"一定意味着桶是坏的（超发令牌）。
        """
        key = quota.account_bucket_key("ql361", "h2", "u2")
        rate = 4.0
        first = await quota.acquire(key, rate=rate, capacity=1.0)
        self.assertEqual(first, 0.0)

        loop = asyncio.get_running_loop()
        started = loop.time()
        waited = await quota.acquire(key, rate=rate, capacity=1.0)
        elapsed = loop.time() - started

        # 理论等待 = (1 - 0) / 4 = 0.25s；留 50ms 抖动 + 调度误差的余量
        self.assertGreaterEqual(waited, 0.15)
        self.assertGreaterEqual(elapsed, 0.15)

    async def test_unavailable_when_wait_exceeds_limit(self) -> None:
        """等不到令牌时抛 QuotaUnavailable（调用方据此回落本地桶），且不会无限卡住"""
        key = quota.account_bucket_key("ql361", "h3", "u3")
        await quota.acquire(key, rate=0.2, capacity=1.0)      # 先把桶掏空

        with self.assertRaises(quota.QuotaUnavailable):
            await quota.acquire(key, rate=0.2, capacity=1.0, max_wait_seconds=0.2)

    async def test_illegal_rate_does_not_hang(self) -> None:
        """
        rate<=0 / NaN 时不能空转：这类"看起来在跑、一条也不发"的故障最难查。
        实现会把速率夹到 0.01 并正常走等待/超时逻辑。
        """
        key = quota.account_bucket_key("ql361", "h4", "u4")
        first = await quota.acquire(key, rate=0.0)
        self.assertEqual(first, 0.0)                          # 首次仍是满桶

        with self.assertRaises(quota.QuotaUnavailable):
            await quota.acquire(key, rate=float("nan"), max_wait_seconds=0.1)

    async def test_capacity_defaults_to_at_least_one(self) -> None:
        """低速率（0.1/s）时容量必须 >=1，否则永远攒不满一个令牌 = 同步卡死"""
        key = quota.account_bucket_key("ql361", "h5", "u5")
        self.assertEqual(await quota.acquire(key, rate=0.1), 0.0)
        snapshot = await quota.snapshot(key)
        self.assertGreaterEqual(snapshot["capacity"], 1.0)


class DailyBudgetTest(LocalQuotaTestBase):
    """每日预算：limit 内正常、超出抛 DailyBudgetExceeded、limit<=0 不启用"""

    async def test_third_call_exceeds_limit_two(self) -> None:
        key = quota.account_bucket_key("ql361", "h6", "u6")
        self.assertEqual(await quota.consume_daily(key, limit=2), 1)
        self.assertEqual(await quota.consume_daily(key, limit=2), 2)

        with self.assertRaises(quota.DailyBudgetExceeded) as ctx:
            await quota.consume_daily(key, limit=2)
        # 属性必须齐全：告警与日志直接消费它们
        self.assertEqual(ctx.exception.key, key)
        self.assertEqual(ctx.exception.limit, 2)
        self.assertEqual(ctx.exception.used, 3)

    async def test_limit_not_enabled_returns_zero_without_counting(self) -> None:
        """limit<=0 = 不启用：直接返回 0，且反复调用不累积计数"""
        key = quota.account_bucket_key("ql361", "h7", "u7")
        for _ in range(3):
            self.assertEqual(await quota.consume_daily(key, limit=0), 0)
        self.assertEqual(await quota.consume_daily(key, limit=-5), 0)

        snapshot = await quota.snapshot(key)
        self.assertEqual(snapshot["dailyUsed"], 0)

    async def test_counter_is_capped_at_limit_plus_one(self) -> None:
        """超出的次数不再累加（停在 limit+1），否则跨天清理前数字会无限增长"""
        key = quota.account_bucket_key("ql361", "h8", "u8")
        await quota.consume_daily(key, limit=1)
        for _ in range(3):
            with self.assertRaises(quota.DailyBudgetExceeded):
                await quota.consume_daily(key, limit=1)
        snapshot = await quota.snapshot(key)
        self.assertEqual(snapshot["dailyUsed"], 2)


class HourlyBudgetTest(LocalQuotaTestBase):
    """每小时预算：limit 内正常、超出抛 HourlyBudgetExceeded、limit<=0 不启用"""

    async def test_third_call_exceeds_limit_two(self) -> None:
        key = quota.account_bucket_key("ql361", "h16", "u16")
        self.assertEqual(await quota.consume_hourly(key, limit=2), 1)
        self.assertEqual(await quota.consume_hourly(key, limit=2), 2)

        with self.assertRaises(quota.HourlyBudgetExceeded) as ctx:
            await quota.consume_hourly(key, limit=2)
        # 属性必须齐全：调用方拿它决定"推迟到下一个整点"
        self.assertEqual(ctx.exception.key, key)
        self.assertEqual(ctx.exception.limit, 2)
        self.assertEqual(ctx.exception.used, 3)

    async def test_limit_not_enabled_returns_zero_without_counting(self) -> None:
        """limit<=0 = 不启用：直接返回 0，反复调用既不计数也不抛"""
        key = quota.account_bucket_key("ql361", "h17", "u17")
        for _ in range(5):
            self.assertEqual(await quota.consume_hourly(key, limit=0), 0)
        self.assertEqual(await quota.consume_hourly(key, limit=-3), 0)
        # 本地状态里不该留下任何计数痕迹（尤其别落成 limit+1）
        self.assertNotIn(key, quota._LOCAL_HOURLY)

    async def test_reset_local_state_restarts_counting(self) -> None:
        """reset 清空后同一个 key 从 1 重新计（否则跨用例/跨小时会互相污染）"""
        key = quota.account_bucket_key("ql361", "h18", "u18")
        self.assertEqual(await quota.consume_hourly(key, limit=1), 1)
        with self.assertRaises(quota.HourlyBudgetExceeded):
            await quota.consume_hourly(key, limit=1)

        quota.reset_local_state()

        self.assertEqual(await quota.consume_hourly(key, limit=1), 1)
        with self.assertRaises(quota.HourlyBudgetExceeded):
            await quota.consume_hourly(key, limit=1)




class AimdTest(LocalQuotaTestBase):
    """AIMD：降速有下限、回升不超 ceiling、冷窗期内不回升"""

    async def test_decrease_stops_at_min_rate(self) -> None:
        """
        连续 429 会一直降到 min_rate 就停住（不会降到 0 = 停摆）。

        注意下限是**夹值**而不是精确命中：3.2 × 0.8^k 通常不会正好等于 0.5，
        夹住之后就是 0.5，再乘 0.8 又变成 0.4 被夹回 0.5 —— 因此断言用 >=，
        并额外验证"再降一次仍是同一个值"（= 真停在边界上了）。
        """
        key = quota.account_bucket_key("ql361", "h9", "u9")
        min_rate = float(os.environ.get("SYNC_AIMD_MIN_RPS", "0.5"))
        rates = [await quota.on_rate_limited(key, ceiling=8.0) for _ in range(30)]
        # 单调不增（降速就是降速）
        for prev, cur in zip(rates, rates[1:]):
            self.assertLessEqual(cur, prev)
        self.assertGreaterEqual(rates[-1], min_rate)
        self.assertGreater(rates[-1], 0.0)
        # 已触底：再降一次不会再往下走
        self.assertAlmostEqual(await quota.on_rate_limited(key, ceiling=8.0), rates[-1], places=9)

    async def test_increase_never_exceeds_ceiling(self) -> None:
        """
        回升不超 ceiling。把 recover 窗口设为 0，让每次 on_success 都允许回升；
        还要清掉 15s 写节流（它会走 effective_rate 并返回当前值，行为一致）。
        """
        os.environ["SYNC_AIMD_RECOVER_SECONDS"] = "0"
        key = quota.account_bucket_key("ql361", "h10", "u10")
        ceiling = 4.0
        await quota.on_rate_limited(key, ceiling=ceiling)      # 先从 4.0 降到 3.2

        for _ in range(60):                                    # 反复回升必须收敛在 ceiling
            rate = await quota.on_success(key, ceiling=ceiling)
            quota._LAST_AIMD_WRITE.pop(key, None)               # 绕过 15s 写节流
            self.assertLessEqual(rate, ceiling)

        self.assertAlmostEqual(await quota.effective_rate(key, ceiling=ceiling), ceiling, places=6)

    async def test_success_does_not_increase_right_after_429(self) -> None:
        """刚落过 429 就升速 = 把教训立刻忘掉，会稳定形成 429 震荡 ⇒ 冷窗期内必须保持不变"""
        os.environ["SYNC_AIMD_RECOVER_SECONDS"] = "3600"
        key = quota.account_bucket_key("ql361", "h11", "u11")
        after_429 = await quota.on_rate_limited(key, ceiling=4.0)   # 4.0 * 0.8 = 3.2
        self.assertAlmostEqual(after_429, 3.2, places=6)

        quota._LAST_AIMD_WRITE.pop(key, None)
        self.assertAlmostEqual(await quota.on_success(key, ceiling=4.0), 3.2, places=6)

    async def test_first_success_starts_from_ceiling(self) -> None:
        """从没被限流过的桶：起点就是 ceiling（没证据就别自己降速）"""
        key = quota.account_bucket_key("ql361", "h12", "u12")
        self.assertAlmostEqual(await quota.effective_rate(key, ceiling=6.0), 6.0, places=6)
        self.assertAlmostEqual(await quota.on_success(key, ceiling=6.0), 6.0, places=6)

    async def test_aimd_disabled_returns_ceiling(self) -> None:
        """SYNC_AIMD_ENABLED=0 时降速/回升都退化成"始终是 ceiling" """
        os.environ["SYNC_AIMD_ENABLED"] = "0"
        key = quota.account_bucket_key("ql361", "h13", "u13")
        self.assertAlmostEqual(await quota.on_rate_limited(key, ceiling=5.0), 5.0, places=6)
        self.assertAlmostEqual(await quota.on_success(key, ceiling=5.0), 5.0, places=6)


class SnapshotTest(LocalQuotaTestBase):
    """快照：字段齐全、绝不抛异常"""

    async def test_snapshot_never_raises_for_unknown_key(self) -> None:
        snapshot = await quota.snapshot("never-seen-key")
        for field in (
            "bucketKey", "tokens", "capacity", "rate",
            "dailyUsed", "dailyLimit", "aimdRate", "ceiling", "dbAvailable",
        ):
            self.assertIn(field, snapshot)
        self.assertEqual(snapshot["bucketKey"], "never-seen-key")
        self.assertFalse(snapshot["dbAvailable"])

    async def test_snapshot_reflects_local_state(self) -> None:
        key = quota.account_bucket_key("ql361", "h14", "u14")
        await quota.acquire(key, rate=2.0)
        await quota.consume_daily(key, limit=5)
        await quota.on_rate_limited(key, ceiling=2.0)

        snapshot = await quota.snapshot(key)
        self.assertEqual(snapshot["bucketKey"], key)
        self.assertEqual(snapshot["dailyUsed"], 1)
        self.assertAlmostEqual(snapshot["ceiling"], 2.0, places=6)
        self.assertAlmostEqual(snapshot["aimdRate"], 1.6, places=6)   # 2.0 * 0.8
        self.assertIsNotNone(snapshot["tokens"])

    async def test_snapshot_survives_broken_db_path(self) -> None:
        """
        DB 开关打开但库不可达时，snapshot 也必须返回结果（只是 dbAvailable=False）。
        这里不真的去连库：把 SYNC_QUOTA_DB_ENABLED 打开会尝试连接 localhost，
        在没装 PG 的机器上要等连接超时 —— 所以用打桩让 get_session_factory 抛异常，
        既验证了降级路径，也不引入对环境的依赖。
        """
        import sys
        import types

        fake_db = types.ModuleType("core.db")

        def _boom():
            raise RuntimeError("模拟数据库不可用")

        fake_db.get_session_factory = _boom  # type: ignore[attr-defined]
        saved = sys.modules.get("core.db")
        sys.modules["core.db"] = fake_db
        os.environ["SYNC_QUOTA_DB_ENABLED"] = "1"
        try:
            snapshot = await quota.snapshot("any-key")
            self.assertFalse(snapshot["dbAvailable"])
            self.assertEqual(snapshot["bucketKey"], "any-key")
            # 令牌扣减同样必须降级到本地桶而不是抛异常（不抛就说明没让"库挂了"中断同步）。
            # ⚠️ 不断言 waited：降级是**每轮循环重新试 DB**的（不记忆失败），所以次次都会
            #    先撞一次 DB 失败再落到本地桶；因为 jitter 会越过 max_wait 一点点，
            #    这里只要求"最终拿到令牌、且总等待在一个量级内"。
            waited = await quota.acquire("any-key", rate=1.0, max_wait_seconds=1.0)
            self.assertGreaterEqual(waited, 0.0)
            self.assertLess(waited, 1.5)
        finally:
            os.environ["SYNC_QUOTA_DB_ENABLED"] = "0"
            if saved is not None:
                sys.modules["core.db"] = saved
            else:
                sys.modules.pop("core.db", None)


class ResetLocalStateTest(LocalQuotaTestBase):
    """reset_local_state 必须把桶、预算、AIMD 一起清掉（否则用例之间会互相污染）"""

    async def test_reset_clears_all_local_state(self) -> None:
        key = quota.account_bucket_key("ql361", "h15", "u15")
        await quota.acquire(key, rate=1.0)
        await quota.consume_daily(key, limit=5)
        await quota.on_rate_limited(key, ceiling=4.0)

        quota.reset_local_state()

        snapshot = await quota.snapshot(key)
        self.assertIsNone(snapshot["tokens"])
        self.assertEqual(snapshot["dailyUsed"], 0)
        self.assertEqual(snapshot["ceiling"], 0.0)
        # 清空后首个请求仍应是满桶
        self.assertEqual(await quota.acquire(key, rate=1.0), 0.0)


if __name__ == "__main__":
    unittest.main()
