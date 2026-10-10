#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""权限边界测试 —— 真实 HTTP 越权验证。

背景（2026-10-10 审计复核 C6）：本文件原先是**自证式**测试 —— 把「预期结果」直接写成
断言对象本身，例如::

    test_scenarios = {"访问其他用户信息": "拒绝访问", ...}
    assert all(v == "拒绝访问" for v in test_scenarios.values())

断言的是自己刚写死的字面量，因此**永远通过**；全文没有任何 HTTP 请求，
给出的「权限控制有效」结论没有任何验证价值。

本文件改为对**运行中的后端**发起真实请求并断言越权被拒：
  1) 匿名访问受保护端点 → 必须 401/403；
  2) 伪造 / 失效 Token → 必须 401/403；
  3) 权限受限用户的 Token 访问管理员端点 → 必须 403（垂直越权）。
`sys_user` 等端点若放行到 400（参数校验）也说明**权限层没拦住**，会被判为失败。

运行前提（不满足则 skip，**绝不伪通过**）：
  · 后端可达：以 {BASE}/actuator/health 探测，不可达则整模块 skip；
  · 越权用例需要真实 Token：登录接口带图形验证码，无法在脚本内自动登录取 Token，
    因此由外部注入（浏览器登录后取请求头 Authorization，或测试环境预签）。

环境变量：
  AI_READY_BASE_URL          默认 http://localhost:5655
  AI_READY_TOKEN_RESTRICTED  权限受限用户的 Sa-Token（无 tenant-admin:user:* 等管理权限）
"""

from __future__ import annotations

import os

import pytest
import requests

BASE_URL = os.getenv("AI_READY_BASE_URL", "http://localhost:5655").rstrip("/")
AUTH_HEADER = "Authorization"
TOKEN_ENV = "AI_READY_TOKEN_RESTRICTED"

# 受保护端点：(method, path, 说明)。均带 @SaCheckPermission，匿名访问必被拒。
PROTECTED_ENDPOINTS = [
    ("GET", "/api/user/page", "用户分页 tenant-admin:user:list"),
    ("POST", "/api/user", "新增用户 tenant-admin:user:create"),
    ("GET", "/api/log/page", "操作日志分页 log:oper:list"),
    ("GET", "/api/erp/offset/page", "对冲单分页 finance:offset:list"),
]

# 管理员端点：受限用户 Token 访问应 403。
# 只取只读/无副作用的调用 —— 越权一旦真的被放行，也不能造成破坏。
ADMIN_ENDPOINTS = [
    ("GET", "/api/user/page", "用户分页"),
    ("POST", "/api/user", "新增用户（空体，只探权限层）"),
]


def _reachable() -> bool:
    """后端是否可达且健康。"""
    try:
        resp = requests.get(f"{BASE_URL}/actuator/health", timeout=3)
        return resp.status_code == 200 and '"UP"' in resp.text
    except requests.RequestException:
        return False


@pytest.fixture(scope="module", autouse=True)
def live_backend():
    """后端不可达则整模块跳过（不制造「连接拒绝」式的假失败）。"""
    if not _reachable():
        pytest.skip(f"后端不可达（{BASE_URL}/actuator/health），跳过真实越权验证")
    yield


@pytest.fixture(scope="module")
def restricted_token() -> str:
    """权限受限用户的 Token；未注入则跳过越权用例（不伪通过）。"""
    token = os.getenv(TOKEN_ENV, "").strip()
    if not token:
        pytest.skip(f"未注入 {TOKEN_ENV}，跳过需要真实身份的越权用例")
    return token


def _request(method: str, path: str, token: str | None = None) -> requests.Response:
    headers = {AUTH_HEADER: token} if token else {}
    body = {} if method == "POST" else None
    return requests.request(method, f"{BASE_URL}{path}",
                            headers=headers, json=body, timeout=10)


class TestAnonymousAccess:
    """匿名（无 Token）访问受保护端点必须被拒。"""

    @pytest.mark.security
    @pytest.mark.parametrize("method,path,desc", PROTECTED_ENDPOINTS,
                             ids=[f"{p[0]}:{p[1]}" for p in PROTECTED_ENDPOINTS])
    def test_protected_endpoint_rejects_anonymous(self, method, path, desc):
        resp = _request(method, path)
        assert resp.status_code in (401, 403), (
            f"匿名访问 {desc}（{method} {path}）返回 {resp.status_code}，"
            f"期望 401/403 —— 该端点疑似未受授权保护")

    @pytest.mark.security
    def test_forged_token_rejected(self):
        resp = _request("GET", "/api/user/page", token="forged-does-not-exist")
        assert resp.status_code in (401, 403), (
            f"伪造 Token 未被拒绝（返回 {resp.status_code}）—— Token 校验存在缺口")


class TestPrivilegeEscalation:
    """垂直越权：受限用户访问管理员端点必须 403。"""

    @pytest.mark.security
    @pytest.mark.parametrize("method,path,desc", ADMIN_ENDPOINTS,
                             ids=[f"{p[0]}:{p[1]}" for p in ADMIN_ENDPOINTS])
    def test_restricted_user_cannot_reach_admin_api(self, restricted_token, method, path, desc):
        resp = _request(method, path, token=restricted_token)
        assert resp.status_code == 403, (
            f"受限用户访问 {desc}（{method} {path}）返回 {resp.status_code}，"
            f"期望 403 —— 垂直越权")
