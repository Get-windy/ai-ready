"""流量整形（core/pacing.py）单测。

只跑 stdlib unittest，不碰网络/DB：
- 所有 sleep 都 monkeypatch 掉，测试不会真的等（否则第 200 次休息要等 5~20s）；
- 环境变量逐用例设置并在 tearDown 里恢复原值；
- 每个用例开始 reset_for_tests()，清掉并发上限/计数/告警去重表。
"""
from __future__ import annotations

import asyncio
import os
import unittest
from typing import List

from core import pacing

_ENV_KEYS = (
    pacing.PROFILE_ENV,
    pacing.ENABLED_ENV,
    pacing.MICRO_JITTER_ENV,
    pacing.BURST_EVERY_ENV,
    pacing.BURST_PAUSE_MIN_ENV,
    pacing.BURST_PAUSE_MAX_ENV,
    pacing.PAGE_FACTOR_MIN_ENV,
    pacing.PAGE_FACTOR_MAX_ENV,
    pacing.DETAIL_CONCURRENCY_ENV,
)


class _EnvMixin(unittest.TestCase):
    """环境变量隔离：每个用例前记录、用例后恢复。"""

    def setUp(self) -> None:
        self._saved = {k: os.environ.get(k) for k in _ENV_KEYS}
        for key in _ENV_KEYS:
            os.environ.pop(key, None)
        pacing.reset_for_tests()

    def tearDown(self) -> None:
        for key, value in self._saved.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        pacing.reset_for_tests()


class _RecordingSleep:
    """替换 asyncio.sleep：记录每次睡眠时长，立即返回。"""

    def __init__(self) -> None:
        self.calls: List[float] = []
        self._original = asyncio.sleep

    def __call__(self, delay: float = 0, *args, **kwargs):  # noqa: ANN001
        self.calls.append(delay)

        async def _noop() -> None:
            return None

        return _noop()

    def __enter__(self) -> "_RecordingSleep":
        asyncio.sleep = self  # type: ignore[assignment]
        return self

    def __exit__(self, *exc) -> None:  # noqa: ANN002
        asyncio.sleep = self._original  # type: ignore[assignment]
        return None


