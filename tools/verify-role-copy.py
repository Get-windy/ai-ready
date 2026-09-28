# -*- coding: utf-8 -*-
"""
「复制权限」（期三）真机验收

前端新入口对应后端 `POST /api/role/{id}/copy-from/{sourceRoleId}`。该接口是既有的，
但此前**前端零入口**，等价于没人验证过。这里用一次性夹具角色验四件事：

  ① 复制成功（HTTP 200）且目标角色的功能权限 = 源角色的**直接**授权集合
  ② 可重复执行（先删后插）—— 再复制一次不产生重复行
  ③ 复制范围就是「功能权限 + 菜单」，**不动**单据类型 / 数据范围 / 字段级权限
  ④ 失败路径：源角色不存在时明确报错，而不是静默成功

夹具角色自建自清，不碰任何真实角色。用超管账号调用（该接口要求
`tenant-admin:role:assign-permission`，只有少数角色有）。

用法：
    BASE=http://localhost:5691 python tools/verify-role-copy.py
"""
from __future__ import annotations

import base64
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

import psycopg2

BASE = os.environ.get("BASE", "http://localhost:5691")
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
TENANT_ID = 1
SOURCE_ROLE_CODE = "SYSTEM_ADMIN"
FIXTURE_CODE = "E2E_COPY_TARGET"

_passed, _failed = [], []


def check(name: str, ok: bool, detail: str = "") -> None:
    (_passed if ok else _failed).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  — {detail}" if detail else ""))


def req(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=90) as resp:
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
        "username": username, "password": password, "tenantName": "系统租户",
        "captcha": code, "captchaKey": cap["data"]["uuid"]})
    token = (res or {}).get("data", {}).get("token") if status == 200 else None
    return token, res


def db():
    return psycopg2.connect(DSN)


def query(sql, params=None):
    conn = db()
    cur = conn.cursor()
    cur.execute(sql, params or ())
    rows = cur.fetchall()
    cur.close()
    conn.close()
    return rows


def execute(sql, params=None):
    conn = db()
    conn.autocommit = True
    cur = conn.cursor()
    cur.execute(sql, params or ())
    cur.close()
    conn.close()


def cleanup() -> None:
    rows = query("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code=%s",
                 (TENANT_ID, FIXTURE_CODE))
    for (rid,) in rows:
        execute("DELETE FROM sys_role_permission WHERE role_id=%s", (rid,))
        execute("DELETE FROM sys_role_menu WHERE role_id=%s", (rid,))
        execute("DELETE FROM sys_role WHERE id=%s", (rid,))


def perm_ids(role_id: int) -> set:
    return {r[0] for r in query("""SELECT p.id FROM sys_role_permission rp
        JOIN sys_permission p ON p.id = rp.permission_id
        WHERE rp.role_id=%s AND p.deleted=0 AND p.status=0""", (role_id,))}


def count_of(table: str, role_id: int) -> int:
    return query(f"SELECT count(*) FROM {table} WHERE role_id=%s", (role_id,))[0][0]


def main() -> int:
    print("=" * 74)
    print(f"复制权限真机验收  BASE={BASE}")
    token, res = login("admin", "admin123")
    if not token:
        print("!! 登录失败:", str(res)[:200])
        return 1

    cleanup()   # 幂等：先清掉上一轮可能残留的夹具
    source_id = query("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code=%s AND deleted=0",
                      (TENANT_ID, SOURCE_ROLE_CODE))[0][0]
    src_perm = perm_ids(source_id)
    src_menu = count_of("sys_role_menu", source_id)
    print(f"  源角色 {SOURCE_ROLE_CODE}: 直接功能权限 {len(src_perm)} 项 / 菜单 {src_menu} 个")

    fixture_id = int(time.time() * 1000) * 1000 + 901
    execute("""INSERT INTO sys_role
        (id, tenant_id, role_code, role_name, role_type, scope, data_scope, status, deleted,
         is_system, create_time, update_time, sort, remark)
        VALUES (%s,%s,%s,'E2E复制权限-目标',NULL,'TENANT',0,0,0,0,now(),now(),903,'复制权限验收夹具')""",
            (fixture_id, TENANT_ID, FIXTURE_CODE))
    # 先塞一条**无关**权限：复制若走「合并」而不是「覆盖」，这条会留下来
    other_perm = query("""SELECT id FROM sys_permission WHERE deleted=0 AND status=0
        AND id <> ALL(%s) ORDER BY id LIMIT 1""", (list(src_perm) or [0],))[0][0]
    execute("INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time) "
            "VALUES (%s,%s,%s,%s,now())", (fixture_id + 1, fixture_id, other_perm, TENANT_ID))

    try:
        print("\n① 复制（覆盖语义）")
        s1, r1 = req("POST", f"/api/role/{fixture_id}/copy-from/{source_id}", token=token)
        check("复制接口 200", s1 == 200, f"HTTP {s1} {str(r1)[:120]}")
        after = perm_ids(fixture_id)
        check("目标角色功能权限 == 源角色直接授权集合", after == src_perm,
              f"差 {len(after ^ src_perm)} 项（目标 {len(after)} / 源 {len(src_perm)}）")
        check("原先那条无关权限被覆盖掉（不是合并）", other_perm not in after)
        check("菜单权限也一并复制", count_of("sys_role_menu", fixture_id) == src_menu,
              f"目标 {count_of('sys_role_menu', fixture_id)} / 源 {src_menu}")

        print("\n② 可重复执行（后端先删后插）")
        s2, _ = req("POST", f"/api/role/{fixture_id}/copy-from/{source_id}", token=token)
        check("重复复制仍 200", s2 == 200)
        check("重复复制后行数不翻倍", count_of("sys_role_permission", fixture_id) == len(src_perm),
              f"实得 {count_of('sys_role_permission', fixture_id)}")

        print("\n③ 复制范围仅「功能权限 + 菜单」")
        check("单据类型未被触碰", count_of("sys_role_bill_type", fixture_id) == 0)
        check("数据范围未被触碰", count_of("sys_data_scope", fixture_id) == 0)
        check("字段级权限未被触碰", count_of("sys_field_permission", fixture_id) == 0)

        print("\n④ 失败路径")
        s3, r3 = req("POST", f"/api/role/{fixture_id}/copy-from/999999999999", token=token)
        check("源角色不存在时明确失败（非静默成功）", s3 >= 400, f"HTTP {s3} {str(r3)[:120]}")
    finally:
        cleanup()
        check("夹具已清理", not query("SELECT id FROM sys_role WHERE role_code=%s", (FIXTURE_CODE,)))

    print("\n" + "=" * 74)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
