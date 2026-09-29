# -*- coding: utf-8 -*-
"""验 ql361 的 `begindate/enddate` 到底生不生效、按哪个字段过滤（只读）。

增量同步靠 `conditionparam.begindate/enddate` 划定窗口。若这个参数**根本不生效**，
那"增量"实际就是"每次拉最新的 N 页"，后果是：
  · 老单据的状态变更（8月的草稿今天过账）永远进不了窗口 ⇒ 状态永远不更新；
  · 还会把同一批最新数据反复拉回来（靠 upsert 幂等兜着，不会写重，但白耗）。

做法：固定 enddate（今天），把 begindate 调成「今天零点」，看返回的 billdate 是否**被真的收窄到今天**。

用法: python tools/ql361-incremental-window-probe.py
"""
from __future__ import annotations

import asyncio
import io
import os
import sys
from collections import Counter
from pathlib import Path
from credentials import cred

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402
from core.readonly import assert_readonly_method           # noqa: E402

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
        print(f"  {label:40} ❌ {str(e).strip().splitlines()[0][:70]}")
        return []
    rows = rows_of(r)
    if not rows:
        print(f"  {label:40}   0 行")
        return rows
    bd = sorted(str(x.get("billdate"))[:10] for x in rows)
    print(f"  {label:40} {len(rows):4} 行  billdate∈[{bd[0]}~{bd[-1]}]")
    return rows


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    print("【对照】各种 begindate 下 billdate 的实际范围：")
    base = {"billtype": 601, "showstop": "2"}
    await call(client, dict(base), "① 无任何时间条件")
    await call(client, {**base, "begindate": "2026-09-29 00:00:00",
                        "enddate": "2026-09-30 00:00:00"}, "② begindate=今天00:00")
    await call(client, {**base, "begindate": "2026-09-29 00:00:00"}, "③ 只给 begindate=今天")
    await call(client, {**base, "enddate": "2026-09-26 00:00:00"}, "④ 只给 enddate=09-26（应只剩更早的）")

    print("\n【分页】全量能否翻到老数据（决定全量是否正确）：")
    for pg in (0, 100, 300):
        post = {"reportparam": {"pagerow": 200, "pagenumber": pg, "pageid": ""},
                "conditionparam": dict(base)}
        r = await client.call(METHOD, post)
        rows = rows_of(r)
        if rows:
            bd = sorted(str(x.get("billdate"))[:10] for x in rows)
            print(f"  第 {pg:4} 页(零基)  {len(rows):4} 行  billdate∈[{bd[0]}~{bd[-1]}]")
        else:
            print(f"  第 {pg:4} 页(零基)   0 行")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