class ProfileResolutionTest(_EnvMixin):
    """档位与环境开关的解析口径。"""

    def test_default_profile_is_conservative(self) -> None:
        self.assertEqual(pacing.profile(), "conservative")
        self.assertTrue(pacing.enabled())

    def test_profile_case_and_space_insensitive(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "  Fast "
        self.assertEqual(pacing.profile(), "fast")

    def test_illegal_profile_falls_back(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "turbo"
        self.assertEqual(pacing.profile(), "conservative")
        # 档位参数也应跟着回落（fast 才有的值不能被用到）
        cfg = pacing._settings()
        self.assertEqual(cfg["burst_every"], 200)
        self.assertEqual(cfg["detail_concurrency_max"], 6)

    def test_blank_profile_uses_default_silently(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "   "
        self.assertEqual(pacing.profile(), "conservative")

    def test_enabled_flag_values(self) -> None:
        for raw, expect in (("1", True), ("0", False), ("false", False),
                            ("Off", False), ("no", False), ("yes", True), ("", True)):
            with self.subTest(value=raw):
                os.environ[pacing.ENABLED_ENV] = raw
                self.assertIs(pacing.enabled(), expect)


class OverrideTest(_EnvMixin):
    """环境变量覆盖 / 非法值回落。"""

    def test_overrides_apply(self) -> None:
        os.environ[pacing.MICRO_JITTER_ENV] = "10"
        os.environ[pacing.BURST_EVERY_ENV] = "5"
        os.environ[pacing.BURST_PAUSE_MIN_ENV] = "0.1"
        os.environ[pacing.BURST_PAUSE_MAX_ENV] = "0.2"
        os.environ[pacing.PAGE_FACTOR_MIN_ENV] = "1.0"
        os.environ[pacing.PAGE_FACTOR_MAX_ENV] = "1.0"
        os.environ[pacing.DETAIL_CONCURRENCY_ENV] = "3"
        cfg = pacing._settings()
        self.assertEqual(cfg["micro_jitter_ms_max"], 10.0)
        self.assertEqual(cfg["burst_every"], 5)
        self.assertEqual(cfg["detail_concurrency_max"], 3)

    def test_illegal_override_falls_back_to_profile_default(self) -> None:
        os.environ[pacing.BURST_EVERY_ENV] = "abc"
        os.environ[pacing.MICRO_JITTER_ENV] = "-5"
        os.environ[pacing.PAGE_FACTOR_MIN_ENV] = "nan"
        cfg = pacing._settings()
        self.assertEqual(cfg["burst_every"], 200)
        self.assertEqual(cfg["micro_jitter_ms_max"], 300.0)
        self.assertEqual(cfg["page_factor_min"], 0.8)

    def test_env_read_at_call_time(self) -> None:
        """env 是每次调用时读的，改了就立刻生效（不需要重新 import）。"""
        self.assertEqual(pacing.profile(), "conservative")
        os.environ[pacing.PROFILE_ENV] = "balanced"
        self.assertEqual(pacing.profile(), "balanced")

    def test_inverted_range_is_swapped(self) -> None:
        os.environ[pacing.PAGE_FACTOR_MIN_ENV] = "1.6"
        os.environ[pacing.PAGE_FACTOR_MAX_ENV] = "0.8"
        cfg = pacing._settings()
        self.assertEqual((cfg["page_factor_min"], cfg["page_factor_max"]), (0.8, 1.6))


class DisabledPassthroughTest(_EnvMixin, unittest.IsolatedAsyncioTestCase):
    """SYNC_PACING_ENABLED=0 时全部直通。"""

    def setUp(self) -> None:
        super().setUp()
        os.environ[pacing.ENABLED_ENV] = "0"

    async def test_page_delay_returns_base(self) -> None:
        self.assertEqual(pacing.page_delay(1.5), 1.5)
        self.assertEqual(pacing.page_delay(0), 0.0)

    async def test_before_request_does_not_sleep(self) -> None:
        with _RecordingSleep() as sleeper:
            for _ in range(3):
                await pacing.before_request()
        self.assertEqual(sleeper.calls, [])
        self.assertEqual(pacing.snapshot()["burst_count"], 0)

    async def test_detail_concurrency_returns_default(self) -> None:
        self.assertEqual(pacing.detail_concurrency(9), 9)
        # 关掉时 on_* 不修改任何状态
        pacing.on_rate_limited()
        pacing.on_success()
        self.assertEqual(pacing.detail_concurrency(9), 9)


class PageDelayTest(_EnvMixin):
    """page_delay 的倍数区间与边界。"""

    def test_zero_and_negative_return_zero(self) -> None:
        self.assertEqual(pacing.page_delay(0), 0.0)
        self.assertEqual(pacing.page_delay(-1), 0.0)
        # 关掉之后 base<=0 依然是 0，而不是 base 本身（-1 不能变成负延迟）
        os.environ[pacing.ENABLED_ENV] = "0"
        self.assertEqual(pacing.page_delay(-1), 0.0)

    def test_delay_within_factor_band(self) -> None:
        cases = (
            ("conservative", 0.8, 1.6),
            ("balanced", 0.9, 1.3),
            ("fast", 1.0, 1.2),
        )
        for name, lo, hi in cases:
            os.environ[pacing.PROFILE_ENV] = name
            base = 2.0
            for _ in range(200):
                delay = pacing.page_delay(base)
                self.assertGreaterEqual(delay, base * lo)
                self.assertLessEqual(delay, base * hi)

    def test_delay_honours_override_band(self) -> None:
        os.environ[pacing.PAGE_FACTOR_MIN_ENV] = "1.5"
        os.environ[pacing.PAGE_FACTOR_MAX_ENV] = "1.5"
        self.assertAlmostEqual(pacing.page_delay(4.0), 6.0)


class BeforeRequestTest(_EnvMixin, unittest.IsolatedAsyncioTestCase):
    """before_request：微抖动 + 第 N 次突发休息。"""

    async def test_first_request_only_micro_jitter(self) -> None:
        os.environ[pacing.BURST_EVERY_ENV] = "3"
        os.environ[pacing.MICRO_JITTER_ENV] = "300"
        with _RecordingSleep() as sleeper:
            await pacing.before_request()
        self.assertEqual(len(sleeper.calls), 1)
        # 微抖动是毫秒换算成秒的
        self.assertGreaterEqual(sleeper.calls[0], 0.0)
        self.assertLessEqual(sleeper.calls[0], 0.3)

    async def test_burst_pause_on_nth_request(self) -> None:
        os.environ[pacing.BURST_EVERY_ENV] = "3"
        os.environ[pacing.MICRO_JITTER_ENV] = "0"
        os.environ[pacing.BURST_PAUSE_MIN_ENV] = "2"
        os.environ[pacing.BURST_PAUSE_MAX_ENV] = "2"
        with _RecordingSleep() as sleeper:
            for _ in range(7):
                await pacing.before_request()
        # 每次请求 1 次微抖动；第 3、6 次额外一次休息 → 7 + 2 = 9
        self.assertEqual(len(sleeper.calls), 9)
        micro = 0.0
        self.assertEqual(sleeper.calls.count(micro), 7)
        self.assertEqual(sleeper.calls.count(2.0), 2)

    async def test_default_200th_request_pauses(self) -> None:
        # 微抖动固定为 0 才能用「微抖动次数」来数请求次数；休息固定 5s 便于识别
        os.environ[pacing.MICRO_JITTER_ENV] = "0"
        os.environ[pacing.BURST_PAUSE_MIN_ENV] = "5"
        os.environ[pacing.BURST_PAUSE_MAX_ENV] = "5"
        with _RecordingSleep() as sleeper:
            for _ in range(199):
                await pacing.before_request()
            # 前 199 次各 1 次微抖动，且没有任何休息
            self.assertEqual(len(sleeper.calls), 199)
            self.assertNotIn(5.0, sleeper.calls)
            await pacing.before_request()             # 第 200 次
        # 第 200 次 = 微抖动 + 休息
        self.assertEqual(len(sleeper.calls), 201)
        self.assertEqual(sleeper.calls.count(5.0), 1)
        self.assertEqual(sleeper.calls[-1], 5.0)
        self.assertEqual(pacing.snapshot()["burst_count"], 200)

    def test_burst_count_monotonic_after_reset(self) -> None:
        async def _run() -> int:
            with _RecordingSleep():
                for _ in range(4):
                    await pacing.before_request()
            return pacing.snapshot()["burst_count"]

        self.assertEqual(asyncio.run(_run()), 4)
        pacing.reset_for_tests()
        self.assertEqual(pacing.snapshot()["burst_count"], 0)


class ConcurrencyTest(_EnvMixin):
    """详情并发的自适应退让/恢复。"""

    def test_initial_limit_is_min_of_default_and_profile_max(self) -> None:
        pace = pacing.detail_concurrency(100)
        self.assertEqual(pace, 6)  # conservative 上限 6
        pacing.reset_for_tests()
        os.environ[pacing.PROFILE_ENV] = "fast"
        self.assertEqual(pacing.detail_concurrency(5), 5)
        pacing.reset_for_tests()
        self.assertEqual(pacing.detail_concurrency(10), 10)

    def test_env_override_respected(self) -> None:
        os.environ[pacing.DETAIL_CONCURRENCY_ENV] = "3"
        self.assertEqual(pacing.detail_concurrency(10), 3)

    def test_rate_limited_halves_then_floors_at_two(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "fast"  # 上限 12
        self.assertEqual(pacing.detail_concurrency(12), 12)
        seen = []
        for _ in range(6):
            pacing.on_rate_limited()
            seen.append(pacing.detail_concurrency(12))
        self.assertEqual(seen, [6, 3, 2, 2, 2, 2])

    def test_success_streak_restores_gradually(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "fast"
        self.assertEqual(pacing.detail_concurrency(12), 12)
        pacing.on_rate_limited()
        pacing.on_rate_limited()  # 12 -> 6 -> 3
        self.assertEqual(pacing.detail_concurrency(12), 3)

        # 每 20 次成功恢复 1 个
        for _ in range(19):
            pacing.on_success()
        self.assertEqual(pacing.detail_concurrency(12), 3)
        self.assertEqual(pacing.snapshot()["success_streak"], 19)
        pacing.on_success()
        self.assertEqual(pacing.detail_concurrency(12), 4)
        self.assertEqual(pacing.snapshot()["success_streak"], 0)

        # 一直成功也不会超过档位上限
        for _ in range(20 * 20):
            pacing.on_success()
        self.assertEqual(pacing.detail_concurrency(12), 12)

    def test_rate_limited_resets_success_streak(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "fast"
        pacing.detail_concurrency(12)
        pacing.on_rate_limited()
        for _ in range(10):
            pacing.on_success()
        self.assertEqual(pacing.snapshot()["success_streak"], 10)
        pacing.on_rate_limited()
        self.assertEqual(pacing.snapshot()["success_streak"], 0)

    def test_success_without_init_uses_profile_max(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "balanced"
        pacing.on_success()
        self.assertEqual(pacing.detail_concurrency(8), 8)
        self.assertEqual(pacing.snapshot()["success_streak"], 0)


class SnapshotTest(_EnvMixin):
    """snapshot 的字段与「绝不抛」承诺。"""

    def test_snapshot_shape(self) -> None:
        snap = pacing.snapshot()
        self.assertEqual(
            set(snap), {"profile", "enabled", "concurrency_limit", "burst_count", "success_streak"}
        )
        self.assertEqual(snap["profile"], "conservative")
        self.assertTrue(snap["enabled"])
        self.assertEqual(snap["burst_count"], 0)

    def test_snapshot_never_raises(self) -> None:
        from unittest import mock

        with mock.patch.object(pacing, "_settings", side_effect=RuntimeError("boom")):
            snap = pacing.snapshot()
        self.assertIsInstance(snap, dict)
        self.assertIn("error", snap)
        self.assertFalse(snap["enabled"])

    def test_snapshot_never_raises_on_weird_env(self) -> None:
        os.environ[pacing.PROFILE_ENV] = "???"
        os.environ[pacing.BURST_EVERY_ENV] = "inf"
        os.environ[pacing.PAGE_FACTOR_MAX_ENV] = "0"
        snap = pacing.snapshot()
        self.assertEqual(snap["profile"], "conservative")


if __name__ == "__main__":
    unittest.main()
