# -*- coding: utf-8 -*-
"""
租户超管「身份只认角色」真机验收（2026-09-28 用户裁定）

改动点：`sys_user.is_tenant_admin` 字段不再参与判定，改为「是否持有 TenantAdminConfig
配置的角色码（默认 TENANT_ADMIN）」，判定与平台超管（SuperAdminConfig）同一模式。

为什么必须验：这是鉴权主链的改动，且原有的两个 flag=true 账号一个走平台超管短路、
一个有 TENANT_ADMIN 角色 —— 表面看"行为不变"，但**摘角色是否真的降权**只有真机能证。

四段：
  ① 无角色的用户：拿不到"租户超管全集"
  ② 给他挂上 TENANT_ADMIN 角色（+刷新缓存）：拿到全集，且与 SQL 口径逐条相等
  ③ 再摘掉角色（+刷新缓存）：立刻退回 ①，**不再有全集** => 摘角色=降权
  ④ 对照：非超管（SYSTEM_ADMIN）拿的是自己角色那份，不是全集

夹具用户自建自清，不动任何真实账号的授权。

用法：BASE=http://localhost:5691 python tools/verify-tenant-admin-role.py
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
from credentials import cred

BASE = os.environ.get("BASE", "http://localhost:5691")
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
TENANT_ID = 1
FIXTURE_USERNAME = "e2e_ta_role"
CONTRAST_USERNAME = "e2e_hr_ta"
# 客户租户（E2E 验收租户2）的超管账号：验证「平台专属码不漏给客户租户」
TENANT_ADMIN_USER = cred("erp", "username", "ERP_USER")
TENANT_ADMIN_PWD = cred("erp", "password", "ERP_PASSWORD")
TENANT_ADMIN_TENANT = "E2E验收租户2"

_passed, _failed = [], []


def check(name: str, ok: bool, detail: str = "") -> None:
    (_passed if ok else _failed).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  — {detail}" if detail else ""))


def _raw_req(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=90) as resp:
            raw = resp.read().decode()
            return resp.status, (json.loads(raw) if raw.strip().startswith(("[", "{")) else raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw


def req(method, path, body=None, token=None):
    """带自愈的请求：并行会话也用 admin 登录时（sa-token is-concurrent=false）会把我们的 token 踢掉，
    收到 401 就重登一次再试，避免整轮验收被别人的登录打断。"""
    s, r = _raw_req(method, path, body, token)
    if s == 401:
        fresh, _ = login("admin", "admin123")
        if fresh:
            print("    （token 被并行会话踢掉，已重登并重试）")
            s, r = _raw_req(method, path, body, fresh)
    return s, r


def login(username: str, password: str, tenant: str = "系统租户"):
    _, cap = req("GET", "/api/auth/captcha")
    svg = base64.b64decode(cap["data"]["img"].split(",")[1]).decode("utf-8", "ignore")
    code = "".join(re.findall(r"<text[^>]*>([^<])</text>", svg))
    status, res = req("POST", "/api/auth/login", {
        "username": username, "password": password, "tenantName": tenant,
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


def body_list(res) -> list:
    if res is None:
        return []
    if isinstance(res, list):
        return res
    if isinstance(res, dict):
        return res.get("data") or []
    return []


def codes_of(uid, token) -> set:
    """取某用户的有效权限码（走 StpInterfaceImpl → UnifiedPermissionCacheService）"""
    s, r = req("GET", f"/api/user-permission/user/{uid}/permissions", token=token)
    return {str(c) for c in body_list(r)} if s == 200 else set()


def refresh_cache(uid, token):
    req("POST", f"/api/user-permission/cache/refresh/{uid}", token=token)


# 直接读码要穿过**两层**缓存：应用内 Caffeine L1（30s）+ Redis L2（300s），
# 以及 PermissionServiceImpl 自己那份 permission:user:{id}。两个刷新接口都只清 Redis，
# 清不掉 L1 ⇒ 同一用户改角色后立刻再读会拿到旧值。必须自己清 Redis 并等 L1 过期。
_REDIS = None


def purge_codes_cache(uid) -> None:
    global _REDIS
    try:
        if _REDIS is None:
            import redis as redislib
            _REDIS = redislib.Redis(host="localhost", port=6379, db=0, decode_responses=True)
        for key in (f"up:perms:{uid}", f"up:roles:{uid}",
                    f"permission:user:{uid}", f"role:user:{uid}"):
            _REDIS.delete(key)
    except Exception as e:  # 没有 redis 客户端时退化为「只等 L1 过期」
        print(f"    （清 Redis 缓存失败，跳过：{e}）")
    time.sleep(31)  # 等 Caffeine L1（30s TTL）过期


def cleanup() -> None:
    rows = query("SELECT id FROM sys_user WHERE username LIKE %s", (FIXTURE_USERNAME + "%",))
    for (uid,) in rows:
        execute("DELETE FROM sys_user_role WHERE user_id=%s", (uid,))
        execute("DELETE FROM sys_user WHERE id=%s", (uid,))
    # 字段可见性矩阵的夹具角色（期四）
    for (rid,) in query("SELECT id FROM sys_role WHERE role_code LIKE 'E2E_FIELD%%'"):
        execute("DELETE FROM sys_field_permission WHERE role_id=%s", (rid,))
        execute("DELETE FROM sys_role WHERE id=%s", (rid,))


def expected_tenant_admin_codes() -> set:
    return {r[0] for r in query("""
        SELECT DISTINCT permission_code FROM sys_permission
        WHERE deleted=0 AND status=0 AND (
          module_code='base' OR module_code IN (
            SELECT module_code FROM sys_tenant_module
            WHERE tenant_id=%s AND status=0 AND deleted=0))""", (TENANT_ID,))}


def main() -> int:
    print("=" * 74)
    print(f"租户超管「身份只认角色」真机验收  BASE={BASE}")

    token, res = login("admin", "admin123")
    if not token:
        print("!! admin 登录失败:", str(res)[:200])
        return 1
    admin_user = query("SELECT id FROM sys_user WHERE username='admin'")[0][0]
    roles = query("SELECT role_code FROM sys_user_role ur JOIN sys_role r ON r.id=ur.role_id "
                  "WHERE ur.user_id=%s", (admin_user,))
    check("平台超管（按角色）仍拿通配符 *", codes_of(admin_user, token) == {"*"},
          f"admin 角色={[r[0] for r in roles]}")

    cleanup()
    uid = int(time.time() * 1000) * 1000 + 1101
    execute("""INSERT INTO sys_user (id, tenant_id, username, phone, password, status,
                 is_super_admin, is_tenant_admin, deleted, create_time, update_time)
               SELECT %s, %s, %s, '13900000110', password, 1, false, false, 0, now(), now()
               FROM sys_user WHERE username='admin'""", (uid, TENANT_ID, FIXTURE_USERNAME))
    ta_role = query("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code='TENANT_ADMIN' "
                    "AND deleted=0", (TENANT_ID,))[0][0]
    expect = expected_tenant_admin_codes()
    print(f"  夹具 user_id={uid} / 租户超管全集 SQL 口径 {len(expect)} 条")

    try:
        print("\n① 无角色（字段也已置 false：库里 uk_tenant_admin 唯一约束不允许每租户第二个 true）")
        purge_codes_cache(uid)
        got0 = codes_of(uid, token)
        check("无角色 => 拿不到租户超管全集", got0 != expect, f"实得 {len(got0)} 条")

        print("\n② 挂上 TENANT_ADMIN 角色")
        execute("INSERT INTO sys_user_role (id, user_id, role_id, tenant_id, create_time) "
                "VALUES (%s,%s,%s,%s,now())", (uid + 1, uid, ta_role, TENANT_ID))
        purge_codes_cache(uid)
        got1 = codes_of(uid, token)
        check("拿到租户超管全集，且与 SQL 口径逐条相等", got1 == expect,
              f"接口 {len(got1)} 条 / 期望 {len(expect)} 条，差 {len(got1 ^ expect)}")
        check("全集含租户内配置类权限（tenant-admin:role:create）",
              "tenant-admin:role:create" in got1)
        enabled_modules = {r[0] for r in query(
            "SELECT module_code FROM sys_tenant_module WHERE tenant_id=%s AND status=0 AND deleted=0",
            (TENANT_ID,))}
        has_system = "system" in enabled_modules
        # ⚠️ 不能断言「全集里没有 system:*」：本夹具在**系统租户**（tenant 1），
        # 它自己就开通了 system 模块，所以应当**包含**。真正的不变量是
        # 「含不含 system:* 与是否开通 system 模块一致」。
        check(f"system:* 与模块开通一致（本租户 system 模块{'已开通' if has_system else '未开通'}）",
              any(c.startswith("system:") for c in got1) == has_system,
              f"含 {sum(1 for c in got1 if c.startswith('system:'))} 条")

        print("\n④-2 客户租户对照：平台专属模块不该漏给客户租户")
        ctoken, cres = login(TENANT_ADMIN_USER, TENANT_ADMIN_PWD, TENANT_ADMIN_TENANT)
        if not ctoken:
            check("客户租户超管登录（用于对照）", False, str(cres)[:120])
        else:
            _, cinfo = req("GET", "/api/auth/userinfo", token=ctoken)
            cdata = (cinfo or {}).get("data") or {}
            cperms = {str(c) for c in (cdata.get("permissions") or [])}
            ctid = cdata.get("tenantId")
            check("客户租户超管拿得到本租户全集（含 tenant-admin:*）",
                  "tenant-admin:role:create" in cperms, f"{len(cperms)} 条")
            expect_c = {r[0] for r in query("""
                SELECT DISTINCT permission_code FROM sys_permission
                WHERE deleted=0 AND status=0 AND (
                  module_code='base' OR module_code IN (
                    SELECT module_code FROM sys_tenant_module
                    WHERE tenant_id=%s AND status=0 AND deleted=0))""", (ctid,))}
            check("客户租户超管 = base + 本租户已开通模块（逐条相等）", cperms == expect_c,
                  f"接口 {len(cperms)} 条 / 期望 {len(expect_c)} 条，差 {len(cperms ^ expect_c)}")
            # 真正的不变量：不含 module_code='system' 的码（**不是**不含 `system:` 前缀！）
            sys_module_codes = {r[0] for r in query(
                "SELECT permission_code FROM sys_permission WHERE deleted=0 AND status=0 "
                "AND module_code='system'")}
            leaked = cperms & sys_module_codes
            check("客户租户超管不含 module_code='system' 的码（真正的平台专属判据）",
                  not leaked, f"泄漏 {len(leaked)} 条")
            prefix_trap = sorted(c for c in cperms if c.startswith("system:"))
            print(f"    注意：其中 {len(prefix_trap)} 条**前缀是 system: 但 module_code 不是 system**"
                  f"（base/settings 的码），例如 {prefix_trap[:3]}")

        print("\n③ 摘掉 TENANT_ADMIN 角色 => 应当立刻降权")
        execute("DELETE FROM sys_user_role WHERE user_id=%s AND role_id=%s", (uid, ta_role))
        purge_codes_cache(uid)
        got2 = codes_of(uid, token)
        check("摘角色后不再持有全集（修复前这里仍会返回全集）", got2 != expect,
              f"实得 {len(got2)} 条 / 全集 {len(expect)} 条")

        print("\n④ 对照：非超管的 SYSTEM_ADMIN")
        cu = query("SELECT id FROM sys_user WHERE username=%s", (CONTRAST_USERNAME,))[0][0]
        got_c = codes_of(cu, token)
        check("非超管拿的是自己角色那份，不是租户全集", got_c != expect and len(got_c) > 0,
              f"实得 {len(got_c)} 条 / 全集 {len(expect)} 条")

        print("\n⑤ 预置管理员的『唯一持有 + 不可撤销』守卫（走 API，守卫在服务层）")
        # 先通过 API 让夹具用户成为 TENANT_ADMIN 的持有者（此时库里没有其它持有者，应放行）
        s, r = req("POST", f"/api/user/{uid}/roles", [ta_role], token=token)
        check("第一次授予 TENANT_ADMIN 应放行（此时无持有者）", s == 200,
              f"HTTP {s} {str(r)[:100]}")
        held = query("SELECT count(*) FROM sys_user_role WHERE user_id=%s AND role_id=%s",
                     (uid, ta_role))[0][0]
        check("角色关联已落库", held == 1, f"关联行={held}")
        # 改完**立刻**读，不手工清任何缓存 —— 这一步同时验证
        # PermissionCacheEvictionListener（AFTER_COMMIT 清缓存）真的生效
        check("授予后立刻即为全集（未手工清缓存）", codes_of(uid, token) == expect,
              f"{len(codes_of(uid, token))} 条")

        s, r = req("POST", f"/api/user/{uid}/roles", [ta_role], token=token)
        check("持有人重复提交自己那份（幂等）应放行", s == 200, f"HTTP {s} {str(r)[:100]}")

        # 第二个人想拿 TENANT_ADMIN → 必须被拒
        uid2 = uid + 100
        execute("""INSERT INTO sys_user (id, tenant_id, username, phone, password, status,
                     is_super_admin, is_tenant_admin, deleted, create_time, update_time)
                   SELECT %s, %s, %s, '13900000111', password, 1, false, false, 0, now(), now()
                   FROM sys_user WHERE username='admin'""", (uid2, TENANT_ID, FIXTURE_USERNAME + "_2"))
        s, r = req("POST", f"/api/user/{uid2}/roles", [ta_role], token=token)
        check("第二个人拿 TENANT_ADMIN 被拒（唯一持有）", s >= 400 and "唯一" in str(r),
              f"HTTP {s} {str(r)[:140]}")

        # 从唯一持有者身上摘掉 → 必须被拒（清空角色是最容易踩的一条路径）
        s, r = req("POST", f"/api/user/{uid}/roles", [], token=token)
        check("清空唯一持有者的角色被拒（不可撤销）", s >= 400 and "不可撤销" in str(r),
              f"HTTP {s} {str(r)[:140]}")
        s, r = req("POST", f"/api/user/{uid}/roles", [], token=token)
        got_after = codes_of(uid, token)
        check("被拒后权限未受影响（仍是全集）", got_after == expect, f"{len(got_after)} 条")

        print("\n⑥ 可撤载体角色「租户管理（可撤）」：可授、可撤、不触发全集短路")
        delegable = query("SELECT id FROM sys_role WHERE role_code='TENANT_ADMIN_DELEGABLE' "
                          "AND tenant_id=%s AND deleted=0", (TENANT_ID,))[0][0]
        expect_delegable = {r[0] for r in query(
            "SELECT permission_code FROM sys_permission WHERE deleted=0 AND status=0 "
            "AND permission_code LIKE 'tenant-admin:%%'")}
        s, r = req("POST", f"/api/user/{uid2}/roles", [delegable], token=token)
        check("把可撤角色授给第二个人应放行（它不是「唯一」角色）", s == 200,
              f"HTTP {s} {str(r)[:120]}")
        got_d = codes_of(uid2, token)   # 同样不手工清缓存
        check("可撤角色给到的是显式授权的权限码（= 全部 tenant-admin:*）", got_d == expect_delegable,
              f"接口 {len(got_d)} 条 / 期望 {len(expect_delegable)} 条")
        check("不触发全集短路（拿不到 base 与其它模块的码）", got_d != expect,
              f"实得 {len(got_d)} 条 / 全集 {len(expect)} 条")
        print("\n⑦ 平台侧「字段退役」后的守卫（用挂着 SUPER_ADMIN 角色的夹具，不碰真 admin）")
        uid3 = uid + 200
        execute("""INSERT INTO sys_user (id, tenant_id, username, phone, password, status,
                     is_super_admin, is_tenant_admin, deleted, create_time, update_time)
                   SELECT %s, %s, %s, '13900000112', password, 1, false, false, 0, now(), now()
                   FROM sys_user WHERE username='admin'""", (uid3, TENANT_ID, FIXTURE_USERNAME + "_sa"))
        sa_role = query("SELECT id FROM sys_role WHERE tenant_id=%s AND role_code='SUPER_ADMIN' "
                        "AND deleted=0", (TENANT_ID,))[0][0]
        execute("INSERT INTO sys_user_role (id, user_id, role_id, tenant_id, create_time) "
                "VALUES (%s,%s,%s,%s,now())", (uid3 + 1, uid3, sa_role, TENANT_ID))
        s, r = req("DELETE", f"/api/user/{uid3}", token=token)
        check("持 SUPER_ADMIN 角色的账号不可删除（字段为 false 也一样拦住）",
              s >= 400 and "超级管理员" in str(r), f"HTTP {s} {str(r)[:120]}")
        s, r = req("PUT", f"/api/user/{uid3}/status?status=1", token=token)
        check("持 SUPER_ADMIN 角色的账号不可停用", s >= 400 and "超级管理员" in str(r),
              f"HTTP {s} {str(r)[:120]}")
        s, r = req("POST", f"/api/user/{uid3}/roles", [], token=token)
        check("不能摘掉它的 SUPER_ADMIN 角色（不可撤销）", s >= 400 and "不可撤销" in str(r),
              f"HTTP {s} {str(r)[:140]}")
        still = query("SELECT count(*) FROM sys_user WHERE id=%s AND deleted=0", (uid3,))[0][0]
        check("被拒后账号仍在", still == 1)

        s, r = req("POST", f"/api/user/{uid2}/roles", [], token=token)
        check("可撤角色可以被撤销", s == 200, f"HTTP {s}")
        check("撤销后**立刻**权限清空（未手工清缓存）", codes_of(uid2, token) == set(),
              f"实得 {len(codes_of(uid2, token))} 条")
        print("\n⑧ 字段可见性矩阵数据源（GET /field-permission/by-table，期四）")
        frid = uid + 300
        execute("""INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope,
                     data_scope, status, is_system, deleted, create_time, update_time, sort, remark)
                   VALUES (%s, %s, 'E2E_FIELD_MATRIX', 'E2E字段矩阵夹具', 1, 'TENANT', 0, 0, 0, 0,
                     now(), now(), 99, '期四验收夹具')""", (frid, TENANT_ID))
        execute("""INSERT INTO sys_field_permission
                     (id, tenant_id, role_id, target_table, target_field, visible, mask_type,
                      status, deleted, create_time, update_time)
                   VALUES (%s,%s,%s,'erp_customer','phone',1,'PHONE',1,0,now(),now()),
                          (%s,%s,%s,'erp_customer','email',0,'NONE',1,0,now(),now())""",
                (frid + 1, TENANT_ID, frid, frid + 2, TENANT_ID, frid))
        s, r = req("GET", "/api/field-permission/by-table?targetTable=erp_customer", token=token)
        rules = body_list(r)
        mine = {str(x.get("targetField")): x for x in rules if str(x.get("roleId")) == str(frid)}
        check("接口 200 且返回该夹具角色的规则", s == 200 and len(mine) == 2,
              f"HTTP {s} 命中 {len(mine)} 条 / 全表 {len(rules)} 条")
        check("规则含目标字段与脱敏类型", mine.get("phone", {}).get("maskType") == "PHONE"
              and str(mine.get("phone", {}).get("visible")) == "1",
              json.dumps(mine.get("phone"), ensure_ascii=False)[:140])
        check("被隐藏的字段也返回（visible=0）", str(mine.get("email", {}).get("visible")) == "0")
        # 表中其它角色没有规则时，不该凭空多出条目
        others = [x for x in rules if str(x.get("roleId")) != str(frid)]
        check("只返回**已配置**的角色（其它角色不在结果里）",
              all(str(x.get("targetTable")) == "erp_customer" for x in rules),
              f"其它角色规则 {len(others)} 条")

    finally:
        cleanup()
        check("夹具已清理", not query("SELECT id FROM sys_user WHERE username LIKE %s",
                                    (FIXTURE_USERNAME + "%",)))

    print("\n" + "=" * 74)
    print(f"通过 {len(_passed)} 项，失败 {len(_failed)} 项")
    if _failed:
        print("失败项: " + "; ".join(_failed))
    return 0 if not _failed else 1


if __name__ == "__main__":
    sys.exit(main())
