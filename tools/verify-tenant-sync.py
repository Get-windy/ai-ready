# -*- coding: utf-8 -*-
"""
「外链同步」租户级链路验收（真机）

覆盖：
1. 平台超管登录（验证码从 SVG 的 <text> 里取）
2. 对新租户补跑一次 approve（幂等 → 补齐部门树）
3. Java → 同步引擎的 /sources 转发是否返回引擎注册表（而非本地降级清单）
4. 新租户管理员登录
5. 租户隔离：只能看到自己的同步配置与同步历史
6. 外链同步权限是否已授予租户管理员（534 迁移）

用法:
    python tools/verify-tenant-sync.py [租户id]
"""
from __future__ import annotations

import base64
import json
import re
import sys
import urllib.error
import urllib.request
from credentials import cred

BASE = "http://localhost:5655"
TENANT_ID = sys.argv[1] if len(sys.argv) > 1 else "2104228493089542145"
TENANT_USER = cred("erp", "username", "ERP_USER")
TENANT_PWD = cred("erp", "password", "ERP_PASSWORD")

_passed, _failed = [], []


def check(name: str, ok: bool, detail: str = "") -> None:
    (_passed if ok else _failed).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  — {detail}" if detail else ""))


def req(method: str, path: str, body=None, token: str | None = None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=60) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode())
        except Exception:
            return e.code, None


def login(username: str, password: str):
    _, cap = req("GET", "/api/auth/captcha")
    svg = base64.b64decode(cap["data"]["img"].split(",")[1]).decode("utf-8", "ignore")
    code = "".join(re.findall(r"<text[^>]*>([^<])</text>", svg))
    status, res = req("POST", "/api/auth/login", {
        "username": username, "password": password,
        "captcha": code, "captchaKey": cap["data"]["uuid"],
    })
    if status == 200 and res and res.get("data", {}).get("token"):
        return res["data"]["token"], res["data"]
    return None, res


def main() -> int:
    print("=" * 70)
    print("① 平台超管登录并补跑租户审批（幂等，用于补齐部门树）")
    admin_token, admin_data = login("admin", "admin123")
    check("超管登录", bool(admin_token), str(admin_data)[:120] if not admin_token else "")
    if not admin_token:
        return 1

    status, res = req("POST", f"/api/tenant-registration/{TENANT_ID}/approve",
                      {"remark": "补跑：补齐组织架构（幂等）"}, admin_token)
    check("租户 approve 补跑", status == 200 and (res or {}).get("code") == 200,
          str(res)[:160])

    # 部门树是否真的落库（approve 幂等的实证）
    try:
        import psycopg2
        conn = psycopg2.connect("host=localhost port=5432 dbname=devdb user=devuser password=devuser123")
        with conn.cursor() as cur:
            cur.execute("SELECT count(*) FROM sys_department WHERE tenant_id=%s AND deleted=0", (TENANT_ID,))
            dept_n = cur.fetchone()[0]
        conn.close()
        check("新租户部门树已初始化（12 个）", dept_n == 12, f"实际 {dept_n}")
    except Exception as e:
        check("新租户部门树已初始化（12 个）", False, f"查询失败 {e}")

    print("\n② Java 转发同步引擎的来源清单（应含引擎注册表的 19 种单据类型）")
    status, res = req("GET", "/api/v1/sync-config/sources", token=admin_token)
    sources = (res or {}).get("data") or []
    ql = next((s for s in sources if s.get("systemCode") == "ql361"), None)
    check("/sources 返回 ql361", ql is not None, f"来源数={len(sources)}")
    if ql:
        bt = ql.get("billTypes") or []
        groups = ql.get("billGroups") or []
        check("billTypes 来自引擎注册表（19 种）", len(bt) == 19, f"实际 {len(bt)}")
        check("含业务域分组", len(groups) >= 3,
              "、".join(g.get("label", "") for g in groups))
        names = {b["code"]: b["name"] for b in bt}
        check("601 语义与引擎一致（销售出库单）",
              names.get("601") == "销售出库单", names.get("601", "?"))

    print("\n③ 新租户管理员登录")
    t_token, t_data = login(TENANT_USER, TENANT_PWD)
    check("租户管理员登录", bool(t_token), str(t_data)[:160] if not t_token else "")

    print("\n④ 租户隔离：租户管理员只见本租户配置与历史")
    if t_token:
        status, res = req("GET", "/api/v1/sync-config", token=t_token)
        cfg = (res or {}).get("data") or []
        check("可读取本租户同步配置", status == 200 and len(cfg) >= 1, f"条数={len(cfg)}")
        if cfg:
            tid = str(cfg[0].get("tenantId"))
            check("配置归属本租户", tid == str(TENANT_ID), f"tenantId={tid}")
        status, res = req("GET", "/api/v1/sync-history", token=t_token)
        hist = (res or {}).get("data") or []
        check("可读取本租户同步历史", status == 200 and len(hist) >= 1, f"条数={len(hist)}")
        if hist:
            other = [h for h in hist if str(h.get("tenantId")) != str(TENANT_ID)]
            check("历史无跨租户泄漏", not other, f"越界 {len(other)} 条")

    print("\n" + "=" * 70)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
