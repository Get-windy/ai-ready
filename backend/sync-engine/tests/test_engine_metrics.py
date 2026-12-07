"""进程内指标注册表单测（stdlib unittest）。"""
from __future__ import annotations

import re
import threading
import unittest

from core import engine_metrics as metrics

_SAMPLE_RE = re.compile(r"^(?P<name>[a-zA-Z_:][a-zA-Z0-9_:]*)(\{(?P<labels>[^}]*)\})?\s+(?P<value>\S+)$")


class EngineMetricsTest(unittest.TestCase):
    def setUp(self) -> None:
        metrics.reset()

    def tearDown(self) -> None:
        metrics.reset()

    # ── 累加 / 覆盖 ───────────────────────────────────────────────
    def test_increment_accumulates(self) -> None:
        metrics.increment("sync_login_total")
        metrics.increment("sync_login_total")
        metrics.increment("sync_login_total", 3)
        series = metrics.snapshot()["series"]
        self.assertEqual(len(series), 1)
        self.assertEqual(series[0]["name"], "sync_login_total")
        self.assertEqual(series[0]["value"], 5.0)
        self.assertEqual(series[0]["type"], "counter")

    def test_set_gauge_overwrites(self) -> None:
        metrics.set_gauge("sync_running_jobs", 3)
        metrics.set_gauge("sync_running_jobs", 1)
        series = metrics.snapshot()["series"]
        self.assertEqual(len(series), 1)
        self.assertEqual(series[0]["value"], 1.0)
        self.assertEqual(series[0]["type"], "gauge")

    def test_increment_on_gauge_adds(self) -> None:
        metrics.set_gauge("sync_active_tenants", 2)
        metrics.increment("sync_active_tenants", -1)
        self.assertEqual(metrics.snapshot()["series"][0]["value"], 1.0)

    def test_set_gauge_ignores_bad_value(self) -> None:
        metrics.set_gauge("sync_x", "not-a-number")     # type: ignore[arg-type]
        self.assertEqual(metrics.snapshot()["series"], [])

    # ── 标签 ──────────────────────────────────────────────────────
    def test_labels_distinguish_series(self) -> None:
        metrics.increment("sync_records_total", 2, {"tenant": "1"})
        metrics.increment("sync_records_total", 5, {"tenant": "2"})
        metrics.increment("sync_records_total", 1, {"tenant": "1"})
        series = metrics.snapshot()["series"]
        self.assertEqual(len(series), 2)
        by_tenant = {s["labels"]["tenant"]: s["value"] for s in series}
        self.assertEqual(by_tenant, {"1": 3.0, "2": 5.0})

    def test_label_order_does_not_split_series(self) -> None:
        metrics.increment("sync_x_total", 1, {"a": "1", "b": "2"})
        metrics.increment("sync_x_total", 1, {"b": "2", "a": "1"})
        series = metrics.snapshot()["series"]
        self.assertEqual(len(series), 1)
        self.assertEqual(series[0]["value"], 2.0)

    def test_reset_clears_everything(self) -> None:
        metrics.increment("sync_a_total", 1, {"k": "v"})
        metrics.set_gauge("sync_b", 9)
        self.assertEqual(len(metrics.snapshot()["series"]), 2)
        metrics.reset()
        self.assertEqual(metrics.snapshot()["series"], [])
        self.assertEqual(metrics.render_prometheus(), "")

    # ── Prometheus 渲染 ───────────────────────────────────────────
    def test_render_contains_help_type_and_samples(self) -> None:
        metrics.increment("sync_login_total", 4)
        metrics.set_gauge("sync_running_jobs", 2.5)
        text = metrics.render_prometheus()
        self.assertIn("# HELP sync_login_total ", text)
        self.assertIn("# TYPE sync_login_total counter", text)
        self.assertIn("# TYPE sync_running_jobs gauge", text)
        self.assertIn("sync_login_total 4", text)
        self.assertIn("sync_running_jobs 2.5", text)
        self.assertTrue(text.endswith("\n"))

    def test_render_samples_are_parseable(self) -> None:
        metrics.increment("sync_jobs_total", 2, {"tenant": "7", "type": "cron"})
        metrics.set_gauge("sync_pending_dead_letters", 3)
        samples = []
        for line in metrics.render_prometheus().splitlines():
            if not line or line.startswith("#"):
                continue
            m = _SAMPLE_RE.match(line)
            self.assertIsNotNone(m, f"无法解析的样本行: {line!r}")
            samples.append(m.group("name"))
        self.assertEqual(sorted(samples), ["sync_jobs_total", "sync_pending_dead_letters"])
        self.assertIn('sync_jobs_total{tenant="7",type="cron"} 2', metrics.render_prometheus())

    def test_render_special_chars_escaped(self) -> None:
        metrics.increment("sync_x_total", 1, {"path": 'a\\b"c\nd'})
        text = metrics.render_prometheus()
        line = [ln for ln in text.splitlines() if ln.startswith("sync_x_total{")][0]
        self.assertIn('path="a\\\\b\\"c\\nd"', line)
        # 转义后仍是一行：标签里的换行不能把样本行拆断
        self.assertEqual(len([ln for ln in text.splitlines() if ln.startswith("sync_x_total{")]), 1)

    def test_render_help_newline_escaped(self) -> None:
        metrics.describe("sync_y_total", "第一行\n第二行")
        metrics.increment("sync_y_total")
        text = metrics.render_prometheus()
        help_lines = [ln for ln in text.splitlines() if ln.startswith("# HELP")]
        self.assertEqual(len(help_lines), 1)
        self.assertIn("\\n", help_lines[0])

    def test_render_non_finite_values(self) -> None:
        metrics.set_gauge("sync_pos_inf", float("inf"))
        metrics.set_gauge("sync_neg_inf", float("-inf"))
        text = metrics.render_prometheus()
        self.assertIn("sync_pos_inf +Inf", text)
        self.assertIn("sync_neg_inf -Inf", text)

    def test_empty_name_ignored(self) -> None:
        metrics.increment("")
        metrics.set_gauge("", 1)
        self.assertEqual(metrics.snapshot()["series"], [])

    # ── 线程安全 ──────────────────────────────────────────────────
    def test_concurrent_increment_is_consistent(self) -> None:
        def worker() -> None:
            for _ in range(500):
                metrics.increment("sync_threads_total")

        threads = [threading.Thread(target=worker) for _ in range(8)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(metrics.snapshot()["series"][0]["value"], 4000.0)


if __name__ == "__main__":
    unittest.main()
