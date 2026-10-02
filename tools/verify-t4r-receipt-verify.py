#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""T4-R 收口：收款单「逐条核销」真的把 `verified_amount` 写进去了吗？

## 为什么单独立一项

T4 业务流实跑时，「收款核销」这一段 20/23 里有 1 项没过：
`SELECT SUM(verified_amount) FROM erp_receipt_item WHERE receipt_id=…` 恒为 0。
当时没定论 —— 可能的解释有三种（`start-verify` 没成功 / `verifyAmount` 参数没传到 /
核销走的是 `/write-off` 那条路而不是逐条 verify），逐个试才有结论。

## 本脚本做什么

按正常链路走完整段，并在**每一步之后**把库里的关键列读出来：
`from-order` → `submit` → `approve` → `start-verify` → `items/{id}/verify` → `complete-verify`，
断言 `erp_receipt_item.verified_amount > 0` 且 `erp_receipt.status = 已核销`。

    python tools/verify-t4r-receipt-verify.py --base http://localhost:5694/api --db devdb
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from erp_driver import Driver, write_evidence  # noqa: E402

TENANT = 2104228493089542145


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5694/api")
    ap.add_argument("--db", default="devdb")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db, TENANT)
    print(f"== T4-R 收款核销 :: 库={args.db} 实例={args.base} tenant={TENANT} ==")
    d.login()

    so = d.sql("SELECT id, order_no FROM erp_sale_order WHERE tenant_id=%s AND deleted=0 "
               "ORDER BY id DESC LIMIT 1", (TENANT,))
    if not so:
        d.step("取到销售订单", False, "无候选")
        return write_evidence(d, "t4r-receipt-verify", {"jar_sha256": args.jar_sha})
    so_id, so_no = so[0]

    st, receipt = d.call("POST", f"/erp/receipt/from-order/{so_id}")
    rid = receipt.get("id") if isinstance(receipt, dict) else None
    d.step("收款单已由订单生成", st == 200 and rid is not None,
           f"order={so_no} HTTP={st} id={rid} {d.err_text()[:120]}")
    if rid is None:
        return write_evidence(d, "t4r-receipt-verify", {"jar_sha256": args.jar_sha})

    # ⚠️ 关键：`createFromOrder` 只建单头（`createReceipt(receipt, null)`），**不带明细**，
    #    而 `addItem` 又要求单据处于**草稿**状态 ⇒ 顺序必须是「先加明细、再 submit」。
    #    T4 第一次跑时漏了这一步，于是"没有明细可核销"，`verified_amount` 恒为 0 ——
    #    当时把它当成核销功能有问题，其实是**试样没造全**。
    order_amount = float(d.scalar("SELECT COALESCE(total_amount, 0) FROM erp_sale_order WHERE id=%s", (so_id,)) or 0)
    st_item, item = d.call("POST", f"/erp/receipt/{rid}/items", {
        "orderId": so_id, "orderNo": so_no,
        "orderAmount": order_amount, "pendingAmount": order_amount,
    })
    iid = item.get("id") if isinstance(item, dict) else None
    d.step("草稿态下添加核销明细", st_item == 200 and iid is not None,
           f"HTTP={st_item} itemId={iid} orderAmount={order_amount} {d.err_text()[:110]}")
    if iid is None:
        return write_evidence(d, "t4r-receipt-verify", {"jar_sha256": args.jar_sha})

    for ep, expect in (("submit", 1), ("approve", 2)):
        st2, b2 = d.call("POST", f"/erp/receipt/{rid}/{ep}")
        cur = b2.get("status") if isinstance(b2, dict) else None
        d.step(f"收款单 {ep} → status={expect}", st2 == 200 and cur == expect,
               f"HTTP={st2} status={cur} {d.err_text()[:110]}")

    # 状态码口径（ReceiptStatus）：0 草稿 / 1 待审批 / 2 已审批 / 3 已拒绝 / 4 待核销 /
    # 5 核销中 / 6 已核销 / 7 已完成 / 8 已取消
    st3, _ = d.call("POST", f"/erp/receipt/{rid}/start-verify")
    db_status = d.scalar("SELECT status FROM erp_receipt WHERE id=%s", (rid,))
    d.step("进入核销（start-verify）后库中状态=5(核销中)", st3 == 200 and int(db_status or -1) == 5,
           f"HTTP={st3} db.status={db_status} {d.err_text()[:110]}")

    amt = float(d.scalar("SELECT COALESCE(pending_amount, 0) FROM erp_receipt_item WHERE id=%s", (iid,)) or 0)
    if amt <= 0:
        amt = order_amount
        d.step("明细 pending_amount 为 0，改用订单金额做核销量", True, f"核销量={amt}")

    st4, _ = d.call("POST", f"/erp/receipt/{rid}/items/{iid}/verify", params={"verifyAmount": amt})
    row = d.sql("SELECT verify_amount, verified_amount, verify_status FROM erp_receipt_item WHERE id=%s", (iid,))
    va, vad, vs = row[0] if row else (None, None, None)
    d.step("逐条核销后明细 verified_amount > 0", st4 == 200 and vad is not None and float(vad) > 0,
           f"HTTP={st4} verify_amount={va} verified_amount={vad} verify_status={vs} {d.err_text()[:110]}")

    st5, _ = d.call("POST", f"/erp/receipt/{rid}/complete-verify")
    final = d.scalar("SELECT status FROM erp_receipt WHERE id=%s", (rid,))
    total = d.scalar("SELECT COALESCE(SUM(verified_amount),0) FROM erp_receipt_item WHERE receipt_id=%s", (rid,))
    d.step("完成核销后单头状态=6(已核销)", st5 == 200 and int(final or -1) == 6,
           f"HTTP={st5} db.status={final} {d.err_text()[:110]}")
    d.step("核销金额已落库（合计 > 0）", total is not None and float(total) > 0,
           f"SUM(verified_amount)={total}")

    return write_evidence(d, "t4r-receipt-verify", {"jar_sha256": args.jar_sha})


if __name__ == "__main__":
    sys.exit(main())
