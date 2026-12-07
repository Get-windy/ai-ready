"""
风控挑战识别 + 全局 kill switch 的单测（stdlib unittest，不依赖真实 DB）

测试口径
--------
* `SYNC_GUARD_DB_ENABLED=0`：**绝不碰数据库**。生产里落库是为了多副本共享，
  但单测去连库既慢又不可靠（CI 没有 PG）；DB 那一路的正确性靠
  `init_schema()` / `_db_upsert()` 自身的「失败只 warning」兜住。
* `SYNC_GUARD_STATE_FILE` 指到临时目录：状态文件绝不能写到仓库的 runtime/ 下。
* 每个用例 setUp 都 `reset_local_state()` + 清环境变量，用例之间互不污染。

这里守住的是三条**不能破的底线**：
  1. 真风控（567 + EdgeOne HTML、网页验证码）必须命中，宁可误停；
  2. 普通业务错误（参数错误/单据不存在/权限不足）和 429 限流**绝不能**命中；
  3. 一旦 trip，`ensure_clear()` 必须抛；只有 reset 才能放行。
"""
from __future__ import annotations

import json
import os
import tempfile
import unittest
from pathlib import Path

from core import risk_guard as rg


class RiskClassifyHttpTest(unittest.TestCase):
    """classify_http_response：WAF 拦截与挑战页识别"""

    def test_567_edgeone_html_hit(self):
        """生产实况：源站返回 HTTP 567 + EdgeOne 拦截页（见 ql361/auth.py 的识别文案）"""
        body = (
            "<!DOCTYPE html><html><head><title>Restricted Access</title></head>"
            "<body>由于安全策略限制，您的访问被拒绝。Tencent EdgeOne</body></html>"
        )
        hit, reason = rg.classify_http_response(567, "text/html; charset=utf-8", body)
        self.assertTrue(hit)
        # reason 要能定位「是 WAF 拦的」还是「要过验证码」—— 运维处置方向不同
        self.assertIn("WAF/安全策略", reason)
        self.assertIn("567", reason)

    def test_plain_json_400_not_hit(self):
        """普通业务 400（JSON）：绝不能触发停机，否则每天都会误停"""
        body = '{"type":"error","msg":"参数错误：billtype 不合法"}'
        self.assertEqual(rg.classify_http_response(400, "application/json", body), (False, ""))

    def test_429_never_hit(self):
        """429 限流有独立的令牌桶/退避在管，不算风控挑战（哪怕正文是挑战页）"""
        body = "<html><body>请求过于频繁，请稍后再试</body></html>"
        self.assertEqual(rg.classify_http_response(429, "text/html", body), (False, ""))

    def test_403_html_without_keyword_hit(self):
        """403 + 网页 = 被拦住；哪怕正文没命中关键词也算（宁可误停）"""
        hit, reason = rg.classify_http_response(
            403, "text/html", "<html><body>Forbidden</body></html>"
        )
        self.assertTrue(hit)
        self.assertIn("403", reason)

    def test_403_plain_text_without_evidence_not_hit(self):
        """403 但既不是网页也没关键词：不触发（普通权限拒绝由业务错误自己报）"""
        self.assertEqual(rg.classify_http_response(403, "text/plain", "no permission"), (False, ""))

    def test_body_keyword_without_html_status_hit(self):
        """WAF 有时回 text/plain，正文关键词是唯一证据 —— 也要停"""
        hit, reason = rg.classify_http_response(
            405, "text/plain; charset=utf-8", "Request blocked by EdgeOne WAF"
        )
        self.assertTrue(hit)
        self.assertIn("405", reason)

    def test_garbage_input_never_raises(self):
        """识别器在请求链路上被每条响应调用：脏输入只能返回 False，不能抛"""
        self.assertEqual(rg.classify_http_response(None, None, None), (False, ""))  # type: ignore[arg-type]
        self.assertEqual(rg.classify_http_response("abc", "", ""), (False, ""))     # type: ignore[arg-type]


class RiskClassifyHttp2xxTest(unittest.TestCase):
    """classify_http_response：2xx 却回了网页（中间设备接管）"""

    def test_2xx_html_captcha_hit(self):
        """API 本该回 JSON，回了 HTML 验证码页 —— 源站把我们交给挑战页了"""
        body = "<html><head><title>安全验证</title></head><body>请输入验证码</body></html>"
        hit, reason = rg.classify_http_response(200, "text/html; charset=UTF-8", body)
        self.assertTrue(hit)
        self.assertIn("验证码", reason)

    def test_2xx_json_normal_data_not_hit(self):
        """正常业务响应：绝不动"""
        body = '{"type":"ok","data":{"datasource":[{"id":1}],"rowcount":1}}'
        self.assertEqual(rg.classify_http_response(200, "application/json", body), (False, ""))

    def test_2xx_html_without_keyword_not_hit(self):
        """2xx 回了网页但没有挑战关键词（可能就是个帮助页）：不因此停整个引擎"""
        self.assertEqual(
            rg.classify_http_response(200, "text/html", "<html><body>Welcome</body></html>"),
            (False, ""),
        )

    def test_2xx_plain_text_keyword_not_hit(self):
        """2xx 纯文本含「验证码」也不停：2xx 的判定必须同时满足「网页 + 关键词」"""
        self.assertEqual(
            rg.classify_http_response(200, "text/plain", "验证码已发送"), (False, ""),
        )


