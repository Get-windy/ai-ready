# -*- coding: utf-8 -*-
"""探 ql361 客户资料（只读）：

1. **每个字段的非空率** —— 用来区分「我们漏映射」和「源端本来就空」。
   我们 `biz_party` 的 tax_number/bank_name/legal_person/email/website/fax 整列为空，
   实测源端 taxno/accountno/fax 都是 0/1000，bankname/legalperson/email/website
   **源端压根没这些字段** ⇒ 不是漏映射，是源端没有。
2. **客户分类** —— 客户返回里带 `tnode`/`pnode`/`isparent`/`stage`，说明客户本身是棵树，
   分类就是 `isparent=true` 的那些节点（前端左树 `/erp/partner/categories/tree` 目前是空的）。

用法: python tools/ql361-customer-probe.py
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

OUT = ROOT / "tools" / "out"
CUSTOMER_METHOD = "cc.erp.bll.bas.customer.getlist"
BASE = {"pagenumber": 0, "pagerow": 1000, "pageid": ""}


def rows_of(r):
    if isinstance(r, list):
        return r
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


def first_line(e, n=90):
    s = str(e).strip()
    return (s.splitlines() or [""])[0][:n]


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    cond = {"root": "00001", "bastype": "customer", "showstop": False, "showline": True}
    r = await client.call(CUSTOMER_METHOD, {"reportparam": dict(BASE), "conditionparam": cond})
    data = rows_of(r)
    print(f"客户接口返回 {len(data)} 行，字段 {len(data[0]) if data else 0} 个\n")

    if data:
        # ── 全字段非空率，按高到低 ──
        stat = []
        for k in data[0]:
            filled = sum(1 for x in data if x.get(k) not in (None, "", 0))
            stat.append((filled, k))
        stat.sort(reverse=True)
        with open(OUT / "ql361-customer-fieldstats.json", "w", encoding="utf-8") as f:
            json.dump([{"field": k, "filled": n, "total": len(data)} for n, k in stat],
                      f, ensure_ascii=False, indent=1)
        print("非空率 > 5% 的字段（源端真有数据的）：")
        for n, k in stat:
            if n > len(data) * 0.05:
                sample = next((x.get(k) for x in data if x.get(k) not in (None, "")), None)
                print(f"  {k:24} {n:5}/{len(data)}   {str(sample)[:34]}")
        print(f"  …（全量 {len(stat)} 个字段已存 tools/out/ql361-customer-fieldstats.json）\n")

        # ── 分类节点 ──
        roots = [x for x in data if x.get("isparent")]
        print(f"isparent=true 的节点（= 客户分类）：{len(roots)} 个")
        for x in roots[:15]:
            print(f"   stage={x.get('stage')} code={x.get('code')} "
                  f"name={x.get('fullname')} tnode={x.get('tnode')} pnode={x.get('pnode')} "
                  f"sonno={x.get('sonno')}")
        leaves = sum(1 for x in data if not x.get("isparent"))
        print(f"  （叶子=真实客户 {leaves} 个）")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
