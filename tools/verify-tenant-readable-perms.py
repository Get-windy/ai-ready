# -*- coding: utf-8 -*-
"""
权限码归层修正验收（V11.538.0）

验收两件事，且要同时成立：
  ① 租户该用的**读**接口不再 403（字典、配置元数据）
  ② 返回**配置值**的接口仍受保护（不能因为"同一批接口"把敏感项也放开）

用法:
    python tools/verify-tenant-readable-perms.py
"""
from __future__ import annotations

import base64
import json
import re
import sys
import time
import urllib.error
import urllib.request
from credentials import cred

BASE = "http://localhost:5655"
USER, PWD = cred("erp", "username", "ERP_USER"), cred("erp", "password", "ERP_PASSWORD")

_passed, _failed = [], []


def check(name, ok, detail=""):
    (_passed if ok else _failed).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  — {detail}" if detail else ""))


def req(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()
    except Exception as e:
        return -1, str(e)


def login():
    _, b = req("GET", "/api/auth/captcha")
    j = json.loads(b)
    svg = base64.b64decode(j["data"]["img"].split(",")[1]).decode("utf-8", "ignore")
    code = "".join(re.findall(r"<text[^>]*>([^<])</text>", svg))
    s, b = req("POST", "/api/auth/login", {
        "username": USER, "password": PWD,
        "captcha": code, "captchaKey": j["data"]["uuid"]})
    d = json.loads(b)
    return d.get("data", {}).get("token")


def main() -> int:
    tok = login()
    if not tok:
        print("登录失败")
        return 1
    print("租户超管已登录\n")

    _, info = req("GET", "/api/auth/userinfo", token=tok)
    perms = set((info and json.loads(info)).get("data", {}).get("permissions") or [])
    print("① 权限集合应包含归入 base 的读码（base 不属于任何模块，取数须显式包含）")
    check("含 system:dict:list（已归 base，应取到）", "system:dict:list" in perms)
    # config **故意没有**移出 system 模块：它同时管着返回配置值的 /config/list、/config/value/{key}，
    # 那些可能含密钥。元数据接口是**按接口**放宽的（@SaCheckLogin），不是把码下放。
    # 所以这里断言「超管**不该**拿到它」——拿到反而说明平台配置被放开了。
    check("不含 system:config:list（平台码，须留给受保护的配置值接口）",
          "system:config:list" not in perms)
    check("不含平台码 system:tenant:delete", "system:tenant:delete" not in perms)

    print("\n② 租户该用的读接口：不再 403")
    for name, path in [
        ("字典类型分页", "/api/dict/type/page?pageNum=1&pageSize=5"),
        ("字典项树", "/api/dict/item/tree?dictTypeId=1"),
        ("配置元数据-分组", "/api/config/groups"),
        ("配置元数据-候选值", "/api/config/value-options"),
        ("配置元数据-纵向视图", "/api/config/nav-groups"),
    ]:
        time.sleep(0.3)
        s, b = req("GET", path, token=tok)
        check(f"{name} 200", s == 200, f"HTTP {s} {b[:110] if s != 200 else ''}")

    print("\n③ 安全边界：返回配置值的接口仍应被拒（不能顺手放开）")
    time.sleep(0.3)
    s, b = req("GET", "/api/config/list", token=tok)
    # 允许 200 但必须是"无敏感项"的情况极少；这里以 403 为期望，若变 200 需人工复核
    check("配置值列表仍受保护（期望 403）", s == 403, f"HTTP {s} {b[:110]}")

    print("\n" + "=" * 72)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
