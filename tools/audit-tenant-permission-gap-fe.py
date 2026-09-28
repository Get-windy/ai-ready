# -*- coding: utf-8 -*-
"""
前后端 join：找出「前端会调、后端要 system:* 权限、而租户管理员没有」的接口

判定思路：
  后端接口(路径 → 所需 system:* 权限码)
  ⋈ 前端 pc-admin 源码里出现的请求路径
  − TENANT_ADMIN 实际持有的码
= 租户侧一定会撞 403 的接口清单（这才是需要归层/授权的真实缺口）

用法:
    python tools/audit-tenant-permission-gap-fe.py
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
# 前端：request.get('/x') / request.post(`/x`) / url: '/x'
FE_CALL_RE = re.compile(r"""(?:request\.(?:get|post|put|delete|patch)\(\s*|url:\s*)['"`](/[A-Za-z0-9_\-/{}$.:]*)['"`]""")


def norm(p: str) -> str:
    """归一化路径：去掉 /api 前缀、去掉模板变量与查询串、去尾斜杠"""
    p = p.strip()
    p = re.sub(r"\?.*$", "", p)
    p = re.sub(r"\$\{[^}]*\}", "{v}", p)
    p = re.sub(r"\{[^}]*\}", "{v}", p)
    p = re.sub(r"^/api", "", p)
    return p.rstrip("/") or "/"


def scan_backend(root: pathlib.Path):
    """路径(归一化) → 权限码

    ⚠️ 注解必须**只在上一个 mapping 与当前 mapping 之间**找。
    早先的写法是「往上取 400 字符内最近的 @SaCheckPermission」，会跨方法捞到
    上一个方法的注解 —— 实测把 `/dict/item/code/{v}`、`/config/value-options`
    这两个**本来免权限**的接口误判成需要 system:dict:list / system:config:list，
    整个缺口清单因此虚高。见记忆「端点/死代码扫描的三个必然误判」。
    """
    out = {}
    for f in root.rglob("*.java"):
        if "target" in f.parts:
            continue
        txt = f.read_text(encoding="utf-8", errors="ignore")
        if "@RestController" not in txt:
            continue
        cm = CLASS_RE.search(txt)
        base = cm.group(1) if cm else ""
        prev_end = 0
        for m in CTRL_RE.finditer(txt):
            head = txt[prev_end:m.start()]          # 只取本方法自己的注解块
            prev_end = m.end()
            perms = PERM_RE.findall(head)
            perm = perms[-1] if perms else None
            if not perm or not perm.startswith("system:"):
                continue
            full = norm(base.rstrip("/") + "/" + m.group(2).lstrip("/"))
            # key 带上 HTTP 方法：同一路径的 GET / PUT 注解往往不同
            # （如 `/tenant/current`：GET 免权限、PUT 要 set:company-info:save），
            # 只用路径做 key 会互相覆盖、把免权限的 GET 误报成需要平台码。
            out.setdefault((m.group(1).upper(), full), (perm, str(f).replace("\\", "/")))
    return out


def scan_frontend(root: pathlib.Path):
    """前端引用到的接口路径（归一化）"""
    used = collections.defaultdict(set)
    for f in list(root.rglob("*.vue")) + list(root.rglob("*.ts")):
        if "node_modules" in f.parts:
            continue
        txt = f.read_text(encoding="utf-8", errors="ignore")
        for m in FE_CALL_RE.finditer(txt):
            used[norm(m.group(1))].add(str(f).replace("\\", "/").split("src/")[-1])
    return used


def main() -> int:
    backend = scan_backend(pathlib.Path("backend"))
    frontend = scan_frontend(pathlib.Path("frontend/apps/pc-admin/src"))
    print(f"后端要求 system:* 的接口 {len(backend)} 个；前端引用的接口路径 {len(frontend)} 个")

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

    hits = collections.defaultdict(lambda: {"apis": [], "pages": set()})
    for (method, path), (perm, src) in backend.items():
        if perm in held:
            continue
        if path in frontend:
            hits[perm]["apis"].append(f"{method} {path}")
            hits[perm]["pages"] |= frontend[path]

    if not hits:
        print("\n没有发现「前端在用但租户管理员无权限」的 system:* 接口")
        return 0

    print(f"\n### 租户侧会撞 403 的接口：{sum(len(v['apis']) for v in hits.values())} 个，"
          f"涉及 {len(hits)} 个权限码\n")
    for perm in sorted(hits, key=lambda p: -len(hits[p]["apis"])):
        v = hits[perm]
        print(f"{perm}  —  {len(v['apis'])} 个接口")
        for a in v["apis"][:6]:
            print(f"     {a}")
        pages = sorted(v["pages"])[:4]
        if pages:
            print(f"     调用页面: {', '.join(pages)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
