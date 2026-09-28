# -*- coding: utf-8 -*-
"""
「有效权限总览」（2026-09-28 期二）真机验收

验证对象：`GET /api/role/{id}/effective-permission` 的聚合口径，以及
`/api/user-permission/user/{id}/role-ids|permissions` 两条被前端修正过的路径。

验收的四件事：
  ① 真实角色的五维计数与库内实况逐项一致（只读，用现有角色）
  ② 继承展开与**来源归属**：临时夹具（父角色 + 子角色，无用户）验
     「子角色有效权限 = 自身 ∪ 父角色」，且同一条权限归属到最近的一环
  ③ 运行时不成立的继承**不能**被算成生效：停用祖先 → 该祖先整支消失；
     单据类型 / 数据范围 / 字段权限来自继承时标记 inheritedIneffective
  ④ 用户级与角色级口径一致：只有单一角色的用户，两条路径的权限码集合应相等

用法：
    BASE=http://localhost:5691 python tools/verify-effective-permission.py

注意：脚本自建夹具、跑完自清（不留脏数据）；夹具角色不挂任何真实用户。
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
USER = "e2e_hr_ta"          # SYSTEM_ADMIN，非超管 —— 顺带验证非超管也能用这个页面
PWD = "admin123"
ROLE_CODE_FOR_READONLY = "SYSTEM_ADMIN"

PARENT_CODE = "E2E_EFF_PARENT"
CHILD_CODE = "E2E_EFF_CHILD"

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
        "username": username, "password": password,
        "captcha": code, "captchaKey": cap["data"]["uuid"]})
    if status == 200 and res and res.get("data", {}).get("token"):
        return res["data"]["token"], res["data"]
    return None, res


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


def execute(sql, params=None, many=False):
    conn = db()
    conn.autocommit = True
    cur = conn.cursor()
    if many:
        cur.executemany(sql, params or [])
    else:
        cur.execute(sql, params or ())
    cur.close()
    conn.close()


# ── 夹具 ────────────────────────────────────────────────────────────────────

FIXTURE_TABLES = [
    "sys_role_inheritance",
    "sys_role_permission",
    "sys_role_menu",
    "sys_role_bill_type",
    "sys_data_scope",
    "sys_field_permission",
]


def cleanup_fixture() -> None:
    """按角色编码定位并清掉自建夹具（幂等）"""
    ids = [r[0] for r in query(
        "SELECT id FROM sys_role WHERE tenant_id=%s AND role_code IN (%s,%s)",
        (TENANT_ID, PARENT_CODE, CHILD_CODE))]
    for rid in ids:
        for table in FIXTURE_TABLES:
            col = "child_role_id" if table == "sys_role_inheritance" else "role_id"
            execute(f"DELETE FROM {table} WHERE {col}=%s", (rid,))
    if ids:
        execute("DELETE FROM sys_role WHERE id = ANY(%s)", (ids,))


def build_fixture():
    """建父角色 + 子角色并配好五个维度的授权，返回 (parent_id, child_id, 期望值)"""
    perm_rows = query(
        "SELECT id, permission_code FROM sys_permission "
        "WHERE deleted=0 AND status=0 AND tenant_id IN (0,%s) ORDER BY id LIMIT 3", (TENANT_ID,))
    p_shared, p_only, c_only = perm_rows[0], perm_rows[1], perm_rows[2]

    menu_row = query("SELECT id, menu_name FROM sys_menu WHERE deleted=0 ORDER BY id LIMIT 1")[0]

    base = int(time.time() * 1000) * 1000
    parent_id, child_id = base + 801, base + 802

    execute("""INSERT INTO sys_role
        (id, tenant_id, role_code, role_name, role_type, scope, data_scope, status, deleted,
         is_system, create_time, update_time, sort, remark)
        VALUES (%s,%s,%s,'E2E有效权限-父',NULL,'TENANT',2,0,0,0,now(),now(),901,'有效权限验收夹具')""",
            (parent_id, TENANT_ID, PARENT_CODE))
    execute("""INSERT INTO sys_role
        (id, tenant_id, role_code, role_name, role_type, scope, data_scope, status, deleted,
         is_system, create_time, update_time, sort, remark)
        VALUES (%s,%s,%s,'E2E有效权限-子',NULL,'TENANT',0,0,0,0,now(),now(),902,'有效权限验收夹具')""",
            (child_id, TENANT_ID, CHILD_CODE))

    # 父角色：共享权限 + 独有权限 + 一条菜单 + 单据类型('801'=2) + 数据范围 + 字段规则
    execute("INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time) "
            "VALUES (%s,%s,%s,%s,now()), (%s,%s,%s,%s,now())",
            (base + 811, parent_id, p_shared[0], TENANT_ID,
             base + 812, parent_id, p_only[0], TENANT_ID))
    execute("INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time) "
            "VALUES (%s,%s,%s,%s,now()), (%s,%s,%s,%s,now())",
            (base + 813, child_id, c_only[0], TENANT_ID,
             base + 814, child_id, p_shared[0], TENANT_ID))
    execute("INSERT INTO sys_role_menu (id, role_id, menu_id, tenant_id, create_time, deleted) "
            "VALUES (%s,%s,%s,%s,now(),0)", (base + 821, parent_id, menu_row[0], TENANT_ID))
    execute("INSERT INTO sys_role_bill_type (id, role_id, bill_type, permission_level, tenant_id, "
            "created_by, create_time) VALUES (%s,%s,'801',2,%s,1,now())",
            (base + 831, parent_id, TENANT_ID))
    execute("INSERT INTO sys_role_bill_type (id, role_id, bill_type, permission_level, tenant_id, "
            "created_by, create_time) VALUES (%s,%s,'801',1,%s,1,now())",
            (base + 832, child_id, TENANT_ID))
    execute("""INSERT INTO sys_data_scope
        (id, tenant_id, role_id, rule_type, target_table, target_field, status, deleted,
         create_time, update_time)
        VALUES (%s,%s,%s,'DEPT','erp_sale_order','dept_id',1,0,now(),now())""",
            (base + 841, TENANT_ID, parent_id))
    execute("""INSERT INTO sys_field_permission
        (id, tenant_id, role_id, target_table, target_field, visible, mask_type, status, deleted,
         create_time, update_time)
        VALUES (%s,%s,%s,'erp_customer','phone',1,'PHONE',1,0,now(),now())""",
            (base + 851, TENANT_ID, parent_id))

    # 继承边：子 → 父
    execute("INSERT INTO sys_role_inheritance (id, parent_role_id, child_role_id, tenant_id, "
            "inheritance_type, create_time, create_by) VALUES (%s,%s,%s,%s,1,now(),1)",
            (base + 861, parent_id, child_id, TENANT_ID))

    expected = {
        "shared": p_shared, "p_only": p_only, "c_only": c_only, "menu_id": menu_row[0],
    }
    return parent_id, child_id, expected


# ── 各段验收 ────────────────────────────────────────────────────────────────

def part_a_readonly(token: str) -> None:
    print("\n① 真实角色：五维计数与库内实况逐项一致（只读）")
    rid = query("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code=%s AND deleted=0",
                (TENANT_ID, ROLE_CODE_FOR_READONLY))[0][0]
    status, res = req("GET", f"/api/role/{rid}/effective-permission", token=token)
    check("接口 200", status == 200, f"HTTP {status} {str(res)[:120]}")
    if status != 200:
        return
    data = res["data"]

    def count(sql):
        return query(sql, (rid,))[0][0]

    truth = {
        "permissions": count("""SELECT count(*) FROM sys_role_permission rp
            JOIN sys_permission p ON p.id=rp.permission_id
            WHERE rp.role_id=%s AND p.deleted=0 AND p.status=0"""),
        "menus": count("""SELECT count(*) FROM sys_role_menu rm
            JOIN sys_menu m ON m.id=rm.menu_id WHERE rm.role_id=%s AND m.deleted=0"""),
        "billTypes": count("""SELECT count(*) FROM sys_role_bill_type
            WHERE role_id=%s AND permission_level > 0"""),
        "dataScopeRules": count("SELECT count(*) FROM sys_data_scope WHERE role_id=%s AND status=1 AND deleted=0"),
        "fieldPermissions": count("SELECT count(*) FROM sys_field_permission WHERE role_id=%s AND status=1 AND deleted=0"),
    }
    for key, want in truth.items():
        got = len(data.get(key) or [])
        check(f"{key} 计数一致（库 {want} / 接口 {got}）", got == want)
    check("无继承时全部条目标注为本角色", all(not g.get("sourceRoleId") for g in data["permissions"]))
    check("lineage 只有自身", len(data.get("lineage") or []) == 1)
    check("effective=true（角色启用）", data.get("effective") is True)
    # 库内权限 id 集合与接口返回 id 集合完全相等（防漏/防多）
    db_ids = {str(r[0]) for r in query("""SELECT p.id FROM sys_role_permission rp
        JOIN sys_permission p ON p.id=rp.permission_id
        WHERE rp.role_id=%s AND p.deleted=0 AND p.status=0""", (rid,))}
    api_ids = {str(g.get("id")) for g in data["permissions"]}
    check("权限 id 集合与库完全相等", db_ids == api_ids,
          f"缺 {len(db_ids - api_ids)} / 多 {len(api_ids - db_ids)}")
    return data


def part_b_inheritance(token: str) -> None:
    print("\n② 继承展开与来源归属（自建夹具：子角色继承父角色）")
    parent_id, child_id, exp = build_fixture()
    try:
        status, res = req("GET", f"/api/role/{child_id}/effective-permission", token=token)
        check("接口 200", status == 200, f"HTTP {status} {str(res)[:120]}")
        if status != 200:
            return
        data = res["data"]

        lineage = data.get("lineage") or []
        check("继承链 = 自身(0) + 父角色(1)", len(lineage) == 2
              and lineage[0]["depth"] == 0 and lineage[1]["depth"] == 1
              and str(lineage[1]["roleId"]) == str(parent_id),
              json.dumps(lineage, ensure_ascii=False)[:160])

        codes = {g.get("code"): g for g in data["permissions"]}
        check("含子角色独有权限", exp["c_only"][1] in codes)
        check("含父角色独有权限（继承）", exp["p_only"][1] in codes)
        check("含父子共享权限", exp["shared"][1] in codes)
        if exp["p_only"][1] in codes:
            g = codes[exp["p_only"][1]]
            check("继承来的权限标注了来源角色", str(g.get("sourceRoleId")) == str(parent_id),
                  f"sourceRoleId={g.get('sourceRoleId')}")
        if exp["shared"][1] in codes:
            g = codes[exp["shared"][1]]
            check("共享权限归属到最近的一环（本角色）", not g.get("sourceRoleId"),
                  f"sourceRoleId={g.get('sourceRoleId')}")

        menus = data.get("menus") or []
        check("菜单维度含父角色的菜单", any(str(m.get("id")) == str(exp["menu_id"]) for m in menus))
        check("菜单来自继承时也标来源", all(
            not m.get("sourceRoleId") or str(m.get("sourceRoleId")) == str(parent_id) for m in menus))

        bills = {g.get("code"): g for g in (data.get("billTypes") or [])}
        check("单据类型含 '801'", "801" in bills, json.dumps(list(bills), ensure_ascii=False))
        if "801" in bills:
            check("单据类型取最近一环的级别（子=1）", bills["801"].get("level") == 1,
                  f"level={bills['801'].get('level')}")

        scopes = data.get("dataScopeRules") or []
        check("数据范围含父角色规则", len(scopes) == 1, json.dumps(scopes, ensure_ascii=False)[:160])
        check("继承来的数据范围标 inheritedIneffective（运行时未展开继承）",
              bool(scopes) and scopes[0].get("inheritedIneffective") is True)

        fields = data.get("fieldPermissions") or []
        check("字段规则含父角色规则", len(fields) == 1, json.dumps(fields, ensure_ascii=False)[:160])
        check("继承来的字段规则标 inheritedIneffective",
              bool(fields) and fields[0].get("inheritedIneffective") is True)

        print("\n③ 运行时不成立的继承不算数")
        execute("UPDATE sys_role SET status=1 WHERE id=%s", (parent_id,))
        _, res2 = req("GET", f"/api/role/{child_id}/effective-permission", token=token)
        d2 = res2["data"]
        check("停用父角色后继承链只剩自身", len(d2.get("lineage") or []) == 1)
        codes2 = {g.get("code") for g in d2["permissions"]}
        check("父角色独有权限消失", exp["p_only"][1] not in codes2)
        check("子角色自身权限仍在", exp["c_only"][1] in codes2)
        check("父角色菜单消失", not (d2.get("menus") or []))
        check("父角色数据范围/字段规则消失",
              not (d2.get("dataScopeRules") or []) and not (d2.get("fieldPermissions") or []))
        execute("UPDATE sys_role SET status=0 WHERE id=%s", (parent_id,))

        execute("UPDATE sys_role SET status=1 WHERE id=%s", (child_id,))
        _, res3 = req("GET", f"/api/role/{child_id}/effective-permission", token=token)
        d3 = res3["data"]
        check("停用本角色 → effective=false", d3.get("effective") is False)
        check("停用本角色 → 五维全空",
              all(not (d3.get(k) or []) for k in
                  ("permissions", "menus", "billTypes", "dataScopeRules", "fieldPermissions")))
        execute("UPDATE sys_role SET status=0 WHERE id=%s", (child_id,))
    finally:
        cleanup_fixture()
        check("夹具已清理", not query("SELECT id FROM sys_role WHERE role_code IN (%s,%s)",
                                    (PARENT_CODE, CHILD_CODE)))


def body_list(res) -> list:
    """PermissionController 直接返回裸数组（不套 Result），这里两种形态都吃"""
    if res is None:
        return []
    if isinstance(res, list):
        return res
    return res.get("data") or []


def part_c_user_level(token: str, role_api: dict | None) -> None:
    print("\n④ 用户级口径与角色级一致（顺带验被修正的两条路径）")
    uid = query("SELECT id FROM sys_user WHERE username=%s AND deleted=0", (USER,))[0][0]

    # 旧路径（前端原样写的那个）必须不存在，才能证明「修正」不是无意义改动
    s_old, r_old = req("GET", f"/api/permission/user/{uid}/role-ids", token=token)
    check("旧路径 /api/permission/user/{id}/role-ids 确为 404（前端旧写法是死的）", s_old == 404,
          f"HTTP {s_old} {str(r_old)[:100]}")

    s1, r1 = req("GET", f"/api/user-permission/user/{uid}/role-ids", token=token)
    # 403 也算「路径存在」：该账号（SYSTEM_ADMIN）未被授予 role:view，属预期的授权结果
    check("新路径 /api/user-permission/... 命中（403=缺 role:view，不是 404）",
          s1 in (200, 403), f"HTTP {s1} {str(r1)[:100]}")
    role_ids = [str(x) for x in body_list(r1)] if s1 == 200 else []

    s2, r2 = req("GET", f"/api/user-permission/user/{uid}/permissions", token=token)
    check("GET /api/user-permission/.../permissions 200", s2 == 200, f"HTTP {s2}")
    codes = {str(c) for c in body_list(r2)}

    if role_api is not None:
        role_codes = {g.get("code") for g in role_api["permissions"]}
        check("单角色用户的用户级权限码 = 该角色级有效权限码", codes == role_codes,
              f"用户级 {len(codes)} 条 / 角色级 {len(role_codes)} 条，"
              f"仅用户级有 {len(codes - role_codes)} 条，仅角色级有 {len(role_codes - codes)} 条")
    if role_ids:
        check("role-ids 返回该用户直接角色", len(role_ids) >= 1, f"role_ids={role_ids}")


def main() -> int:
    print("=" * 74)
    print(f"有效权限总览真机验收  BASE={BASE}")
    token, _ = login(USER, PWD)
    if not token:
        print(f"!! 登录失败：{USER}")
        return 1
    _, info = req("GET", "/api/auth/userinfo", token=token)
    d = (info or {}).get("data") or {}
    print(f"  账号={USER} 角色={d.get('roles')} 权限码={len(d.get('permissions') or [])} "
          f"tenantId={d.get('tenantId')}")

    cleanup_fixture()          # 先清一次，保证可重复跑
    role_api = part_a_readonly(token)
    part_b_inheritance(token)
    part_c_user_level(token, role_api)

    print("\n" + "=" * 74)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
