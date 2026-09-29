# -*- coding: utf-8 -*-
"""验 ql361 的 getdatalist 能否**按状态过滤 / 按单据号精确查**（只读）。

状态刷新的目标集是「库里还没过账的单据」（草稿 + 审核中），量很小。
要刷新它们，得能从 ql361 精准取回这几张单的当前状态，有两种路子：
  A. 按状态过滤：一次拉回「所有未过账单据」，与本地未过账集合比对；
  B. 按单据号精确查：拿本地未过账单据号逐个/批量去问。
本脚本把候选参数名都试一遍，看哪个真生效。

用法: python tools/ql361-statusfilter-probe.py
"""
from __future__ import annotations

import asyncio
import io
import os
import sys
from pathlib import Path
from credentials import cred

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

METHOD = "cc.erp.bll.bill.billbllmanager.getdatalist"


def rows_of(r):
    if isinstance(r, list):
        return r
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


async def call(client, cond, label):
    post = {"reportparam": {"pagerow": 200, "pagenumber": 0, "pageid": ""},
            "conditionparam": cond}
    try:
        r = await client.call(METHOD, post)
    except Exception as e:
        print(f"  {label:42} ❌ {str(e).strip().splitlines()[0][:70]}")
        return []
    rows = rows_of(r)
    if not rows:
        print(f"  {label:42}   0 行")
        return rows
    from collections import Counter
    dist = Counter(str(x.get("status")) + "/" + str(x.get("statusname")) for x in rows)
    print(f"  {label:42} {len(rows):4} 行  {dict(dist.most_common(5))}")
    return rows


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    base = {"billtype": 601, "showstop": "2"}
    print("【A】按状态过滤的候选参数名（想只看未过账）：")
    for k, v in (("status", 10), ("status", "10"), ("billstatus", 10), ("checkstatus", 10),
                 ("poststatus", 0), ("state", 10), ("statuslist", "10,11")):
        await call(client, {**base, k: v}, f"{k}={v}")
    # 对照：不加过滤时的状态分布
    await call(client, dict(base), "（对照）不加过滤")

    print("\n【B】按单据号精确查的候选参数名：")
    sample_code = "XSCKD-20260929-026"     # 上一轮探到的草稿单
    for k in ("billcode", "code", "billno"):
        await call(client, {**base, k: sample_code}, f"{k}={sample_code}")
    # 模糊匹配
    for k in ("keyword", "searchkey"):
        await call(client, {**base, k: sample_code}, f"{k}={sample_code}")

    print("\n【C】按日期收窄 + 看未过账占比（判断「刷最近1个月未过账」是否可行）：")
    rows = await call(client, {**base, "begindate": "2026-08-29 00:00:00",
                              "enddate": "2026-09-29 00:00:00"}, "最近 1 个月全部")
    if rows:
        unposted = [x for x in rows if str(x.get("status")) in ("10", "11")]
        print(f"      其中未过账(草稿/审核中) {len(unposted)} 条 / {len(rows)} 条")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
