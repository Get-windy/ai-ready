#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""为「销售出库单 → 各状态 UI 只读验证」造几张测试单，并在验证后清理。

为什么要造：库里现行数据只有 草稿(0)/待审批(1)/已完成(11)，缺 已审批(2)/拣货中(4)/
已拣货(5)/已取消(12)，而这几个状态正是要验证「非草稿一律只读」的地方。

做法：从一张**本租户**草稿单复制，再走 submit / approve / start-picking / complete-picking
链路（刻意不走到 ship/complete —— 那会产生库存过账与会计凭证，避免污染 dev 账）。

用法：
    python tools/make-outbound-test-bills.py           # 造单，写 tools/out/outbound-test-bills.json
    python tools/make-outbound-test-bills.py --clean   # 按上面的 json 删除测试单
"""
from __future__ import annotations

import io
import json
import os
import sys
from pathlib import Path

import requests

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

HERE = Path(__file__).resolve().parent
OUT = HERE / "out"
BASE = os.environ.get("ERP_BASE", "http://127.0.0.1:5655")
# 本租户(2104228493089542145)的草稿单，用作复制源
SRC_DRAFT = os.environ.get("SRC_DRAFT", "2105229129963008000")
OUTFILE = OUT / "outbound-test-bills.json"

session = json.loads((OUT / "erp-session.json").read_text(encoding="utf-8"))
S = requests.Session()
S.headers[session.get("tokenName") or "Authorization"] = f"Bearer {session['token']}"


def call(method, path, **kw):
    r = S.request(method, f"{BASE}/api{path}", timeout=180, **kw)
    ok = 200 <= r.status_code < 300
    try:
        body = r.json()
    except Exception:  # noqa: BLE001
        body = {}
    print(f"  {method:6} {path:60} -> {r.status_code} {'' if ok else str(body)[:100]}")
    return body if ok else None


def status_of(bill_id):
    r = S.get(f"{BASE}/api/erp/sale/outbound/{bill_id}", timeout=60)
    return (r.json() or {}).get("status") if r.status_code == 200 else None


def make(target_status: str, actions):
    got = call("POST", f"/erp/sale/outbound/{SRC_DRAFT}/copy")
    if not got:
        return None
    bid = str(got.get("id"))
    for a in actions:
        call("POST", f"/erp/sale/outbound/{bid}/{a}")
    st = status_of(bid)
    print(f"  == {target_status}: id={bid} 实际 status={st}")
    return bid


if "--clean" in sys.argv:
    ids = [v for v in json.loads(OUTFILE.read_text(encoding="utf-8")).values() if v]
    if ids:
        call("DELETE", "/erp/sale/outbound/batch", json=[int(i) for i in ids])
    print("已清理：", ids)
    sys.exit(0)

print("造测试单（源草稿 %s）" % SRC_DRAFT)
bills = {}
bills["approved-2"] = make("已审批(2)", ["submit", "approve"])
bills["picking-4"] = make("拣货中(4)", ["submit", "approve", "start-picking"])
bills["picked-5"] = make("已拣货(5)", ["submit", "approve", "start-picking", "complete-picking"])
# 已取消(12)：复制一张 → 提交 → 审批 → 取消（cancel 较慢，超时给足）
c = call("POST", f"/erp/sale/outbound/{SRC_DRAFT}/copy")
if c:
    cid = str(c.get("id"))
    for a in ("submit", "approve"):
        call("POST", f"/erp/sale/outbound/{cid}/{a}")
    call("POST", f"/erp/sale/outbound/{cid}/cancel", params={"reason": "状态验证后清理"})
    print(f"  == 已取消(12): id={cid} 实际 status={status_of(cid)}")
    bills["cancelled-12"] = cid

OUTFILE.write_text(json.dumps(bills, ensure_ascii=False, indent=1), encoding="utf-8")
print("\n测试单 →", OUTFILE)
print(json.dumps(bills, ensure_ascii=False, indent=1))
print("\n验证完请执行： python tools/make-outbound-test-bills.py --clean")
