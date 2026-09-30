# -*- coding: utf-8 -*-
"""双入口菜单（display_mode=1）体检脚本。

核对 sys_menu 里所有双入口菜单，**完整模拟**前端 dynamicRoutes.ts 的 getComponent
回退链，把每条菜单的主入口 component 与 list_path 解析到**真实 .vue 文件**，再检查
文件是否存在 —— 文件不存在就是「点进去白屏」。

同时报告：
  · tag_label 为空
  · list_path 偏离 /index、/form 约定
  · path 与 list_path 首段前缀不一致（transformMenuToRoutes 剪前缀隐患）

用法：python tools/audit-dual-entry-menu.py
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
    """从 dynamicRoutes.ts 抽出 componentMap：键 → 实际 vue 文件相对 views 的路径。"""
    src = open(ROUTES_TS, encoding="utf-8").read()
    pairs = re.findall(
        r"^\s*'([^']+)':\s*\(\)\s*=>\s*import\('@/views/([^']+)'\)", src, re.M
    )
    return {k: v for k, v in pairs}


def norm(c: str | None) -> str | None:
    if not c:
        return None
    c = c.replace(chr(92), "/")
    c = re.sub(r"^views/", "", c)
    c = re.sub(r"\.vue$", "", c)
    return c


def resolve(target: str | None, cmap: dict[str, str]) -> tuple[str | None, str]:
    """按 getComponent 的回退链解析目标，返回 (views 下的相对文件路径, 命中方式)。

    回退链与 dynamicRoutes.ts getComponent 一一对应。
    """
    n = norm(target)
    if not n:
        return None, "空"
    if n in cmap:
        return cmap[n], "componentMap 精确命中"
    if n + "/index" in cmap:
        return cmap[n + "/index"], "componentMap + /index 命中"
    if n.endswith("/index") and n[: -len("/index")] in cmap:
        return cmap[n[: -len("/index")]], "componentMap 去 /index 命中"
    if "/" in n:
        return f"{n}/index.vue", "动态 import 兜底（易白屏）"
    return f"{n}.vue", "动态 import 兜底（单层）"


def main() -> None:
    cmap = load_component_map()
    print(f"componentMap 条目: {len(cmap)}")

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute(
        "select id, menu_name, path, list_path, tag_label, component, menu_type, "
        "display_mode, parent_id from sys_menu where deleted=0"
    )
    rows = cur.fetchall()
    dual = [r for r in rows if r[7] == 1]
    byid = {r[0]: r for r in rows}

    def chain(mid):
        out, seen, cid = [], set(), mid
        while cid and cid in byid and cid not in seen:
            seen.add(cid)
            out.append(byid[cid])
            cid = byid[cid][8]
        return list(reversed(out))

    print(f"双入口菜单（display_mode=1）共 {len(dual)} 条\n")

    main_miss, list_miss, fallback = [], [], []
    for r in dual:
        mid, name, path, lp, tag, comp, mtype = r[:7]
        f1, how1 = resolve(comp, cmap)
        ok1 = (mtype != 1) or (f1 and os.path.exists(os.path.join(VIEWS_DIR, f1)))
        if mtype == 1 and not ok1:
            main_miss.append((mid, name, comp, f1, how1))
        elif "兜底" in how1:
            fallback.append((mid, name, "主入口", comp, f1))

        f2, how2 = resolve(lp, cmap)
        ok2 = f2 and os.path.exists(os.path.join(VIEWS_DIR, f2))
        if not ok2:
            list_miss.append((mid, name, lp, f2, how2))
        elif "兜底" in how2:
            fallback.append((mid, name, "list_path", lp, f2))

    print("=== ① 主入口 component 解析不到真实文件（点菜单白屏）===")
    for x in main_miss:
        print(f"  {x[0]} {x[1]}: component={x[2]}")
        print(f"      解析为 views/{x[3]}（{x[4]}）→ 文件不存在")
    print(f"  数量: {len(main_miss)}\n")

    print("=== ② list_path 解析不到真实文件（点「历史」白屏）===")
    for x in list_miss:
        print(f"  {x[0]} {x[1]}: list_path={x[2]}")
        print(f"      解析为 views/{x[3]}（{x[4]}）→ 文件不存在")
    print(f"  数量: {len(list_miss)}\n")

    print("=== ③ 走了 Vite 动态 import 兜底（能跑但非显式登记，建议补映射）===")
    for x in fallback:
        print(f"  {x[0]} {x[1]} [{x[2]}]: {x[3]} → views/{x[4]}")
    print(f"  数量: {len(fallback)}\n")

    print("=== ④ tag_label 为空（按钮文字靠前端兜底成「历史」）===")
    for r in dual:
        if not r[4]:
            print(f"  {r[0]} {r[1]}: path={r[2]}, list_path={r[3]}")
    print()

    print("=== ⑤ list_path 偏离 /index、/form 约定 ===")
    for r in dual:
        lp = r[3]
        if lp and not (lp.endswith("/index") or lp.endswith("/form")):
            print(f"  {r[0]} {r[1]}: path={r[2]} | list_path={lp} | tag={r[4]}")
    print()

    print("=== ⑥ path 与 list_path 首段前缀不一致（剪前缀隐患，父菜单一旦填 path 就错 URL）===")
    n6 = 0
    for r in dual:
        path, lp = r[2], r[3]
        if not path or not lp:
            continue
        if path.split("/")[0] != lp.split("/")[0]:
            n6 += 1
            parents = " > ".join(f"{c[1]}[path={c[2]}]" for c in chain(r[0])[:-1])
            print(f"  {r[0]} {r[1]}: path={path} | list_path={lp}")
            print(f"      父链: {parents}")
    print(f"  数量: {n6}")


if __name__ == "__main__":
    main()
