# -*- coding: utf-8 -*-
"""
复合角色（角色继承）真机验收

场景（用户 2026-09-28 口径）：
  「一个岗位可以有多个角色 —— 比如公司副总，可能是业务经理，又监管财务经理」
  在本系统里落成：建「副总」角色，让它继承「销售主管」+「财务经理」，
  再把「副总」挂给用户 ⇒ 该用户应同时拥有两个角色的全部权限。

同时验收「租户超管 = 本租户内最高权限」（同批交付的另一件事）。

用法:
    python tools/verify-composite-role.py
"""
from __future__ import annotations

import base64
import json
import re
import sys
import time
import urllib.error
import urllib.request

import psycopg2
from credentials import cred

BASE = "http://localhost:5655"
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

TENANT_ID = 2104228493089542145
TENANT_ADMIN_USER = cred("erp", "username", "ERP_USER")
TENANT_ADMIN_PWD = cred("erp", "password", "ERP_PASSWORD")

DEPUTY_CODE = "E2E_DEPUTY_GM"          # 「副总」
DEPUTY_NAME = "副总（测试）"
PARENT_A = "SALES_MANAGER"             # 业务经理
PARENT_B = "FINANCE_MANAGER"           # 财务经理
TEST_USER = "e2e_deputy"

_passed, _failed = [], []


def check(name: str, ok: bool, detail: str = "") -> None:
    (_passed if ok else _failed).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  — {detail}" if detail else ""))


def req(method, path, body=None, token=None, raw_body=False):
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
        "captcha": code, "captchaKey": cap["data"]["uuid"]})
    if status == 200 and res and res.get("data", {}).get("token"):
        return res["data"]["token"], res["data"]
    return None, res


def db():
    return psycopg2.connect(DSN)


def setup_fixture() -> int | None:
    """建「副总」角色 + 测试用户（幂等）"""
    conn = db()
    conn.autocommit = True
    cur = conn.cursor()

    # 1) 「副总」角色
    cur.execute("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code=%s AND deleted=0",
                (TENANT_ID, DEPUTY_CODE))
    row = cur.fetchone()
    if row:
        deputy_id = row[0]
    else:
        next_id = int(time.time() * 1000) * 1000 + 701
        cur.execute("""INSERT INTO sys_role
            (id, tenant_id, role_code, role_name, role_type, scope, data_scope, status, deleted,
             is_system, create_time, update_time, sort, remark)
            VALUES (%s,%s,%s,%s,NULL,'TENANT',0,0,0,0,now(),now(),900,'复合角色验收用')""",
            (next_id, TENANT_ID, DEPUTY_CODE, DEPUTY_NAME))
        deputy_id = next_id

    # 2) 测试用户（密码沿用 admin 的哈希 = admin123）
    cur.execute("SELECT id FROM sys_user WHERE username=%s", (TEST_USER,))
    row = cur.fetchone()
    if row:
        user_id = row[0]
    else:
        cur.execute("""INSERT INTO sys_user
            (id, tenant_id, username, phone, password, status, is_tenant_admin, deleted,
             create_time, update_time)
            SELECT %s,%s,%s,%s,password,1,false,0,now(),now() FROM sys_user WHERE username='admin'""",
            (int(time.time() * 1000) * 1000 + 702, TENANT_ID, TEST_USER, "13900000001"))
        cur.execute("SELECT id FROM sys_user WHERE username=%s", (TEST_USER,))
        user_id = cur.fetchone()[0]
        cur.execute("""INSERT INTO sys_user_tenant (id, user_id, tenant_id, status, is_default,
                        create_time, update_time)
                       VALUES (%s,%s,%s,1,true,now(),now())""",
                    (int(time.time() * 1000) * 1000 + 703, user_id, TENANT_ID))

    # 3) 把「副总」挂给测试用户
    cur.execute("DELETE FROM sys_user_role WHERE user_id=%s", (user_id,))
    cur.execute("""INSERT INTO sys_user_role (id, user_id, role_id, tenant_id, create_time)
                   VALUES (%s,%s,%s,%s,now())""",
                (int(time.time() * 1000) * 1000 + 704, user_id, deputy_id, TENANT_ID))

    # 4) 清掉该角色已有的继承关系（可重复跑）
    cur.execute("DELETE FROM sys_role_inheritance WHERE child_role_id=%s", (deputy_id,))
    cur.close()
    conn.close()
    return deputy_id, user_id


def role_id_of(code: str) -> int:
    conn = db()
    cur = conn.cursor()
    cur.execute("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code=%s AND deleted=0",
                (TENANT_ID, code))
    rid = cur.fetchone()[0]
    cur.close()
    conn.close()
    return rid


def own_permission_codes(role_id: int) -> set:
    conn = db()
    cur = conn.cursor()
    cur.execute("""SELECT DISTINCT p.permission_code FROM sys_role_permission rp
                   JOIN sys_permission p ON p.id = rp.permission_id
                   WHERE rp.role_id=%s AND p.deleted=0 AND p.status=0""", (role_id,))
    codes = {r[0] for r in cur.fetchall()}
    cur.close()
    conn.close()
    return codes


