#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""从**该租户实际拿到的菜单树**导出页面清单（只读）。

`sources/sys_menu` 是平台全量菜单（305 条），租户没订阅的模块其菜单不会下发、
前端也就不注册路由 —— 拿全量清单去巡检会把这类页面全记成 404，把真问题淹没。
本脚本调 `/api/menu/user/mega/{client}` 拿租户**真实可用**的菜单，只取其中的页面节点。

用法： python tools/erp-menu-paths.py [tenant-admin|system-admin]
"""
import json
import os
import sys

import requests

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "out")


def walk(nodes, acc):
    for n in nodes or []:
        if n.get("menuType") == 1 and (n.get("path") or "").strip():
            acc.append({
                "path": (n["path"]).strip(),
                "name": n.get("menuName") or "",
                "client": n.get("clientType") or "",
                "module": n.get("moduleCode") or "",
            })
        walk(n.get("children"), acc)


def main():
    client = sys.argv[1] if len(sys.argv) > 1 else "tenant-admin"
    with open(os.path.join(OUT, "erp-session.json"), encoding="utf-8") as f:
        s = json.load(f)
    r = requests.get(
        f"{s['base']}/api/menu/user/mega/{client}",
        params={"userId": s["userId"], "tenantId": s["tenantId"]},
        headers={s["tokenName"]: f"Bearer {s['token']}"},
        timeout=60,
    )
    r.raise_for_status()
    tree = r.json()["data"]

    # 模块门：菜单树里含未订阅模块的项，前端不会注册路由（点了就 404），这里先剔掉
    mr = requests.get(
        f"{s['base']}/api/tenant-module/valid-codes",
        params={"tenantId": s["tenantId"]},
        headers={s["tokenName"]: f"Bearer {s['token']}"},
        timeout=60,
    )
    modules = set(mr.json().get("data") or [])
    print("已授权模块:", sorted(modules))

    acc = []
    walk(tree, acc)
    dropped = [x for x in acc if x["module"] and x["module"] not in modules]
    acc = [x for x in acc if not x["module"] or x["module"] in modules]
    if dropped:
        from collections import Counter
        print("按模块门剔除:", dict(Counter(x["module"] for x in dropped)))

    seen, uniq = set(), []
    for x in acc:
        if x["path"] in seen:
            continue
        seen.add(x["path"])
        uniq.append(x)

    dst = os.path.join(OUT, "ui-paths-tenant.json")
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(uniq, f, ensure_ascii=False, indent=1)
    from collections import Counter
    print(f"该租户实际可用页面 {len(uniq)} 个（client={client}）")
    print("按模块:", dict(Counter(x["module"] for x in uniq)))
    print(f"→ {dst}")


if __name__ == "__main__":
    main()
