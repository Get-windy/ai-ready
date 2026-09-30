#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""看某个单据类型的**详情 header** 里到底有哪些字段、哪些有值（诊断「主表字段空」）。

背景：列表接口 `getdatalist` 只给 97 个字段，且部分字段是空串（如 903 费用单的
`dfullname` / `dutyofficer`）；真正完整的值在详情 `getfulldata` 的 header（435 字段）里。
主表落库若只吃列表行，这些列就会空 —— 本脚本用来确认「值到底在不在详情里」。

用法：
    python tools/probe-bill-detail-header.py 903            # 取一条 903 的详情，列出非空字段
    python tools/probe-bill-detail-header.py 903 dfullname dutyofficer summary
"""
from __future__ import annotations

import asyncio
import io
import json
import os
import sys
from pathlib import Path

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402
from credentials import cred                               # noqa: E402

DSN = os.environ.get("ERP_DSN", "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb")


async def main() -> None:
    bill_type = sys.argv[1] if len(sys.argv) > 1 else "903"
    wanted = sys.argv[2:]

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute(
        "select data->>'billid', data->>'billcode' from sync_records "
        "where bill_type=%s and data->>'billid' is not null order by created_at desc limit 1",
        (bill_type,),
    )
    row = cur.fetchone()
    if not row:
        print(f"sync_records 里没有 {bill_type} 的记录，先跑一次该类型的同步")
        return
    billid, billcode = row
    print(f"{bill_type} 取样例: billcode={billcode} billid={billid}\n")

    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    detail = await client.get_bill_detail(bill_type, str(billid))
    await auth.close()

    if not detail:
        print("详情接口没返回数据")
        return
    header = detail.get("header") or {}
    body = detail.get("body") or []
    print(f"header 字段数={len(header)}  body 行数={len(body)}\n")

    if wanted:
        print("=== 指定字段 ===")
        for k in wanted:
            v = header.get(k)
            print(f"  {k} = {v!r}   (列表行里的值为 {_list_value(conn, bill_type, billid, k)!r})")
    else:
        nonempty = {k: v for k, v in header.items() if v not in (None, "", 0, "0")}
        print(f"=== header 非空字段 {len(nonempty)}/{len(header)} ===")
        for k, v in nonempty.items():
            print(f"  {k} = {v!r}")


def _list_value(conn, bill_type: str, billid: str, field: str):
    with conn.cursor() as c:
        c.execute(
            "select data->>%s from sync_records where bill_type=%s and data->>'billid'=%s limit 1",
            (field, bill_type, billid),
        )
        r = c.fetchone()
    return r[0] if r else None


if __name__ == "__main__":
    asyncio.run(main())