class RiskClassifyBusinessErrorTest(unittest.TestCase):
    """classify_business_error：只认明确的风控短语"""

    def test_risk_phrases_hit(self):
        for msg, expect in (
            ("请先完成验证码", "验证码"),
            ("账号异常，请联系管理员", "账号异常"),
            ("访问受限", "受限"),
            ("系统检测到风控规则拦截", "风控"),
        ):
            with self.subTest(msg=msg):
                hit, reason = rg.classify_business_error(msg)
                self.assertTrue(hit, msg)
                self.assertIn(expect if expect in reason else msg[:2], reason + msg)

    def test_plain_business_errors_not_hit(self):
        """这三类是同步里天天出现的业务错误，命中一次就是整引擎停摆"""
        for msg in ("参数错误", "单据不存在", "权限不足", "", None, "billtype 不合法"):
            with self.subTest(msg=msg):
                self.assertEqual(rg.classify_business_error(msg), (False, ""))

    def test_rate_limit_phrases_not_kill_switch(self):
        """
        纯限流短语**不能**触发 kill switch：429/退避由 quota + Retry-After + 熔断处理。
        把它们误判成「封号」会让一次正常突发把整个引擎停到人工复位。
        """
        for msg in ("操作过于频繁，请稍后再试", "请求过于频繁", "too many requests", "rate limit"):
            with self.subTest(msg=msg):
                self.assertEqual(rg.classify_business_error(msg), (False, ""))


class RiskKillSwitchTest(unittest.IsolatedAsyncioTestCase):
    """kill switch：trip / ensure_clear / reset / snapshot"""

    def setUp(self) -> None:
        # 临时目录做状态文件；DB 全关（单测绝不连库）
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self._old_env = {
            k: os.environ.get(k)
            for k in (
                "SYNC_GUARD_STATE_FILE",
                "SYNC_GUARD_DB_ENABLED",
                "SYNC_GUARD_POLL_SECONDS",
                "SYNC_RISK_GUARD_COOLDOWN_SECONDS",
            )
        }
        self._state_file = Path(self._tmp.name) / "risk_guard.json"
        os.environ["SYNC_GUARD_STATE_FILE"] = str(self._state_file)
        os.environ["SYNC_GUARD_DB_ENABLED"] = "0"
        os.environ["SYNC_GUARD_POLL_SECONDS"] = "5"
        os.environ.pop("SYNC_RISK_GUARD_COOLDOWN_SECONDS", None)
        rg.reset_local_state()
        self.addCleanup(self._restore_env)
        self.addCleanup(rg.reset_local_state)

    def _restore_env(self) -> None:
        for key, value in self._old_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    async def test_trip_blocks_and_reset_releases(self):
        # 未触发：闸门放行（DB 关闭，ensure_clear 只做本地判断）
        await rg.ensure_clear()

        await rg.trip("global", "WAF/安全策略（HTTP 567 / text/html）", "EdgeOne 拦截页")
        with self.assertRaises(rg.RiskControlError) as ctx:
            await rg.ensure_clear()
        # 异常要带够信息，上层才能把「风控停机、需人工复位」如实告诉用户
        self.assertEqual(ctx.exception.key, "global")
        self.assertIn("567", ctx.exception.reason)
        self.assertIn("人工复位", str(ctx.exception))

        # 冷却默认 0：再调多少次都不能自愈
        with self.assertRaises(rg.RiskControlError):
            await rg.ensure_clear()

        was = await rg.reset("global", actor="ops@test")
        self.assertTrue(was, "reset 应返回「复位前是停机状态」")
        await rg.ensure_clear()                       # 复位后放行

        # 再复位一次：本来就没停，返回 False（不算错误）
        self.assertFalse(await rg.reset("global", actor="ops@test"))

    async def test_trip_is_idempotent(self):
        await rg.trip("global", "验证码/人机验证", "第一次")
        first = await rg.snapshot()
        first_at = first["trippedAt"]

        await rg.trip("global", "验证码/人机验证", "第二次")
        second = await rg.snapshot()
        self.assertTrue(second["tripped"])
        # 重复 trip 保留**最初**的触发时间：那才是「什么时候开始停的」
        self.assertEqual(first_at, second["trippedAt"])

        # 状态文件里只有一份记录，且不含任何凭据类字段
        data = json.loads(self._state_file.read_text(encoding="utf-8"))
        self.assertEqual(list(data["keys"]), ["global"])
        raw = self._state_file.read_text(encoding="utf-8").lower()
        for forbidden in ("password", "token", "口令", "secret"):
            self.assertNotIn(forbidden, raw)

    async def test_snapshot_never_raises_and_reports_flag(self):
        snap = await rg.snapshot()
        self.assertEqual(snap["key"], "global")
        self.assertFalse(snap["tripped"])
        self.assertIn("local", snap)
        self.assertIn("dbAvailable", snap)

        await rg.trip("global", "风控拦截", "")
        snap = await rg.snapshot()
        self.assertTrue(snap["tripped"])
        self.assertTrue(snap["local"]["tripped"])
        self.assertEqual(snap["reason"], "风控拦截")

        # DB 关闭时 dbAvailable=False（没有可用的共享状态），但绝不抛
        self.assertFalse(snap["dbAvailable"])
        self.assertIsNone(snap["db"])

    async def test_cooldown_zero_means_manual_only(self):
        """SYNC_RISK_GUARD_COOLDOWN_SECONDS=0（默认）时，无论停多久都不会自动放行"""
        await rg.trip("global", "WAF/安全策略", "")
        os.environ["SYNC_RISK_GUARD_COOLDOWN_SECONDS"] = "0"
        for _ in range(3):
            with self.assertRaises(rg.RiskControlError):
                await rg.ensure_clear()

    async def test_state_file_written_atomically(self):
        """写盘走 .tmp + os.replace：trip 后不应残留临时文件"""
        await rg.trip("global", "访问受限/账号异常", "账号异常")
        self.assertTrue(self._state_file.exists())
        self.assertFalse(Path(str(self._state_file) + ".tmp").exists())


if __name__ == "__main__":                              # pragma: no cover
    unittest.main(verbosity=2)
