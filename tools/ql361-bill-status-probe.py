# -*- coding: utf-8 -*-
"""探 ql361 单据的「状态」字段值域与含义（只读）。

背景：同步把 ql361 的 `status` 直接写进了我们的单据表（映射 `("status",["status"],"to_int")`），
但两边的值域完全不同 —— 我们的 `OutboundStatus` 是 0草稿/1待审批/2已审批/…/11已完成/12已取消，
而同步进来的 4 万条销售出库单**几乎全是 20**，说明是 ql361 自己的编码。
本脚本把 ql361 单据列表里所有以 status/state/check/audit 结尾的字段都 dump 出来，
按取值分组看分布，从而反推值域（重点是「哪一个是过账状态」）。

用法: python tools/ql361-bill-status-probe.py [bill_type]   # 默认 601 销售出库单
"""
from __future__ import annotations

import asyncio
import io
import json
import os
import sys
from collections import Counter, defaultdict
from pathlib import Path
from credentials import cred

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

METHOD = "cc.erp.bll.bill.billbllmanager.getdatalist"
# 与 ql361_mapping 里一致的分页口径：pagenumber 是 0-based、大写键
RP = {"pagenumber": 0, "pagerow": 500, "pageid": "", "sortname": "billdate", "sortorder": "desc"}


def rows_of(r):
    if isinstance(r, list):
        return r
    if isinstance(r, dict):
        d = r.get("data") or {}
        if isinstance(d, dict):
            return d.get("datasource") or []
    return []


async def main() -> None:
    bt = sys.argv[1] if len(sys.argv) > 1 else "601"
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}），单据类型 {bt}\n")

    r = await client.call(METHOD, {"reportparam": dict(RP),
                                   "conditionparam": {"billtype": bt, "showstop": "2"}})
    data = rows_of(r)
    print(f"取回 {len(data)} 行\n")
    if not data:
        await auth.close()
        return

    # 找出所有像「状态」的字段
    keys = [k for k in data[0]
            if any(w in k.lower() for w in ("status", "state", "check", "audit", "post", "flag"))]
    print("疑似状态字段:", keys, "\n")
    for k in keys:
        dist = Counter(str(x.get(k)) for x in data)
        if len(dist) > 12:            # 取值太多的多半不是状态
            continue
        print(f"  {k:22} 取值分布: {dict(dist.most_common(12))}")

    # 状态字段与「单据号/日期」对照，便于人工判断哪个是过账
    st_key = next((k for k in ("status", "billstatus") if k in data[0]), keys[0] if keys else None)
    if st_key:
        print(f"\n按 {st_key} 分组看样本（单据号 / 日期 / ifsettledtext / auditdate）:")
        groups = defaultdict(list)
        for x in data:
            groups[str(x.get(st_key))].append(x)
        for v, items in sorted(groups.items()):
            s = items[0]
            print(f"  {st_key}={v:4} 共{len(items):4}条  例: {s.get('billcode')} {str(s.get('billdate'))[:10]} "
                  f"审核={str(s.get('auditdate'))[:10]} 结算={s.get('ifsettledtext')} "
                  f"statusname={s.get('statusname') or s.get('billstatusname') or ''}")

    (ROOT / "tools" / "out" / f"ql361-billstatus-{bt}.json").write_text(
        json.dumps(data[:5], ensure_ascii=False, indent=1, default=str), encoding="utf-8")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
