# -*- coding: utf-8 -*-
"""
金额口径核对（只读）：单据头的金额是否等于明细行合计？

背景：迁移场景下「单据金额」有两个来源 —— ① 源系统单据头上已算好的值
（我们直接同步）② 我们自己按 数量×单价−折扣 重算。两者若不一致，必须先弄清原因，
否则要么同步了错值，要么用自算值覆盖了源系统的真实账。

本脚本对指定单据类型抽取若干单，逐单拉详情，比对：
  header.totalmoney  vs  Σ body.totalmoney     （不含税金额）
  header.taxedmoney  vs  Σ body.taxedmoney     （含税金额）
  header.discount    vs  行折扣的构成           （折扣口径）
并把差异单打印出来（含差额、行数、可能的成因线索）。

用法: python tools/check-amount-consistency.py [bill_type] [条数]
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


def f(v) -> float:
    try:
        return float(v or 0)
    except (TypeError, ValueError):
        return 0.0


async def main() -> None:
    bill_type = int(sys.argv[1]) if len(sys.argv) > 1 else 604
    limit = int(sys.argv[2]) if len(sys.argv) > 2 else 20

    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）；核对 billtype={bill_type}，最多 {limit} 单\n")

    page = await client.get_bill_list(billtype=bill_type, page=0, page_size=limit)
    records = page.get("records") or []
    print(f"列表返回 {len(records)} 单（total={page.get('total')}）\n")

    hdr = f"{'单号':24}{'头金额':>11}{'行合计':>11}{'差额':>9}{'头含税':>11}{'行含税':>11}{'差额':>9}{'行数':>5}"
    print(hdr)
    print("-" * len(hdr))

    diffs = []
    for r in records:
        code = str(r.get("billcode"))
        bid = r.get("billid")
        try:
            d = await client.get_bill_detail(bill_type, int(bid))
        except Exception as e:
            print(f"{code:24} 详情失败: {str(e)[:50]}")
            continue
        head = (d or {}).get("header") or {}
        body = (d or {}).get("body") or []

        h_amt, h_tax = f(head.get("totalmoney")), f(head.get("taxedmoney"))
        s_amt = sum(f(x.get("totalmoney")) for x in body)
        s_tax = sum(f(x.get("taxedmoney")) for x in body)
        d1, d2 = h_amt - s_amt, h_tax - s_tax

        mark = "" if abs(d1) < 0.01 and abs(d2) < 0.01 else "  ← 差异"
        if mark:
            diffs.append((code, h_amt, s_amt, d1, h_tax, s_tax, d2, len(body),
                          head.get("discount"), head.get("discountamount"),
                          head.get("erasingmoney"), head.get("freightmoney"),
                          head.get("cutoffmoney1")))
        print(f"{code:24}{h_amt:>11.2f}{s_amt:>11.2f}{d1:>9.2f}"
              f"{h_tax:>11.2f}{s_tax:>11.2f}{d2:>9.2f}{len(body):>5}{mark}")

    print(f"\n共 {len(records)} 单，金额不一致 {len(diffs)} 单")
    if diffs:
        print("\n差异单的构成线索（看是不是折扣/抹零/运费/整单优惠造成）：")
        print(f"{'单号':24}{'差额':>9}{'折扣率':>8}{'优惠额':>10}{'抹零':>8}{'运费':>8}{'整单折':>9}")
        for (code, _ha, _sa, d1, _ht, _st, _d2, _n, disc, damt, eras, frt, cut) in diffs[:20]:
            print(f"{code:24}{d1:>9.2f}{f(disc):>8.1f}{f(damt):>10.2f}"
                  f"{f(eras):>8.2f}{f(frt):>8.2f}{f(cut):>9.2f}")


if __name__ == "__main__":
    asyncio.run(main())
