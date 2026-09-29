# -*- coding: utf-8 -*-
"""角色状态诊断（**只读**）—— 2026-09-29 由「一次性写入脚本」改造而来。

## 为什么要改

原文件正文只有一条语句：

    UPDATE sys_role SET status = 1 WHERE deleted = 0

它的注释写的是「更新所有角色的状态为1（启用）」，但本仓 `sys_role.status` 的口径是
**0 = 启用/正常**（依据：`AGENTS.md`「状态字段规范」是 1=启用，但 `sys_role` 是**反例** ——
`SysUserMapper.xml#selectRoleCodesByUserId` 等取值路径写的是 `r.status = 0`，且
`views/system/role/index.vue` 的启停开关发的是「启用 → 0」）。
⇒ 这条语句的实际效果是**把所有角色禁用**（devdb 实测 34 行全为 0，跑一次角色权限全线失效）。

同目录 `execute_fix_user_role_status.py` 曾犯同类错误（且还多写坏字典表），已于同日一并改为只读诊断。

## 现在做什么

只打印 `sys_role.status` 的分布与「非启用」的行，供排查用。**不写任何数据**：
连接后立即 `set_session(readonly=True)`，由 PostgreSQL 在会话层面拒绝写操作 ——
这样即便后续有人往本文件里加语句，也**不可能**再出现「跑一次禁用全部角色」。

用法：python scripts/dev/backend/sql/fix_role_status.py
"""
import os

import psycopg2

# 口径：sys_role 的 0 = 启用（与 sys_user 的 1 = 启用相反），见文件头注释
ROLE_ENABLED_VALUE = 0


def main():
    conn = psycopg2.connect(
        host=os.environ.get("DB_HOST", "localhost"),
        port=int(os.environ.get("DB_PORT", "5432")),
        database=os.environ.get("DB_NAME", "devdb"),
        user=os.environ.get("DB_USER", "devuser"),
        password=os.environ.get("DB_PASSWORD", "devuser123"),
    )
    try:
        # 只读会话：PostgreSQL 层面拒绝一切写操作
        conn.set_session(readonly=True)
        cursor = conn.cursor()

        print("sys_role 状态诊断（只读，不会修改任何数据）")
        print("口径：status = %d 为「启用/正常」\n" % ROLE_ENABLED_VALUE)

        cursor.execute(
            "SELECT status, count(*) FROM sys_role WHERE deleted = 0 GROUP BY status ORDER BY status"
        )
        dist = cursor.fetchall()
        if not dist:
            print("  （无未删除的角色行）")
        for status, cnt in dist:
            mark = "" if status == ROLE_ENABLED_VALUE else "   <-- 非启用"
            print("  status=%s  %d 行%s" % (status, cnt, mark))

        cursor.execute(
            "SELECT id, role_name, role_code, status FROM sys_role "
            "WHERE deleted = 0 AND status IS DISTINCT FROM %s ORDER BY id",
            (ROLE_ENABLED_VALUE,),
        )
        abnormal = cursor.fetchall()
        print("\n非启用角色共 %d 个：" % len(abnormal))
        for rid, name, code, status in abnormal:
            print("  id=%s  %s(%s)  status=%s" % (rid, name, code, status))

        print("\n诊断完成。本脚本只读，未对任何表执行写操作。")
        cursor.close()
    finally:
        conn.close()


if __name__ == "__main__":
    main()
