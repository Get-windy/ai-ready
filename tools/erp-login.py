#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""登录 AI-Ready（本机 5655 后端），把登录态落盘供后续脚本复用。

背景：登录接口要图形验证码；而验证码接口返回的 SVG 里每个字符就是一个
`<text>` 元素（明文，按 x 坐标排列），所以脚本能自己解出来 —— 无需人工看图。

用法：
    python tools/erp-login.py                 # 默认租户超管
    python tools/erp-login.py admin admin123  # 平台超管

产物： tools/out/erp-session.json  { base, token, tokenName, userId, tenantId, tenantName }
"""
import base64
import json
import os
import re
import sys

import requests

BASE = os.environ.get("ERP_BASE", "http://127.0.0.1:5655")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")

DEFAULT_USER = ("15095664266", "Ysh790921")


def solve_captcha(session: requests.Session):
    """取一张验证码，并把它自带的字符解出来。"""
    r = session.get(f"{BASE}/api/auth/captcha", timeout=15)
    r.raise_for_status()
    data = r.json()["data"]
    svg = base64.b64decode(data["img"].split(",", 1)[1]).decode("utf-8", "ignore")
    # 每个字符形如 <text x="24" ...>2</text>；按 x 升序拼回原文
    chars = re.findall(r'<text x="(\d+)"[^>]*>([^<]+)</text>', svg)
    code = "".join(c for _, c in sorted(chars, key=lambda t: int(t[0])))
    return code, data["uuid"]


def login(username: str, password: str):
    s = requests.Session()
    code, key = solve_captcha(s)
    r = s.post(
        f"{BASE}/api/auth/login",
        json={"username": username, "password": password, "captcha": code, "captchaKey": key},
        timeout=20,
    )
    body = r.json()
    if body.get("code") != 200:
        raise SystemExit(f"登录失败: {body}")

    data = body["data"]
    if data.get("needSelectTenant"):
        tenants = data["tenants"]
        print("需要选企业:", json.dumps(tenants, ensure_ascii=False))
        chosen = tenants[0]["id"]
        r2 = s.post(
            f"{BASE}/api/auth/select-tenant",
            json={"selectToken": data["selectToken"], "tenantId": chosen},
            timeout=20,
        )
        b2 = r2.json()
        if b2.get("code") != 200:
            raise SystemExit(f"选企业失败: {b2}")
        data = b2["data"]

    sess = {
        "base": BASE,
        "token": data["token"],
        "tokenName": data.get("tokenName", "Authorization"),
        # 雪花 ID 必须按字符串流转（超 JS 安全整数，走 number 会丢精度）
        "userId": str(data.get("userId")),
        "tenantId": str(data.get("tenantId")),
        "tenantName": data.get("tenantName"),
        "username": username,
    }
    os.makedirs(OUT, exist_ok=True)
    with open(os.path.join(OUT, "erp-session.json"), "w", encoding="utf-8") as f:
        json.dump(sess, f, ensure_ascii=False, indent=1)
    print(f"登录成功: {sess['tenantName']} (tenantId={sess['tenantId']}, userId={sess['userId']})")
    print(f"token: {sess['token'][:24]}...")
    return sess


if __name__ == "__main__":
    u, p = (sys.argv[1], sys.argv[2]) if len(sys.argv) >= 3 else DEFAULT_USER
    login(u, p)
