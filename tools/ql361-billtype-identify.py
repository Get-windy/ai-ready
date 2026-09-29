# -*- coding: utf-8 -*-
"""
鉴定 ql361 未知 billtype 是什么单据（只读）

对每个编码拉 1-2 条样本，打印 billname / 单号样例 / 关键业务字段，
据此判断它属于采购、销售、库存、资金还是期初。

用法: python tools/ql361-billtype-identify.py 612 705 706 ...
      不带参数则鉴定扫描发现的那批未知类型。
"""
from __future__ import annotations

import asyncio
import os
import sys
from pathlib import Path
from credentials import cred

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

DEFAULT_TARGETS = ["612", "705", "706", "707", "709", "711", "806", "807", "808", "809",
                   "610", "611", "701", "703", "704", "710", "712", "713", "714", "906"]

# 用于判断业务域的字段（谁有值就说明是哪类单据）
PROBE_FIELDS = ["dfullname", "dcode", "soutfullname", "sinfullname", "totalmoney",
                "taxedmoney", "qty", "outqty", "inqty", "paytype", "afullname1",
                "statusname", "billname", "orderbillcode", "stfullname",
                "bfullname", "dutyofficer", "creditlimit", "discount"]


async def main() -> None:
    targets = sys.argv[1:] or DEFAULT_TARGETS
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    for bt in targets:
        try:
            r = await client.get_bill_list(billtype=int(bt), page=0, page_size=2)
        except Exception as e:
            print(f"【{bt}】不可访问: {str(e).strip().splitlines()[0][:80]}\n")
            await asyncio.sleep(0.2)
            continue

        recs = r.get("records") or []
        print("=" * 74)
        print(f"【{bt}】total={r.get('total')}  样本 {len(recs)} 条")
        if not recs:
            print("  （存在但无数据）")
            await asyncio.sleep(0.2)
            continue

        for i, rec in enumerate(recs, 1):
            print(f"  -- 样本{i}: {rec.get('billname')} | {rec.get('billcode')} | "
                  f"status={rec.get('status')}/{rec.get('statusname')}")
            pairs = [(k, rec.get(k)) for k in PROBE_FIELDS
                     if rec.get(k) not in (None, "", 0, "0", 0.0)]
            print("     " + "  ".join(f"{k}={v}" for k, v in pairs if k not in ("billname",)))
        await asyncio.sleep(0.25)


if __name__ == "__main__":
    asyncio.run(main())
