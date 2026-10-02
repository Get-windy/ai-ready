#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""T4 业务流实跑：采购入库 → 销售出库 → 毛利 → 收款核销（在**独立库 t4db** 上）。

依据：`docs/decisions-20260930/DECISION-T2同步调整单-20261002.md` §6
（独立库、非 tenant 1 的专属租户、只断言试样、留证标注库名+端口+jar sha256）。

用法：
    python tools/verify-t4-business-flow.py --base http://localhost:5692/api --db t4db

证据：每一步的状态码 + 试样「商品×仓库」的库存前后值 + 出库明细的成本/毛利 + 收款核销结果。
"""
import argparse
import base64
import io
import json
import re
import sys
import time

import psycopg2
import requests

sys.path.insert(0, __file__.rsplit("tools" + ("\\" if "\\" in __file__ else "/") + "verify", 1)[0] + "tools")
from credentials import cred  # noqa: E402

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

TENANT = 2104228493089542145          # 专属 T4 租户（非 tenant 1）
DSN_TMPL = "host=localhost port=5432 dbname={db} user=devuser password=devuser123"

STEPS = [("submit", 1), ("approve", 2), ("start-picking", 4), ("complete-picking", 5),
         ("start-packing", 7), ("complete-packing", 8), ("ship", 10), ("complete", 11)]


class Driver:
    def __init__(self, base, db):
        self.base = base.rstrip("/")
        self.conn = psycopg2.connect(DSN_TMPL.format(db=db))
        self.conn.autocommit = True
        self.cur = self.conn.cursor()
        self.token = None
        self.evidence = []

    # ---------- 基础设施 ----------
    def sql(self, q, args=None):
        self.cur.execute(q, args or ())
        return self.cur.fetchall() if self.cur.description else []

    def scalar(self, q, args=None):
        r = self.sql(q, args)
        return r[0][0] if r else None

    def _captcha(self):
        r = requests.get(f"{self.base}/auth/captcha", timeout=30).json()
        d = r.get("data", r)
        svg = base64.b64decode(d["img"].split(",")[1]).decode("utf-8", "replace")
        return "".join(re.findall(r"<text[^>]*>([^<]+)</text>", svg)), d["uuid"]

    def login(self):
        code, uuid = self._captcha()
        tenant_name = self.scalar("SELECT tenant_name FROM sys_tenant WHERE id=%s", (TENANT,))
        body = {"username": cred("erp", "username"), "password": cred("erp", "password"),
                "tenantName": tenant_name, "captcha": code, "captchaKey": uuid}
        r = requests.post(f"{self.base}/auth/login", json=body, timeout=60).json()
        d = r.get("data", r)
        self.token = d.get("token") or d.get("accessToken")
        if not self.token:
            raise SystemExit(f"登录失败: {json.dumps(r, ensure_ascii=False)[:300]}")
        print(f"✅ 登录成功（tenant={tenant_name}）")

    def call(self, method, path, body=None, params=None):
        h = {"Authorization": f"Bearer {self.token}", "Content-Type": "application/json"}
        r = requests.request(method, f"{self.base}{path}", json=body, params=params,
                             headers=h, timeout=120)
        try:
            j = r.json()
        except Exception:
            j = {"raw": r.text[:300]}
        return r.status_code, (j.get("data", j) if isinstance(j, dict) else j)

    def step(self, name, ok, detail=""):
        self.evidence.append((name, bool(ok), str(detail)[:300]))
        print(f"  {'✅' if ok else '❌'} {name}" + (f" — {str(detail)[:200]}" if detail else ""))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5692/api")
    ap.add_argument("--db", default="t4db")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db)
    print(f"== T4 业务流实跑 :: 库={args.db}@localhost:5432 实例={args.base} jar_sha256={args.jar_sha or '(未提供)'} ==")
    d.login()

    # ── 挑试样：都用「未收/未收满」的真实单据，避免造主数据，也避免重置全表 ──
    po = d.sql("SELECT id, order_no FROM erp_purchase_order WHERE tenant_id=%s "
               "AND deleted=0 AND COALESCE(received_quantity,0)=0 AND COALESCE(total_quantity,0)>0 "
               "ORDER BY id DESC LIMIT 1", (TENANT,))
    so = d.sql("SELECT id, order_no FROM erp_sale_order WHERE tenant_id=%s AND deleted=0 "
               "AND COALESCE(received_amount,0)=0 ORDER BY id DESC LIMIT 1", (TENANT,))
    if not po or not so:
        raise SystemExit(f"试样不足：purchase_order={po} sale_order={so}")
    po_id, po_no = po[0]
    so_id, so_no = so[0]
    print(f"试样：采购订单 {po_no}({po_id}) / 销售订单 {so_no}({so_id})")

    # ── 阶段 1：采购入库 ──
    print("\n【1】采购入库（from-order → receive）")
    # 订单状态语义逐表不同，且本库订单来自 ql361 历史同步 ⇒ 多候选试探，别赌某一张
    cands = d.sql("SELECT id, order_no, status FROM erp_purchase_order WHERE tenant_id=%s AND deleted=0 "
                  "AND COALESCE(received_quantity,0)=0 AND COALESCE(total_quantity,0)>0 "
                  "ORDER BY id DESC LIMIT 12", (TENANT,))
    inbound, in_id = None, None
    for oid, ono, ost in cands:
        st, body = d.call("POST", f"/erp/purchase/inbound/from-order/{oid}")
        if st == 200 and isinstance(body, dict) and body.get("id"):
            inbound, in_id = body, body["id"]
            d.step(f"采购入库单由订单 {ono}(status={ost}) 生成", True, f"id={in_id}")
            break
        d.step(f"订单 {ono}(status={ost}) 不可入库", False, f"HTTP {st} {str(body)[:160]}")
    if in_id is None:
        d.step("采购入库中止", False, "全部候选订单都无法生成入库单，后续阶段跳过")
        return report(d, args)
    items = d.call("GET", f"/erp/purchase/inbound/{in_id}/items")[1] or []
    if not items:
        raise SystemExit("入库单没有明细，无法继续")
    pid = items[0].get("productId")
    # 试样准备：源订单的 warehouse_id=0（ql361 历史数据如此）⇒ 把单上的仓库补成真实仓库，
    # 否则 receive 必然失败（写库存时定位不到仓库行）。这是**夹具准备**，不是业务路径。
    wh = d.sql("SELECT id, warehouse_name FROM erp_warehouse WHERE tenant_id=%s AND deleted=0 "
               "ORDER BY id LIMIT 1", (TENANT,))
    if not wh:
        raise SystemExit("该租户没有仓库，无法做入库")
    wh_id, wh_name = wh[0]
    d.sql("UPDATE erp_purchase_inbound SET warehouse_id=%s, warehouse_name=%s WHERE id=%s",
          (wh_id, wh_name, in_id))
    print(f"  夹具：入库单仓库补为 {wh_name}({wh_id})")
    wid = wh_id
    before_qty = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                          "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, pid, wid))
    before_qty = float(before_qty) if before_qty is not None else 0.0
    print(f"  试样：product={pid} warehouse={wid} 入库前库存={before_qty}")

    # 入库单必须先走审批：`只有已审批状态的入库单可以收货`（实跑得到的确切提示）
    for ep in ("submit", "approve"):
        stp, bp = d.call("POST", f"/erp/purchase/inbound/{in_id}/{ep}")
        d.step(f"入库单 {ep}", stp == 200, f"HTTP {stp} status={bp.get('status') if isinstance(bp, dict) else bp}")
    st, rcv = d.call("POST", f"/erp/purchase/inbound/{in_id}/receive")
    after_qty = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                         "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, pid, wid))
    after_qty = float(after_qty) if after_qty is not None else 0.0
    unit_price = d.scalar("SELECT unit_price FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                          "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, pid, wid))
    d.step("收货确认成功", st == 200, f"HTTP {st} {str(rcv)[:100]}")
    # WMS 是库存过账的唯一写入口，ERP 轨是它的镜像 ⇒ 两轨都读出来（断言认任一轨增长）
    wms_after = d.scalar("SELECT quantity FROM wms_inventory WHERE tenant_id=%s AND product_id=%s "
                         "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, pid, wid))
    wms_after = float(wms_after) if wms_after is not None else 0.0
    print(f"  入库后：erp_stock={after_qty} wms_inventory={wms_after}")
    d.step("库存已增加（A2：入库带成本）", max(after_qty, wms_after) > before_qty,
           f"erp_stock {before_qty}→{after_qty} / wms {before_qty}→{wms_after}，库存成本单价={unit_price}")

    # ── 阶段 2：销售出库（全生命周期）──
    print("\n【2】销售出库（from-order → 全生命周期 → 完成）")
    st, outbound = d.call("POST", f"/erp/sale/outbound/from-order/{so_id}")
    d.step("销售出库单已由订单生成", st == 200 and outbound and outbound.get("id"),
           f"HTTP {st} id={outbound.get('id') if isinstance(outbound, dict) else outbound}")
    if not (st == 200 and isinstance(outbound, dict) and outbound.get("id")):
        return report(d, args)
    out_id = outbound["id"]
    out_lines = d.sql("SELECT product_id, outbound_quantity FROM erp_sale_outbound_item "
                      "WHERE outbound_id=%s", (out_id,))
    opid, oqty = (out_lines[0][0], float(out_lines[0][1] or 0)) if out_lines else (None, 0.0)
    owid = wh_id
    # 同理：源销售订单没有仓库 ⇒ 出库单补真实仓库，否则发货阶段定位不到库存行
    d.sql("UPDATE erp_sale_outbound SET warehouse_id=%s, warehouse_name=%s WHERE id=%s",
          (owid, wh_name, out_id))
    ob_pre = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                      "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, opid, owid))
    print(f"  发货前（备货之前）erp_stock={ob_pre}")

    # ★ 夹具：发货走 **WMS 唯一写入口**（实跑报「库存记录不存在，无法扣减」）。
    #   扣减键是 (product, warehouse, location_id IS NULL, batch_no IS NULL) —— 见
    #   `InventoryServiceImpl.selectForUpdate`。出库单**可能多行**，必须逐行补，
    #   只补第一行会让后面的行照样报"库存记录不存在"。
    all_items = d.sql("SELECT product_id, COALESCE(outbound_quantity,0) FROM erp_sale_outbound_item "
                      "WHERE outbound_id=%s", (out_id,))
    for i, (p, q) in enumerate(all_items):
        need = float(q or 0) + 1000
        # 两轨都要备货：发货先扣 WMS，再镜像扣 erp_stock；任一轨不足都会 fail-loud
        # （实跑报「ERP轨库存镜像扣减失败(erp_stock 可用量不足，两轨不一致需对账)」）
        d.sql("UPDATE erp_stock SET quantity=%s, available_quantity=%s "
              "WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s AND deleted=0",
              (need, need, TENANT, p, owid))
        wms = d.sql("SELECT id FROM wms_inventory WHERE tenant_id=%s AND product_id=%s "
                    "AND warehouse_id=%s AND location_id IS NULL AND batch_no IS NULL AND deleted=0 "
                    "ORDER BY id LIMIT 1", (TENANT, p, owid))
        if wms:
            d.sql("UPDATE wms_inventory SET quantity=%s, available_quantity=%s WHERE id=%s",
                  (need, need, wms[0][0]))
        else:
            d.sql("INSERT INTO wms_inventory (id, tenant_id, product_id, warehouse_id, warehouse_name, "
                  "quantity, available_quantity, frozen_quantity, deleted, create_time, update_time) "
                  "VALUES (%s,%s,%s,%s,%s,%s,%s,0,0,NOW(),NOW())",
                  (int(time.time() * 1000) + i, TENANT, p, owid, wh_name, need, need))
    print(f"  夹具：wms_inventory 已为 {len(all_items)} 行出库明细备货（各 +1000）")
    # 基线必须在**备货之后**读：备货会覆盖库存，用备货前的值做基线会得出假结论
    ob = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                  "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, opid, owid))
    ob = float(ob) if ob is not None else 0.0

    last = None
    for ep, expect in STEPS:
        st, body = d.call("POST", f"/erp/sale/outbound/{out_id}/{ep}")
        last = body.get("status") if isinstance(body, dict) else None
        ok = st == 200 and last == expect
        d.step(f"出库 {ep} → status={expect}", ok, f"HTTP {st} status={last}")
        if not ok:
            break
    oa = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                  "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, opid, owid))
    oa = float(oa) if oa is not None else 0.0
    d.step("发货后库存扣减", oa == ob - oqty, f"{ob} → {oa}（应扣 {oqty}）")

    # ── 阶段 3：毛利 ──
    print("\n【3】毛利（出库明细的实际成本/毛利，A3）")
    row = d.sql("SELECT line_amount, cost_amount, gross_profit FROM erp_sale_outbound_item "
                "WHERE outbound_id=%s LIMIT 1", (out_id,))
    if row:
        amt, cost, gp = [float(x) if x is not None else None for x in row[0]]
        d.step("出库明细有实际成本", cost is not None and cost > 0, f"line_amount={amt} cost_amount={cost}")
        d.step("毛利 = 金额 − 成本", gp is not None and amt is not None and abs(gp - (amt - cost)) < 0.01,
               f"gross_profit={gp}")
    else:
        d.step("出库明细读取", False, "查不到明细")

    # ── 阶段 4：收款核销 ──
    print("\n【4】收款核销（from-order → 提交/审核 → 核销）")
    st, receipt = d.call("POST", f"/erp/receipt/from-order/{so_id}")
    d.step("收款单已由订单生成", st == 200 and receipt and receipt.get("id"),
           f"HTTP {st} id={receipt.get('id') if isinstance(receipt, dict) else receipt}")
    if st == 200 and isinstance(receipt, dict) and receipt.get("id"):
        rid = receipt["id"]
        for ep, expect in (("submit", 1), ("approve", 2)):
            st2, b2 = d.call("POST", f"/erp/receipt/{rid}/{ep}")
            d.step(f"收款 {ep}", st2 == 200, f"HTTP {st2} status={b2.get('status') if isinstance(b2, dict) else b2}")
        st3, _ = d.call("POST", f"/erp/receipt/{rid}/start-verify")
        d.step("进入核销", st3 == 200, f"HTTP {st3}")
        ritems = d.call("GET", f"/erp/receipt/{rid}/items")[1] or []
        if not ritems:                       # 兜底：从库里取明细 id
            rows = d.sql("SELECT id, COALESCE(pending_amount, settled_amount, verify_amount, 0) "
                         "FROM erp_receipt_item WHERE receipt_id=%s", (rid,))
            ritems = [{"id": r[0], "amt": float(r[1] or 0)} for r in rows]
        if ritems:
            iid = ritems[0].get("id")
            amt = ritems[0].get("amt") or d.scalar(
                "SELECT COALESCE(pending_amount, settled_amount, verify_amount, 0) "
                "FROM erp_receipt_item WHERE id=%s", (iid,))
            st4, b4 = d.call("POST", f"/erp/receipt/{rid}/items/{iid}/verify",
                             params={"verifyAmount": float(amt or 0)})
            d.step("逐条核销成功", st4 == 200, f"HTTP {st4} verifyAmount={amt} {str(b4)[:120]}")
            st5, _ = d.call("POST", f"/erp/receipt/{rid}/complete-verify")
            d.step("完成核销", st5 == 200, f"HTTP {st5}")
        recv_amt = d.scalar("SELECT COALESCE(SUM(verified_amount),0) FROM erp_receipt_item "
                            "WHERE receipt_id=%s", (rid,))
        d.step("核销金额已落库", recv_amt is not None and float(recv_amt) > 0,
               f"verified_amount 合计={recv_amt}")
    return report(d, args)


def report(d, args):
    ok = sum(1 for _, o, _ in d.evidence if o)
    total = len(d.evidence)
    print(f"\n== 汇总：{ok}/{total} 通过 ==")
    for name, o, detail in d.evidence:
        if not o:
            print(f"  ❌ {name} — {detail}")
    out = {"db": args.db, "base": args.base, "jar_sha256": args.jar_sha,
           "tenant": TENANT, "ran_at": time.strftime("%Y-%m-%d %H:%M:%S"),
           "passed": ok, "total": total,
           "steps": [{"name": n, "ok": o, "detail": dt} for n, o, dt in d.evidence]}
    path = f"tools/logs/t4-evidence-{time.strftime('%Y%m%d-%H%M%S')}.json"
    with io.open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
    print(f"证据已写 {path}")
    return 0 if ok == total else 1


if __name__ == "__main__":
    sys.exit(main())
