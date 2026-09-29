# -*- coding: utf-8 -*-
"""
ql361 元数据 / 基础资料接口探测（只读）

目的：
  1) 拿**权威的单据类型清单**（`basebillsubtype.getlist`），不再靠扫编码空间
  2) 找**资金账户**（用户要求：单据收的款要有出处）与**库存余额**的接口
     —— 前者落 `finance_account`，后者用于倒推期初库存

只读：仅 getlist / getdatalist 这类查询方法。

用法: python tools/ql361-metadata-probe.py
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from credentials import cred

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

META_METHODS = [
    "cc.erp.bll.bas.basebillsubtype.getlist",   # 单据子类型（权威清单？）
]

# 资金账户：命名可能的几种
ACCOUNT_METHODS = [
    "cc.erp.bll.bas.bankaccount.getlist",
    "cc.erp.bll.bas.account.getlist",
    "cc.erp.bll.bas.fundaccount.getlist",
    "cc.erp.bll.bas.bank.getlist",
    "cc.erp.bll.bas.settle.getlist",
    "cc.erp.bll.bas.payaccount.getlist",
    "cc.erp.bll.bas.cash.getlist",
    "cc.erp.bll.bas.payment.getlist",
]

# 库存余额 / 当前库存
STOCK_METHODS = [
    "cc.erp.bll.bas.stockgoods.getlist",
    "cc.erp.bll.bas.inventory.getlist",
    "cc.erp.bll.bas.stockbalance.getlist",
    "cc.erp.bll.bas.goodsinventory.getlist",
    "cc.erp.bll.bas.stock.getgoodslist",
]


async def probe(client: QLAPIClient, methods: list, title: str) -> None:
    print("=" * 74)
    print(title)
    print("=" * 74)
    for m in methods:
        try:
            r = await client.call(m)
            if isinstance(r, dict):
                data = r.get("data", r)
                rows = data.get("datasource") or data.get("rows") or data.get("list") or []
                if isinstance(data, list):
                    rows = data
                n = len(rows) if isinstance(rows, list) else "?"
                print(f"  ✅ {m}  行数={n}")
                if isinstance(rows, list) and rows:
                    print(f"     样例字段: {sorted(rows[0].keys())[:22]}")
                    print(f"     样例值  : "
                          f"{json.dumps({k: rows[0][k] for k in list(rows[0])[:10]}, ensure_ascii=False)[:220]}")
            elif isinstance(r, list):
                print(f"  ✅ {m}  行数={len(r)}")
                if r:
                    print(f"     样例: {json.dumps(r[0], ensure_ascii=False)[:240]}")
            else:
                print(f"  ?  {m}  返回 {type(r).__name__}: {str(r)[:120]}")
        except Exception as e:
            print(f"  ❌ {m}  {str(e).strip().splitlines()[0][:110]}")
        await asyncio.sleep(0.2)


async def main() -> None:
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    await probe(client, META_METHODS, "【元数据】单据类型定义")
    await probe(client, ACCOUNT_METHODS, "【资金账户】候选接口")
    await probe(client, STOCK_METHODS, "【库存余额】候选接口")


if __name__ == "__main__":
    asyncio.run(main())
