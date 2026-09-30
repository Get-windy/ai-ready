# -*- coding: utf-8 -*-
"""探 ql361 往来单位「分类树」（只读）。

背景：`biz_party_category` 本租户 0 行 ⇒ 前端客户/供应商左侧分类树空。
调研结论是同步时没传 `showtree=True`（拿回的全是叶子）。

本脚本目的：把 `showtree=True` 的真实返回结构（层级 / 字段 / pnode 指向）看清楚，
以便决定要不要逐层展开、以及叶子的 `pnode` 怎么映射到分类。

用法: python tools/ql361-partycategory-probe.py
"""
from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path
from collections import Counter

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


async def probe(client, label, method, cond, show_fields=False):
    r = await client.call(method, {"reportparam": dict(R_PAGE), "conditionparam": cond})
    rows = rows_of(r)
    print(f"\n── {label} ── 共 {len(rows)} 行")
    if not rows:
        return rows
    if show_fields:
        print("   字段:", ", ".join(sorted(rows[0].keys())))
    for x in rows[:30]:
        print(f"   stage={x.get('stage')!s:>3} sonno={x.get('sonno')!s:>3} "
              f"isparent={x.get('isparent')!s:>5} code={str(x.get('code')):12} "
              f"name={str(x.get('fullname')):16} tnode={x.get('tnode')} pnode={x.get('pnode')} "
              f"pfull={str(x.get('parentfullname'))[:12]}")
    return rows


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）")

    dump = {}

    # 1) 客户：showtree=True（分类）
    cust_tree = await probe(client, "客户 showtree=True",
                            "cc.erp.bll.bas.customer.getlist",
                            _c(root="00001", bastype="customer", showstop=False,
                               showline=False, showtree=True), show_fields=True)
    dump["customer_tree"] = cust_tree

    # 2) 供应商：showtree=True
    sup_tree = await probe(client, "供应商 showtree=True",
                           "cc.erp.bll.bas.supplier.getlist",
                           _c(root="00002", bastype="supplier", showstop="2",
                              showline=False, showtree=True), show_fields=True)
    dump["supplier_tree"] = sup_tree

    # 3) 客户：现状参数（叶子），看 pnode 分布
    cust_leaf = await probe(client, "客户 showline=True（现状）",
                            "cc.erp.bll.bas.customer.getlist",
                            _c(root="00001", bastype="customer", showstop=False,
                               showline=True))
    dump["customer_leaf"] = cust_leaf
    if cust_leaf:
        c = Counter(str(x.get("pnode")) for x in cust_leaf)
        print("\n   客户叶子 pnode 分布:", dict(c.most_common(20)))
        print("   叶子 stage 分布:", dict(Counter(str(x.get("stage")) for x in cust_leaf)))
        # 叶子 pnode 是否指向分类 tnode
        tnodes = {str(x.get("tnode")): x.get("fullname") for x in cust_tree}
        hit = sum(1 for x in cust_leaf if str(x.get("pnode")) in tnodes)
        print(f"   叶子 pnode 命中分类 tnode 的: {hit}/{len(cust_leaf)}")

    # 4) 供应商叶子 pnode
    sup_leaf = await probe(client, "供应商 showline=True（现状）",
                           "cc.erp.bll.bas.supplier.getlist",
                           _c(root="00002", bastype="supplier", showstop="2",
                              showline=True))
    dump["supplier_leaf"] = sup_leaf
    if sup_leaf:
        c = Counter(str(x.get("pnode")) for x in sup_leaf)
        print("\n   供应商叶子 pnode 分布:", dict(c.most_common(20)))
        tnodes = {str(x.get("tnode")): x.get("fullname") for x in sup_tree}
        hit = sum(1 for x in sup_leaf if str(x.get("pnode")) in tnodes)
        print(f"   叶子 pnode 命中分类 tnode 的: {hit}/{len(sup_leaf)}")

    # 5) 逐层展开验证：用某个分类的 tnode 作 pnode
    if cust_tree:
        tn = str(cust_tree[0].get("tnode"))
        await probe(client, f"客户 pnode={tn} 展开下一层（若为叶子则该层无子节点）",
                    "cc.erp.bll.bas.customer.getlist",
                    _c(root="00001", bastype="customer", pnode=tn, showstop=False,
                       showline=False, showtree=True))
        await probe(client, f"客户 pnode={tn} + showline=True",
                    "cc.erp.bll.bas.customer.getlist",
                    _c(root="00001", bastype="customer", pnode=tn, showstop=False,
                       showline=True))

    with open(OUT / "ql361-partycategory-probe.json", "w", encoding="utf-8") as f:
        json.dump(dump, f, ensure_ascii=False, indent=1)
    print(f"\n原始返回已存 {OUT / 'ql361-partycategory-probe.json'}")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