def effective_permissions(user_id: int) -> set:
    """复现 selectPermissionCodesByUserId 的取数（含继承展开）"""
    conn = db()
    cur = conn.cursor()
    cur.execute("""
        WITH RECURSIVE user_role_tree AS (
            SELECT ur.role_id AS role_id, 0 AS depth
            FROM sys_user_role ur
            INNER JOIN sys_role r ON r.id = ur.role_id AND r.deleted = 0 AND r.status = 0
            WHERE ur.user_id = %s
            UNION
            SELECT ri.parent_role_id, t.depth + 1
            FROM sys_role_inheritance ri
            INNER JOIN user_role_tree t ON ri.child_role_id = t.role_id
            INNER JOIN sys_role pr ON pr.id = ri.parent_role_id AND pr.deleted = 0 AND pr.status = 0
            WHERE t.depth < 32
        )
        SELECT DISTINCT p.permission_code
        FROM sys_permission p
        INNER JOIN sys_role_permission rp ON p.id = rp.permission_id
        INNER JOIN user_role_tree t ON t.role_id = rp.role_id
        WHERE p.deleted = 0 AND p.status = 0
    """, (user_id,))
    codes = {r[0] for r in cur.fetchall()}
    cur.close()
    conn.close()
    return codes


def main() -> int:
    print("=" * 72)
    print("① 租户超管 = 本租户内最高权限（同批交付的另一件事）")
    admin_token, admin_data = login(TENANT_ADMIN_USER, TENANT_ADMIN_PWD)
    check("租户超管登录", bool(admin_token), str(admin_data)[:140] if not admin_token else "")
    if not admin_token:
        return 1

    _, info = req("GET", "/api/auth/userinfo", token=admin_token)
    perms = set((info or {}).get("data", {}).get("permissions") or [])
    check("权限集合非空且达模块全集量级（约 1332）", len(perms) >= 1300, f"实得 {len(perms)}")
    check("含复合角色管理权限", "tenant-admin:role-inheritance:manage" in perms)
    check("不含平台码 system:menu:list（平台专属，租户不该有）",
          "system:menu:list" not in perms)

    print("\n② 复合角色：副总 = 业务经理 + 财务经理")
    deputy_id, user_id = setup_fixture()
    a_id, b_id = role_id_of(PARENT_A), role_id_of(PARENT_B)
    pa, pb = own_permission_codes(a_id), own_permission_codes(b_id)
    print(f"     销售主管权限 {len(pa)} 条，财务经理权限 {len(pb)} 条")

    # 配继承：「副总」继承两者
    s1, r1 = req("POST", f"/api/role-inheritance?parentRoleId={a_id}&childRoleId={deputy_id}",
                 token=admin_token)
    s2, r2 = req("POST", f"/api/role-inheritance?parentRoleId={b_id}&childRoleId={deputy_id}",
                 token=admin_token)
    check("接口设置继承关系（业务经理 → 副总）", s1 == 200, str(r1)[:120])
    check("接口设置继承关系（财务经理 → 副总）", s2 == 200, str(r2)[:120])

    eff = effective_permissions(user_id)
    check("有效权限包含业务经理的全部权限", pa.issubset(eff),
          f"缺 {len(pa - eff)} 条")
    check("有效权限包含财务经理的全部权限", pb.issubset(eff),
          f"缺 {len(pb - eff)} 条")
    check("并集语义（未引入其它角色的权限）", eff == (pa | pb),
          f"多出 {len(eff - (pa | pb))} 条")

    # 接口侧：继承后的权限合计
    s3, r3 = req("GET", f"/api/role-inheritance/permissions/{deputy_id}", token=admin_token)
    total = len((r3 or {}).get("data") or [])
    check("接口返回的继承后权限合计正确", s3 == 200 and total >= len(pa | pb),
          f"接口 {total} 条 / 期望 ≥ {len(pa | pb)}")

    print("\n③ 环检测（配了要能拦住，否则鉴权会栈溢出）")
    s4, r4 = req("POST", f"/api/role-inheritance?parentRoleId={deputy_id}&childRoleId={a_id}",
                 token=admin_token)
    check("反向继承被拒（避免成环）", s4 >= 400, f"HTTP {s4} {str(r4)[:120]}")
    s5, r5 = req("POST", f"/api/role-inheritance?parentRoleId={deputy_id}&childRoleId={deputy_id}",
                 token=admin_token)
    check("继承自身被拒", s5 >= 400, f"HTTP {s5}")

    print("\n④ 清理测试夹具（保留真实的复合角色能力，不留脏数据）")
    conn = db()
    conn.autocommit = True
    cur = conn.cursor()
    cur.execute("DELETE FROM sys_role_inheritance WHERE child_role_id=%s", (deputy_id,))
    cur.execute("DELETE FROM sys_user_role WHERE user_id=%s", (user_id,))
    cur.execute("DELETE FROM sys_user_tenant WHERE user_id=%s", (user_id,))
    cur.execute("DELETE FROM sys_user WHERE id=%s", (user_id,))
    cur.execute("DELETE FROM sys_role WHERE id=%s", (deputy_id,))
    cur.close()
    conn.close()
    check("测试夹具已清理", True)

    print("\n" + "=" * 72)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
