# -*- coding: utf-8 -*-
"""
ql361 基础资料 / 功能清单探测（只读）

线索来自抓包：应用启动时调的是
  cc.erp.bll.bas.baseinfomanager.getforautocomplete  {"bastype":"goods"}
  cc.erp.bll.menu.menucenter.getallfuncs
而不是我们一直猜的 `bas.goods.getlist` / `bas.client.getlist`
—— 后者全都报"给定关键字不在字典中"（方法不存在），这就是商品/客户/仓库接口
一直找不到的原因。

用法: python tools/ql361-baseinfo-probe.py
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

BASTYPES = ["goods", "client", "supplier", "stock", "employee", "account", "bank",
            "dealer", "department", "unit", "brand", "customer", "warehouse",
            "member", "project", "expense"]


def brief(v, n=200):
    s = json.dumps(v, ensure_ascii=False, default=str)
    return s[:n]


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    print("=" * 74)
    print("【基础资料】cc.erp.bll.bas.baseinfomanager.getforautocomplete")
    print("=" * 74)
    for bt in BASTYPES:
        try:
            r = await client.call("cc.erp.bll.bas.baseinfomanager.getforautocomplete",
                                  {"bastype": bt, "nocache": True})
            rows = r if isinstance(r, list) else (
                (r.get("data") or {}).get("datasource") if isinstance(r, dict) else None) or []
            if not isinstance(rows, list):
                rows = []
            print(f"  {bt:12} 行数={len(rows)}")
            if rows:
                print(f"      字段: {sorted(rows[0].keys())[:18]}")
                print(f"      样例: {brief({k: rows[0][k] for k in list(rows[0])[:9]}, 260)}")
        except Exception as e:
            print(f"  {bt:12} ❌ {str(e).strip().splitlines()[0][:90]}")
        await asyncio.sleep(0.15)

    print()
    print("=" * 74)
    print("【功能清单】cc.erp.bll.menu.menucenter.getallfuncs")
    print("=" * 74)
    try:
        r = await client.call("cc.erp.bll.menu.menucenter.getallfuncs",
                              {"pagetype": "erp", "from": "allinoneclient"})
        OUT.mkdir(exist_ok=True)
        (OUT / "ql361-allfuncs.json").write_text(
            json.dumps(r, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        rows = r if isinstance(r, list) else (
            (r.get("data") or {}).get("datasource") if isinstance(r, dict) else None) or []
        print(f"  返回 {len(rows) if isinstance(rows, list) else '?'} 条，已存 tools/out/ql361-allfuncs.json")
        if isinstance(rows, list) and rows:
            print(f"  字段: {sorted(rows[0].keys())}")
            # 找库存/应收应付/账户相关
            keys = list(rows[0].keys())
            name_key = next((k for k in keys if "name" in k.lower() or "text" in k.lower()), keys[0])
            for row in rows[:400]:
                nm = str(row.get(name_key, ""))
                if any(k in nm for k in ("库存", "现存量", "应收", "应付", "余额", "账户", "资金", "对账")):
                    print(f"    {nm[:40]:42} {brief({k: row[k] for k in keys[:6]}, 150)}")
    except Exception as e:
        print(f"  ❌ {str(e).strip().splitlines()[0][:120]}")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
