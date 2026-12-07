"""cron 抖动单测（stdlib unittest，不依赖真实调度器/DB）。

导入整个 scheduler 模块会连带 import db/orchestrator，
因此这里用 AST 从 scheduler.py 里只取出 `cron_jitter_seconds` 这一个纯函数来跑 ——
它只依赖 `os` + `logger`，逻辑与线上逐字相同（同一份源码），不另写副本。
"""
from __future__ import annotations

import ast
import os
import random
import unittest
from pathlib import Path

import loguru

_SCHEDULER_PATH = Path(__file__).resolve().parent.parent / "scheduler.py"
_ENV = "SYNC_CRON_JITTER_SECONDS"


def _load_jitter_funcs() -> dict:
    """从 scheduler.py 源码里抽取抖动相关定义（常量 + cron_jitter_seconds）。"""
    source = _SCHEDULER_PATH.read_text(encoding="utf-8")
    tree = ast.parse(source)
    wanted: list = []
    for node in tree.body:
        if isinstance(node, ast.Assign):
            names = [t.id for t in node.targets if isinstance(t, ast.Name)]
            if any(n in ("CRON_JITTER_ENV", "DEFAULT_CRON_JITTER_SECONDS",
                         "MAX_CRON_JITTER_SECONDS") for n in names):
                wanted.append(node)
        elif isinstance(node, ast.FunctionDef) and node.name == "cron_jitter_seconds":
            wanted.append(node)
    assert len(wanted) == 4, f"scheduler.py 里没有找到完整的抖动定义：{[getattr(n, 'name', n) for n in wanted]}"
    module = ast.Module(body=wanted, type_ignores=[])
    ast.fix_missing_locations(module)
    namespace: dict = {"os": os, "logger": loguru.logger}
    exec(compile(module, str(_SCHEDULER_PATH), "exec"), namespace)  # noqa: S102
    return namespace


_NS = _load_jitter_funcs()
cron_jitter_seconds = _NS["cron_jitter_seconds"]
DEFAULT = _NS["DEFAULT_CRON_JITTER_SECONDS"]
MAX = _NS["MAX_CRON_JITTER_SECONDS"]


class CronJitterTest(unittest.TestCase):
    """SYNC_CRON_JITTER_SECONDS 的读取口径。"""

    def setUp(self) -> None:
        self._saved = os.environ.get(_ENV)

    def tearDown(self) -> None:
        if self._saved is None:
            os.environ.pop(_ENV, None)
        else:
            os.environ[_ENV] = self._saved

    def _set(self, value: str | None) -> None:
        if value is None:
            os.environ.pop(_ENV, None)
        else:
            os.environ[_ENV] = value

    def test_default_when_unset(self) -> None:
        self._set(None)
        self.assertEqual(cron_jitter_seconds(), 180.0)
        self.assertEqual(cron_jitter_seconds(), DEFAULT)

    def test_empty_string_uses_default(self) -> None:
        self._set("   ")
        self.assertEqual(cron_jitter_seconds(), DEFAULT)

    def test_zero_disables_jitter(self) -> None:
        self._set("0")
        self.assertEqual(cron_jitter_seconds(), 0.0)

    def test_negative_disables_jitter(self) -> None:
        self._set("-30")
        self.assertEqual(cron_jitter_seconds(), 0.0)

    def test_invalid_returns_zero(self) -> None:
        for bad in ("abc", "12s", "1,2", "nan", "inf"):
            with self.subTest(value=bad):
                self._set(bad)
                value = cron_jitter_seconds()
                # nan/inf 都不可用于 random.uniform；nan → 0（nan <= 0 为 False，
                # 故显式判 value != value），inf 被截断到上限。
                if bad == "inf":
                    self.assertEqual(value, MAX)
                else:
                    self.assertEqual(value, 0.0)

    def test_normal_value_in_range(self) -> None:
        for raw, expect in (("90", 90.0), (" 45.5 ", 45.5), ("180", 180.0), ("600", 600.0)):
            with self.subTest(value=raw):
                self._set(raw)
                value = cron_jitter_seconds()
                self.assertAlmostEqual(value, expect)
                self.assertGreaterEqual(value, 0.0)
                self.assertLessEqual(value, MAX)

    def test_upper_bound_clamped(self) -> None:
        self._set("99999")
        self.assertEqual(cron_jitter_seconds(), MAX)
        self.assertLessEqual(cron_jitter_seconds(), 600.0)

    def test_delay_within_jitter(self) -> None:
        """random.uniform(0, jitter) 必然落在 [0, jitter]，多租户因此被摊开。"""
        self._set("120")
        jitter = cron_jitter_seconds()
        for _ in range(200):
            delay = random.uniform(0, jitter)
            self.assertGreaterEqual(delay, 0.0)
            self.assertLessEqual(delay, jitter)


class SchedulerJitterCallSiteTest(unittest.TestCase):
    """_run_config 里的抖动必须位于 _running.add 之后、「定时同步开始」日志之前。"""

    def test_jitter_placed_between_running_add_and_start_log(self) -> None:
        source = _SCHEDULER_PATH.read_text(encoding="utf-8")
        add_idx = source.index("self._running.add(config_id)")
        jitter_idx = source.index(
            "jitter_seconds = cron_jitter_seconds() if jitter else 0.0", add_idx
        )
        log_idx = source.index("=== 定时同步开始", jitter_idx)
        self.assertLess(add_idx, jitter_idx)
        self.assertLess(jitter_idx, log_idx)
        # 抖动用 asyncio.sleep，且不吞掉 CancelledError 之外的异常
        self.assertIn("await asyncio.sleep(delay)", source[jitter_idx:log_idx])

    def test_run_config_accepts_jitter_flag(self) -> None:
        """cron 触发要抖动，分时 tick 必须能显式关掉（否则 30s 节奏会被拖成 3 分钟）。"""
        source = _SCHEDULER_PATH.read_text(encoding="utf-8")
        self.assertIn(
            "async def _run_config(self, config_id: int, sync_type: str, jitter: bool = True)",
            source,
        )
        self.assertIn(
            'await self._run_config(config_id, "incremental", jitter=False)',
            source,
        )


if __name__ == "__main__":
    unittest.main()
