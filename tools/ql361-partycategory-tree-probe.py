# -*- coding: utf-8 -*-
"""探 ql361 往来单位分类树的**全貌**（逐层展开，只读）。

前一个探针（ql361-partycategory-probe.py）发现：`showtree=True` 只返回**当前层**
（`pnode=00001` 的直接子节点 = 12 个客户分类），而**叶子的 `pnode` 指向的是更深的
中间分类**（如 `000011000410004`）⇒ 要建出能挂住叶子的树，必须 BFS 逐层展开。

本脚本验证：
1. BFS 展开后客户/供应商分类各有多少节点、层级分布；
2. 叶子 `pnode` 能否 100% 命中展开出来的分类 `tnode`（决定回填 `category_id` 是否可行）。

用法: python tools/ql361-partycategory-tree-probe.py
"""
from __future__ import annotations

import asyncio
import json
import sys
from collections import Counter
from pathlib import Path

from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

OUT = ROOT / "tools" / "out"
R_PAGE = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
          "pagerow": 1000, "pagenumber": 0}
CP_BASE = {"pnode": "00000", "root": "00000", "keywords": "", "showline": False,
           "showtree": False, "showstop": False}

SRC = {
    "customer": ("cc.erp.bll.bas.customer.getlist", "00001", "customer", False),
    "supplier": ("cc.erp.bll.bas.supplier.getlist", "00002", "supplier", "2"),
}


def _c(**kw):
    d = dict(CP_BASE)
    d.update(kw)
    return d


def rows_of(r):
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


async def call(client, method, cond):
    r = await client.call(method, {"reportparam": dict(R_PAGE), "conditionparam": cond})
    return rows_of(r)


async def bfs_tree(client, key):
    """从根 BFS 展开该往来单位类型的分类树（只收 isparent=true 的节点）"""
    method, root, bastype, showstop = SRC[key]
    base_cond = dict(root=root, bastype=bastype, showstop=showstop,
                     showline=False, showtree=True)
    nodes = {}
    queue = [root]
    guard = 0
    while queue and guard < 3000:
        pnode = queue.pop(0)
        guard += 1
        rows = await call(client, method, _c(pnode=pnode, **base_cond))
        for r in rows:
            # ⚠️ 接口返回的是「该 pnode 下的子节点」，里面**既有分类也有叶子** ——
            #    只有 isparent=true 的才是分类节点（叶子要另走 showline=True 那批）。
            if not r.get("isparent"):
                continue
            tnode = str(r.get("tnode") or "")
            if not tnode or tnode in nodes:
                continue
            nodes[tnode] = {"tnode": tnode, "pnode": str(r.get("pnode") or ""),
                            "code": str(r.get("code") or ""),
                            "name": str(r.get("fullname") or ""),
                            "stage": r.get("stage"), "sonno": r.get("sonno"),
                            "isparent": True}
            queue.append(tnode)
    return nodes


async def leaves(client, key, cap_pages=40):
    """拉叶子（现状参数），用于验证 pnode 命中率。

    ⚠️ 必须翻页：ql361 单页上限 1000，客户 3357 条只取首页会漏 2/3
       （第一次探针就栽在这 —— 每页都传 pagenumber=0，结果抽样恒为 0 行）。
    """
    method, root, bastype, showstop = SRC[key]
    rows: list = []
    for page in range(cap_pages):
        rp = dict(R_PAGE)
        rp["pagenumber"] = page
        r = await client.call(method, {
            "reportparam": rp,
            "conditionparam": _c(root=root, bastype=bastype, showstop=showstop, showline=True),
        })
        rs = rows_of(r)
        if not rs:
            break
        rows.extend(rs)
        if len(rs) < 1000:
            break
    return rows


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）")

    dump = {}
    for key in ("customer", "supplier"):
        print(f"\n══ {key} ══")
        nodes = await bfs_tree(client, key)
        print(f"  分类节点（BFS 展开）: {len(nodes)} 个")
        print(f"  层级分布: {dict(Counter(n['stage'] for n in nodes.values()))}")
        for n in sorted(nodes.values(), key=lambda x: (x["stage"] or 0, x["tnode"])):
            print(f"    stage={n['stage']} code={n['code']:12} name={n['name'][:16]:18} "
                  f"tnode={n['tnode']} pnode={n['pnode']}")
        lv = await leaves(client, key)
        # 只统计 isparent=false 的（排除混进来的分类行）
        real = [x for x in lv if not x.get("isparent")]
        hit = sum(1 for x in real if str(x.get("pnode")) in nodes)
        miss = {str(x.get("pnode")): x.get("parentfullname")
                for x in real if str(x.get("pnode")) not in nodes}
        print(f"  叶子（抽样 {len(lv)} 行，其中真实叶子 {len(real)}）pnode 命中分类: {hit}/{len(real)}")
        if miss:
            print(f"  ⚠️ 未命中的 pnode（{len(miss)} 种）: {dict(list(miss.items())[:15])}")
        dump[key] = {"nodes": list(nodes.values()), "leaf_sample": len(real),
                     "leaf_hit": hit}

    with open(OUT / "ql361-partycategory-tree.json", "w", encoding="utf-8") as f:
        json.dump(dump, f, ensure_ascii=False, indent=1)
    print(f"\n已存 {OUT / 'ql361-partycategory-tree.json'}")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
