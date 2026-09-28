# -*- coding: utf-8 -*-
"""
盘点「租户管理员在本租户里会用到、却缺少权限码」的接口（只读）

背景：`system:*` 前缀的权限码默认归 system 模块，而 system 模块按 V11.455.0 口径
只开给系统租户。但有一部分 `system:*` 接口其实是**租户自己要用**的
（判断本租户开通了哪些模块、给自己租户的角色配菜单…），租户管理员一调就 403。

本脚本把「后端要求 system:* 的接口」与「TENANT_ADMIN 实际持有的码」做差集，
输出需要归层/授权的清单。

用法:
    python tools/audit-tenant-permission-gap.py
"""
from __future__ import annotations

import collections
import pathlib
import re
import sys

import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

CTRL_RE = re.compile(r'@(Get|Post|Put|Delete|Patch)Mapping\(\s*(?:value\s*=\s*)?"([^"]*)"')
CLASS_RE = re.compile(r'@RequestMapping\(\s*(?:value\s*=\s*)?"([^"]*)"')
PERM_RE = re.compile(r'@SaCheckPermission\(\s*(?:value\s*=\s*)?"([^"]+)"')

# 这些 perm 前缀属于「平台自用」，出现在租户页面调用清单里也不算缺口，单独列出供人工判断
PLATFORM_ONLY_HINT = (
    "system:tenant:create", "system:tenant:delete", "system:tenant:approve",
    "system:dev:", "system:permission:", "system:role:grant", "system:backup",
)


def scan_backend(root: pathlib.Path):
    out = []
    for f in root.rglob("*.java"):
        if "target" in f.parts:
            continue
        txt = f.read_text(encoding="utf-8", errors="ignore")
        if "@RestController" not in txt:
            continue
        cm = CLASS_RE.search(txt)
        base = cm.group(1) if cm else ""
        for m in CTRL_RE.finditer(txt):
            head = txt[max(0, m.start() - 400):m.start()]
            perms = PERM_RE.findall(head)
            out.append((str(f).replace("\\", "/"), m.group(1), base, m.group(2),
                        perms[-1] if perms else None))
    return out


def main() -> int:
    api = scan_backend(pathlib.Path("backend"))
    system_api = [a for a in api if a[4] and a[4].startswith("system:")]
    print(f"控制器接口 {len(api)} 个；要求 system:* 的 {len(system_api)} 个")

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute("""
        SELECT DISTINCT p.permission_code
          FROM sys_role_permission rp
          JOIN sys_role r ON r.id = rp.role_id
          JOIN sys_permission p ON p.id = rp.permission_id
         WHERE r.role_code = 'TENANT_ADMIN' AND r.tenant_id = 1
    """)
    held = {r[0] for r in cur.fetchall()}
    cur.close()
    conn.close()

    missing = collections.defaultdict(list)
    for f, method, base, path, perm in system_api:
        if perm in held:
            continue
        full = (base.rstrip("/") + "/" + path.lstrip("/")).rstrip("/")
        missing[perm].append(f"{method} {full}   [{f}]")

    print(f"\nTENANT_ADMIN 未持有的 system:* 码 {len(missing)} 个：\n")
    for perm in sorted(missing):
        tag = "  (平台自用？人工确认)" if perm.startswith(PLATFORM_ONLY_HINT) else ""
        print(f"{perm}  —  {len(missing[perm])} 个接口{tag}")
        for item in missing[perm][:3]:
            print(f"     {item}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
