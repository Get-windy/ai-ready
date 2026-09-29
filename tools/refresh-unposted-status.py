#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""状态刷新：拿本地「没走完」的单据去源端核对最新状态（只读源端 + 回写本地状态）。

★ 口径（用户 2026-09-29 定）：
  - **已过账的单据不可再改**，刷它没意义（要改只能红冲，而红冲单是当天新建的，
    会被常规增量自然抓到）。所以刷新目标**只取本地未过账的单据**（草稿/待审批）。
    目标集从 11 万条降到几十条，秒级完成。
  - **看源端有没有新单**：同一趟比对顺带就出来了（源端未过账里有、本地没有的 = 新单）。

做法（**集合比对**，不是逐条查）：
  1. 源端拉「所有未过账单据」（`conditionparam.status = 10 草稿 / 11 审核中`，实测精确生效）
  2. 本地拉「所有未过账单据」
  3. `本地 - 源端` ⇒ 这些单据在源端已经**不是未过账**了（多半已记账）⇒ 回写为已完成
     `源端 - 本地` ⇒ 源端有本地没有的未过账单据 ⇒ **新单**（等增量拉，或这里直接列出来）

  ⚠️ 为什么不用 `conditionparam.billcode` 逐条精确查：实测**不可靠** ——
     有单据用 billcode 查返回空，但它明明出现在 `status=10` 的列表里。

用法：
    python tools/refresh-unposted-status.py            # 预演，只报告不改
    python tools/refresh-unposted-status.py --apply    # 真正回写
"""
from __future__ import annotations

import asyncio
import io
import os
import sys
from pathlib import Path

import psycopg2
from credentials import cred

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")
TENANT = os.environ.get("ERP_TENANT", "2104228493089542145")
METHOD = "cc.erp.bll.bill.billbllmanager.getdatalist"

# 目标表 → (单据号列, 单据类型, 本地「未过账」状态码, 源端「未过账」状态码, 过账后应置为)
#   erp_sale_outbound: 我方 0=草稿 1=待审批 → 过账后 11=已完成
JOBS = [
    ("erp_sale_outbound", "outbound_no", "601", {0, 1}, {10, 11}, 11),
]


def rows_of(r):
    if isinstance(r, list):
        return r
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


async def remote_unposted(client, bill_type: str, src_statuses):
    """拉源端全部未过账单据 {单号: (状态码, 状态名)}"""
    out = {}
    for st in sorted(src_statuses):
        page = 0
        while page <= 60:                      # 11 万条也才 60 页，未过账的更少
            r = await client.call(METHOD, {
                "reportparam": {"pagerow": 200, "pagenumber": page, "pageid": ""},
                "conditionparam": {"billtype": int(bill_type), "showstop": "2", "status": st},
            })
            rows = rows_of(r)
            if not rows:
                break
            for x in rows:
                code = str(x.get("billcode") or "")
                if code:
                    out[code] = (x.get("status"), x.get("statusname"))
            page += 1
            await asyncio.sleep(0.1)
    return out


async def main() -> None:
    apply_changes = "--apply" in sys.argv
    conn = psycopg2.connect(**DB)
    conn.autocommit = True
    cur = conn.cursor()

    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)

    for table, no_col, bill_type, local_unposted, src_unposted, posted_target in JOBS:
        print(f"\n{'='*70}\n【{table}】单据类型 {bill_type}\n{'='*70}")

        cur.execute(f"SELECT id, {no_col} FROM {table} "
                    f"WHERE tenant_id = %s AND deleted = 0 AND status = ANY(%s)",
                    (TENANT, sorted(local_unposted)))
        local = {r[1]: r[0] for r in cur.fetchall()}
        print(f"本地未过账: {len(local)} 条")

        remote = await remote_unposted(client, bill_type, src_unposted)
        print(f"源端未过账: {len(remote)} 条（草稿/审核中）")

        # 本地未过账、但源端已经不是未过账 ⇒ 状态变了，要回写
        changed = [c for c in local if c not in remote]
        # 源端未过账、本地没有 ⇒ 新单
        new_ones = [c for c in remote if c not in local]

        print(f"\n▸ 本地未过账中，源端已不是未过账的（需回写为已完成）: {len(changed)} 条")
        for c in changed[:20]:
            print(f"    {c}")
        if apply_changes and changed:
            cur.execute(f"UPDATE {table} SET status = %s, update_time = now() "
                        f"WHERE id = ANY(%s)", (posted_target, [local[c] for c in changed]))
            print(f"    已回写 {cur.rowcount} 条 → status={posted_target}")

        print(f"\n▸ 源端有、本地没有的未过账单据（= 新单，等增量拉）: {len(new_ones)} 条")
        for c in new_ones[:20]:
            st, nm = remote[c]
            print(f"    {c}  源端状态={nm}({st})")

    if not apply_changes:
        print("\n（预演模式，未回写。加 --apply 才真正更新）")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
