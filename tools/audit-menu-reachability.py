# -*- coding: utf-8 -*-
"""菜单可达性审计：逐条菜单复刻前端 getComponent 的完整回退链，判断点击后是否白屏。

背景：前端 dynamicRoutes.ts 的 getComponent 会依次尝试
    componentMap[n] → componentMap[n+'/index'] → componentMap[n 去 /index] → Vite 动态 import 兜底
前三级命中就正常渲染；掉到第四级且文件不存在时，页面渲染
「页面组件未找到: xxx」—— 用户看到的就是白屏。

本脚本对**全部** sys_menu 逐条检查：
  · menuType=1（页面菜单）→ 必须能解析 `component`
  · display_mode=1 → 必须能解析 `list_path`
并把「解析结果 ≠ 期望文件」的列出来。

用法：python tools/audit-menu-reachability.py
"""
from __future__ import annotations

import io
import os
import re
import sys

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8")

ROUTES_TS = r"I:\AI-Ready\frontend\apps\pc-admin\src\router\dynamicRoutes.ts"
VIEWS_DIR = r"I:\AI-Ready\frontend\apps\pc-admin\src\views"
DSN = "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb"


def load_component_map() -> dict[str, str]:
    src = open(ROUTES_TS, encoding="utf-8").read()
    pairs = re.findall(
        r"^\s*'([^']+)':\s*\(\)\s*=>\s*import\('@/views/([^']+)'\)", src, re.M
    )
    return {k: v for k, v in pairs}


def norm(c: str | None) -> str:
    if not c:
        return ""
    c = c.replace(chr(92), "/")
    c = re.sub(r"^views/", "", c)
    c = re.sub(r"^/", "", c)
    c = re.sub(r"\.vue$", "", c)
    return c


def resolve(target: str | None, cmap: dict[str, str]) -> tuple[str, str]:
    """复刻 getComponent，返回 (views 下相对文件路径, 命中级别)。"""
    n = norm(target)
    if not n:
        return "", "空"
    if n in cmap:
        return cmap[n], "① 精确"
    if n + "/index" in cmap:
        return cmap[n + "/index"], "② +/index"
    if n.endswith("/index") and n[: -len("/index")] in cmap:
        return cmap[n[: -len("/index")]], "③ 去 /index"
    if "/" in n:
        return f"{n}/index.vue", "④ 兜底（拼 /index.vue）"
    return f"{n}.vue", "④ 兜底（拼 .vue）"


def main() -> None:
    cmap = load_component_map()
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute(
        "select id, menu_name, menu_type, path, component, list_path, display_mode, "
        "visible, status, parent_id, client_type from sys_menu where deleted=0 "
        "order by client_type, parent_id, sort"
    )
    rows = cur.fetchall()
    byid = {r[0]: r for r in rows}

    def chain(mid):
        out, seen, cid = [], set(), mid
        while cid and cid in byid and cid not in seen:
            seen.add(cid)
            out.append(byid[cid])
            cid = byid[cid][9]
        return list(reversed(out))

    broken, fallback_ok, mismatched = [], [], []

    for r in rows:
        mid, name, mtype, path, comp, lp, dm, vis, st, _pid, ctype = r
        if mtype == 1 and comp:
            f, lvl = resolve(comp, cmap)
            exists = os.path.exists(os.path.join(VIEWS_DIR, f)) if f else False
            if not exists:
                broken.append(("component", r, comp, f, lvl))
            elif lvl.startswith("④"):
                fallback_ok.append(("component", r, comp, f, lvl))
            # 组件与菜单 path 语义不一致：path 在 componentMap 里有映射，但指向别的文件
            pn = norm(path)
            if pn and pn in cmap and cmap[pn] != f:
                mismatched.append((r, comp, f, path, cmap[pn]))

        if dm == 1 and lp:
            f, lvl = resolve(lp, cmap)
            exists = os.path.exists(os.path.join(VIEWS_DIR, f)) if f else False
            if not exists:
                broken.append(("list_path", r, lp, f, lvl))
            elif lvl.startswith("④"):
                fallback_ok.append(("list_path", r, lp, f, lvl))

    print(f"菜单总数: {len(rows)}（componentMap 条目 {len(cmap)}）\n")

    print("=== ① 解析失败 → 点进去白屏（真问题）===")
    for kind, r, val, f, lvl in broken:
        mid, name, mtype, path = r[0], r[1], r[2], r[3]
        parents = " > ".join(c[1] for c in chain(mid)[:-1])
        print(f"  [{kind}] 菜单 {mid} {name}（{parents}）")
        print(f"      值={val}  →  解析为 views/{f}  →  文件不存在  [{lvl}]")
    print(f"  数量: {len(broken)}\n")

    print("=== ② 走了 Vite 动态 import 兜底（当前能跑，但属未登记，建议补 componentMap）===")
    for kind, r, val, f, lvl in fallback_ok:
        print(f"  [{kind}] 菜单 {r[0]} {r[1]}: {val} → views/{f}")
    print(f"  数量: {len(fallback_ok)}\n")

    print("=== ③ component 字段与菜单 path 指向不同文件（语义可疑）===")
    for r, comp, f_comp, path, f_path in mismatched:
        print(f"  菜单 {r[0]} {r[1]}: path={path} → {f_path}")
        print(f"      component={comp} → {f_comp}")
    print(f"  数量: {len(mismatched)}")


if __name__ == "__main__":
    main()
