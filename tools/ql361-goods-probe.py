# -*- coding: utf-8 -*-
"""探 ql361 商品档案的字段非空率（只读）——找「源端有值、目标列却空」的可补字段。

客户那边用同一招挖出了 7 个漏映射（见 ql361-customer-probe.py）；
商品是我们同步量最大的主数据（3283 条），更该对一遍。

用法: python tools/ql361-goods-probe.py
"""
from __future__ import annotations

import asyncio
import io
import json
import os
import sys
from pathlib import Path
from credentials import cred

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

OUT = ROOT / "tools" / "out"
METHOD = "cc.erp.bll.bas.baseinfomanager.getlist"
BASE = {"pagenumber": 0, "pagerow": 1000, "pageid": ""}

# 我们目前**已经映射**到 erp_product 的源字段（写死对照，便于看漏了什么）
MAPPED = {"fullname", "code", "spec", "ufullname", "bufullname", "brandfullname",
          "goodsclassname", "shelflife", "saletaxrate", "remark", "easycode",
          "isstandard", "urtailprice", "origin", "pattern", "imgurl", "qty",
          # 商品特性开关与 SKU（2026-10-17 补）：isbatchno/batchno 逐行相同，
          # 分别落 is_batch_expiry_managed / is_batch_managed；skuid → sku
          "isbatchno", "batchno", "isserial", "skuid"}


def rows_of(r):
    if isinstance(r, list):
        return r
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    cond = {"root": "00000", "bastype": "goods", "showtree": False, "showstop": "2", "showline": True}
    r = await client.call(METHOD, {"reportparam": dict(BASE), "conditionparam": cond})
    data = rows_of(r)
    print(f"商品接口返回 {len(data)} 行，字段 {len(data[0]) if data else 0} 个\n")

    if not data:
        await auth.close()
        return

    stat = []
    for k in data[0]:
        filled = sum(1 for x in data if x.get(k) not in (None, "", 0))
        stat.append((filled, k))
    stat.sort(reverse=True)
    (OUT / "ql361-goods-fieldstats.json").write_text(
        json.dumps([{"field": k, "filled": n, "total": len(data)} for n, k in stat],
                   ensure_ascii=False, indent=1), encoding="utf-8")

    total = len(data)
    print("源端非空率 >= 5% 且**我们还没映射**的字段（候选补充）：")
    for n, k in stat:
        if n > total * 0.05 and k not in MAPPED:
            sample = next((x.get(k) for x in data if x.get(k) not in (None, "")), None)
            print(f"  {k:26} {n:5}/{total}   {str(sample)[:34]}")
    print(f"\n（全量 {len(stat)} 个字段已存 tools/out/ql361-goods-fieldstats.json）")

    print("\n已映射字段的取值率（确认映射有效）：")
    for n, k in stat:
        if k in MAPPED:
            print(f"  {k:26} {n:5}/{total}")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
