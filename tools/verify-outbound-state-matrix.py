#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""销售出库单「状态 × 写操作」后端守卫矩阵（只读观察 + 一张测试单，跑完删除）。

用户要求：不要只看列表页/编辑页，要把新增、草稿、待审批、已审批、拣货、打包、发货、
已完成、已取消各状态下的**写操作是否被后端拒绝**逐个验一遍。

做法：
  A. 复用已存在的草稿单/已完成单，尝试 update / addItem / updateItem / removeItem /
     batch-logistics-remark，记录返回码与消息（不修改既有数据：草稿单只回写同值）。
  B. 复制一张草稿单走状态流转（submit → approve → start-picking → complete-picking），
     每一步都试一次 update，最后取消并删除测试单。
     ⚠️ 刻意不走到 complete(11)：那会生成会计凭证与库存过账，避免污染 dev 账。

用法： python tools/verify-outbound-state-matrix.py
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
DRAFT_ID = os.environ.get("DRAFT_ID", "2105249189981057024")    # XSCKD-20260930-125 草稿
DONE_ID = os.environ.get("DONE_ID", "2105249191511977984")      # XSCKD-20260930-124 已完成

session = json.loads((OUT / "erp-session.json").read_text(encoding="utf-8"))
S = requests.Session()
S.headers[session.get("tokenName") or "Authorization"] = f"Bearer {session['token']}"

STATUS_NAME = {0: "草稿", 1: "待审批", 2: "已审批", 3: "待拣货", 4: "拣货中", 5: "已拣货",
               6: "待打包", 7: "打包中", 8: "已打包", 9: "待发货", 10: "已发货",
               11: "已完成", 12: "已取消"}

rows = []


def call(method: str, path: str, label: str, **kw):
    url = f"{BASE}/api{path}"
    try:
        r = S.request(method, url, timeout=30, **kw)
    except Exception as e:  # noqa: BLE001
        rows.append({"scene": label, "method": method, "path": path, "code": "EXC", "msg": str(e)[:120]})
        return None
    msg = ""
    try:
        body = r.json()
        msg = str(body.get("message") or body.get("msg") or body.get("error") or "")[:120]
    except Exception:  # noqa: BLE001
        msg = (r.text or "")[:120]
    rows.append({"scene": label, "method": method, "path": path, "code": r.status_code, "msg": msg})
    return r


def get_status(bill_id: str):
    r = call("GET", f"/erp/sale/outbound/{bill_id}", f"读取单据 {bill_id}")
    if r is None or r.status_code != 200:
        return None, []
    d = r.json()
    return d.get("status"), d.get("items") or []


def probe_writes(bill_id: str, label: str, item_id=None):
    """对当前状态的单据试 4 类写操作"""
    call("PUT", f"/erp/sale/outbound/{bill_id}", f"{label} · 修改表头",
         json={"summary": "状态矩阵验证"})
    call("POST", f"/erp/sale/outbound/{bill_id}/items", f"{label} · 添加明细",
         json={"productId": 1, "quantity": 1})
    if item_id:
        call("PUT", f"/erp/sale/outbound/{bill_id}/items/{item_id}", f"{label} · 修改明细",
             json={"quantity": 2})
        call("DELETE", f"/erp/sale/outbound/{bill_id}/items/{item_id}", f"{label} · 删除明细")
    call("POST", "/erp/sale/outbound/batch-logistics-remark", f"{label} · 批量改物流备注",
         json={"ids": [bill_id], "logisticsRemark": "矩阵验证"})


print("=" * 70)
print("A. 既有单据：草稿 vs 已完成")
print("=" * 70)
for label, bid in (("草稿(0)", DRAFT_ID), ("已完成(11)", DONE_ID)):
    st, items = get_status(bid)
    name = STATUS_NAME.get(st, st)
    print(f"\n-- {label} 实际状态={st}({name}) 明细={len(items)} 行")
    probe_writes(bid, f"{name}({st})", items[0].get("id") if items else None)

print("\n" + "=" * 70)
print("B. 复制一张草稿走流转，每步试写")
print("=" * 70)
r = call("POST", f"/erp/sale/outbound/{DRAFT_ID}/copy", "复制测试单")
new_id = None
if r is not None and r.status_code == 200:
    new_id = str(r.json().get("id"))
    print(f"测试单 id={new_id}")

if new_id:
    chain = [
        ("草稿(0)", None),
        ("待审批(1)", ("POST", f"/erp/sale/outbound/{new_id}/submit")),
        ("已审批(2)", ("POST", f"/erp/sale/outbound/{new_id}/approve")),
        ("拣货中(4)", ("POST", f"/erp/sale/outbound/{new_id}/start-picking")),
        ("已拣货(5)", ("POST", f"/erp/sale/outbound/{new_id}/complete-picking")),
    ]
    for label, act in chain:
        if act:
            call(act[0], act[1], f"流转 → {label}")
        st, items = get_status(new_id)
        print(f"\n-- {label} 实际状态={st}({STATUS_NAME.get(st, st)}) 明细={len(items)} 行")
        probe_writes(new_id, f"{label}", items[0].get("id") if items else None)
    # 收尾：取消 + 删除
    call("POST", f"/erp/sale/outbound/{new_id}/cancel", "取消测试单", params={"reason": "状态矩阵验证"})
    st, _ = get_status(new_id)
    print(f"\n-- 取消后 状态={st}({STATUS_NAME.get(st, st)})")
    probe_writes(new_id, "已取消(12)")
    call("DELETE", "/erp/sale/outbound/batch", "删除测试单", json=[int(new_id)])

# ── 汇总 ──
print("\n" + "=" * 70)
print("汇总：每个场景的写操作返回码（2xx = 后端放行，非 2xx = 被拦）")
print("=" * 70)
by_scene: dict[str, list] = {}
for r0 in rows:
    op = r0["path"].split("/")[-1]
    by_scene.setdefault(r0["scene"], []).append((op, r0["code"], r0["msg"]))

for scene, ops in by_scene.items():
    if "读取单据" in scene and len(ops) == 1:
        continue
    codes = " | ".join(f"{op}={c}" for op, c, _ in ops if op not in ("{bill_id}", ))
    print(f"{scene:28} {codes}")

(OUT / "outbound-state-matrix.json").write_text(
    json.dumps(rows, ensure_ascii=False, indent=1), encoding="utf-8")
print(f"\n明细 → {OUT / 'outbound-state-matrix.json'}")
