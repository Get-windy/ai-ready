"""
重试策略单测（stdlib unittest，不依赖真实 DB / 网络）

守的是什么
----------
`core/pipeline.py` 的 `_is_retryable()` 决定"这一页拉取失败后还要不要再试一次"。
判错方向的代价完全不对称：

* **该不重试的却重试了** —— 风控停机期间继续打请求 = 给源站风控累积证据，
  重试等于帮着锁自己的账号；熔断打开期间重试 = 熔断形同虚设；
  每日预算耗尽后重试 = 白转一圈（额度不会因为重试变多）。
* **该重试的却没重试** —— 源站抖一下就丢一整页数据（要靠死信重投兜）。

所以这里钉死三条**绝不重试**的语义异常（熔断 / 风控 / 日预算）与
两条**必须重试**的瞬时故障（传输层错误、5xx/429），以及**业务 4xx 不重试**。

注意：本文件只测**判定函数**，不发任何请求 —— 标记既不需要真实 HTTP 往返，
也就不会因为 CI 没网而失败（用例里用 `httpx.Request` 直接构造 response 即可）。
"""
from __future__ import annotations

import unittest

import httpx

from core import quota, risk_guard
from core.circuit import CircuitOpenError
from core.pipeline import _is_retryable


def _status_error(status: int, url: str = "https://example.invalid/api.cc") -> httpx.HTTPStatusError:
    """
    构造一个带 response 的 `httpx.HTTPStatusError`。

    `_is_retryable` 只看 `exc.response.status_code`，所以不需要真的发请求：
    `httpx.Response(status, request=...)` 没读 body 也能正常拿到 status_code。
    """
    request = httpx.Request("POST", url)
    response = httpx.Response(status_code=status, request=request)
    return httpx.HTTPStatusError(f"HTTP {status}", request=request, response=response)


class NonRetryableSemanticErrorsTest(unittest.TestCase):
    """语义异常：无论哪个状态码 / 什么原因，都不许重试"""

    def test_circuit_open_not_retryable(self) -> None:
        """熔断打开：唯一正确的动作是快速失败"""
        self.assertFalse(_is_retryable(CircuitOpenError("ql361|example", 42.0, "boom")))

    def test_risk_control_error_not_retryable(self) -> None:
        """风控停机：继续请求会加重源站风控，重试等于帮着锁号"""
        exc = risk_guard.RiskControlError("global", "验证码/人机验证（HTTP 200 返回网页而非 API JSON）")
        self.assertFalse(_is_retryable(exc))

    def test_daily_budget_exceeded_not_retryable(self) -> None:
        """每日预算耗尽：额度不会因为重试变多"""
        self.assertFalse(_is_retryable(quota.DailyBudgetExceeded("ql361|h|x", 1000, 1001)))


class TransportAndHttpStatusTest(unittest.TestCase):
    """按异常类型判定的那一半：传输层重试、5xx/429 重试、业务 4xx 不重试"""

    def test_transport_error_is_retryable(self) -> None:
        """连接被拒 / 复位 / 读超时都是"对方暂时不可用"，值得退避后再试"""
        self.assertTrue(_is_retryable(httpx.TransportError("connection reset")))
        # 子类同样按传输层处理（超时在 httpx 里就是 TransportError 的子类）
        self.assertTrue(_is_retryable(httpx.ConnectTimeout("timeout")))
        self.assertTrue(_is_retryable(httpx.ReadTimeout("timeout")))

    def test_business_4xx_not_retryable(self) -> None:
        """400 = 源站明确说"这个请求不合法"，重试只会重复同一个错误"""
        self.assertFalse(_is_retryable(_status_error(400)))

    def test_other_4xx_not_retryable(self) -> None:
        """403/404/422 同样是业务拒绝，不重试"""
        for status in (401, 403, 404, 405, 422):
            with self.subTest(status=status):
                self.assertFalse(_is_retryable(_status_error(status)))

    def test_server_5xx_is_retryable(self) -> None:
        """5xx = 源站自己出问题，退避后重试是对的"""
        for status in (500, 502, 503, 504):
            with self.subTest(status=status):
                self.assertTrue(_is_retryable(_status_error(status)))

    def test_429_is_retryable(self) -> None:
        """
        429 是**限流**，不是风控挑战 —— 必须重试（并按 Retry-After 等）。

        这条与 risk_guard 的口径要一起读：`classify_http_response` 明确把 429 排除在
        风控之外，正是为了让这里能放心重试。若哪天有人在 risk_guard 里把 429 也算成
        挑战，这里就会变成"停引擎"而不是"退避"，本用例可当作回归护栏。
        """
        self.assertTrue(_is_retryable(_status_error(429)))


if __name__ == "__main__":
    unittest.main()
