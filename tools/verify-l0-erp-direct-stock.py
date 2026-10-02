#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""L0-5 验收闸门：**未开通 WMS 模块的租户**，ERP 库存全链路不断档。

## 背景（为什么需要这道闸门）

迁移 V11.600.0 把 WMS 拆成可选模块之前，ERP 侧 14 处单据发布的
`InventoryChangeEvent` 由全局监听器**无条件**送进 WMS 的 `InventoryService`。
未用 WMS 的租户 `wms_inventory` 无行 ⇒ 一出库就报
**「库存记录不存在，无法扣减」**，销售/采购流程中断。

这正是租户 `2104228493089542145` 的处境（T4 实跑得到的确切报错）：
它持有 1860 行 `erp_stock`、**0 行 `wms_inventory`** —— 典型的「只买进销存基础模块」。

## 本闸门断言什么

1. 前置：该租户确实**没有**开通 `wms` 模块，且 `wms_inventory` / `wms_inventory_log` 都是 0 行；
2. **采购入库全链路**（from-order → 提交 → 审核 → 逐条收货 → 收货 → 质检 → 确认入库）
   → `erp_stock` 增加（increase 路径，发布方 `PurchaseInboundServiceImpl`）；
3. **销售出库全生命周期**（到发货）→ `erp_stock` 精确扣减（decrease 路径，
   发布方 `SaleOutboundServiceImpl`）—— 这条就是修复前必失败的那条；
4. **销售退货单**（创建 → 提交 → 审核）→ `erp_stock` 增加（increase 路径，
   发布方 `SaleReturnDocServiceImpl`）；
5. 全程 `wms_inventory` / `wms_inventory_log` 行数**恒为 0** —— 证明真的走了 ERP 直写，
   而不是「碰巧 WMS 里也有行」；
6. 全程任何一次响应里都不出现「库存记录不存在，无法扣减」。

## 夹具（明确标注，非业务路径）

- 源单据来自 ql361 历史同步，`warehouse_id=0` ⇒ 把仓库补成真实仓库，否则定位不到库存行；
- 采购订单在 tenant 2104 没有任何质检记录，而 `confirm-warehouse` 有「未检不入库」强制门禁
  ⇒ 通过**质检接口**补一张 PASS 的检验记录（不是直改库）；
- 出库单可能**多行**，必须逐行备 ERP 轨库存（只备第一行会让后面的行照样失败 —— 2026-10-02 实踩）。

## 用法

    python tools/verify-l0-erp-direct-stock.py --base http://localhost:5694/api --db devdb

证据落在 `tools/logs/l0-erp-direct-<时间戳>.json`（含库名/端口/jar sha/时间，便于回溯）。
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
# erp_driver 已经把 stdout 包成 UTF-8（Windows 控制台默认 GBK 会炸中文），**不要再包一次**
from erp_driver import Driver, write_evidence  # noqa: E402

TENANT = 2104228493089542145          # 未开通 WMS 的真实租户（对照样本）
LEGACY_BROKEN_MSG = "库存记录不存在，无法扣减"

OUTBOUND_STEPS = [("submit", 1), ("approve", 2), ("start-picking", 4), ("complete-picking", 5),
                  ("start-packing", 7), ("complete-packing", 8), ("ship", 10), ("complete", 11)]


def stock_qty(d, product_id, warehouse_id):
    v = d.scalar("SELECT quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
                 "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1",
                 (TENANT, product_id, warehouse_id))
    return float(v) if v is not None else 0.0


def wms_rows(d):
    """该租户在 WMS 两表的行数合计 —— 全程必须恒为 0。"""
    a = d.scalar("SELECT COUNT(*) FROM wms_inventory WHERE tenant_id=%s", (TENANT,)) or 0
    b = d.scalar("SELECT COUNT(*) FROM wms_inventory_log WHERE tenant_id=%s", (TENANT,)) or 0
    return int(a), int(b)


def ensure_purchase_order_inspection(d, order_no, quantity):
    """夹具：给采购订单补一张 PASS 的质检记录。

    为什么必须补：`PurchaseInboundServiceImpl.confirmWarehouse` 的「未检不入库」门禁是
    **强制开启**的（`hasPassed("PURCHASE_ORDER", orderNo, null)`），而 tenant 2104
    历史上没有任何质检记录 —— 不补则确认入库必被拒。
    走**质检接口**而不是直改库：口径与线上一致，也顺带验证该接口可用。
    """
    st, body = d.call("POST", "/quality/inspection", {
        "bizType": "PURCHASE_ORDER", "bizNo": order_no, "inspectionType": "INCOMING",
        "quantity": quantity, "sampleQuantity": quantity,
    })
    iid = body.get("id") if isinstance(body, dict) else None
    if st == 200 and iid:
        st2, _ = d.call("POST", f"/quality/inspection/{iid}/complete",
                        {"result": "PASS", "passQuantity": quantity, "failQuantity": 0,
                         "remark": "L0-5 闸门夹具"})
        if st2 == 200:
            return True, f"质检单 {iid} 已置 PASS（接口）"
        return False, f"质检单 {iid} complete 失败 HTTP {st2}"
    return False, f"创建质检单失败 HTTP {st} {d.err_text()}"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5694/api")
    ap.add_argument("--db", default="devdb")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db, TENANT)
    print(f"== L0-5 闸门 :: 库={args.db}@localhost:5432 实例={args.base} "
          f"jar_sha256={args.jar_sha or '(未提供)'} tenant={TENANT} ==")
    d.login()

    # ── 0. 前置：确认这个租户确实「没买 WMS」 ──
    print("\n【0】前置：租户未开通 wms 模块")
    mods = [r[0] for r in d.sql("SELECT module_code FROM sys_tenant_module WHERE tenant_id=%s "
                                "AND deleted=0 AND status=0", (TENANT,))]
    d.step("租户模块清单不含 wms", "wms" not in mods, f"modules={sorted(mods)}")
    wi, wl = wms_rows(d)
    d.step("WMS 两表均为 0 行（基线）", wi == 0 and wl == 0,
           f"wms_inventory={wi} wms_inventory_log={wl}")

    wh = d.sql("SELECT id, warehouse_name FROM erp_warehouse WHERE tenant_id=%s AND deleted=0 "
               "ORDER BY id LIMIT 1", (TENANT,))
    if not wh:
        raise SystemExit("该租户没有仓库，无法做入库")
    wh_id, wh_name = wh[0]
    print(f"  试样仓库：{wh_name}({wh_id})")

    # ── 1. 采购入库全链路（increase 路径）──
    print("\n【1】采购入库全链路（from-order → 提交 → 审核 → 逐条收货 → 收货 → 质检 → 确认入库）")
    cands = d.sql("SELECT id, order_no, status FROM erp_purchase_order WHERE tenant_id=%s AND deleted=0 "
                  "AND COALESCE(received_quantity,0)=0 AND COALESCE(total_quantity,0)>0 "
                  "ORDER BY id DESC LIMIT 12", (TENANT,))
    in_id, po_no = None, None
    for oid, ono, ost in cands:
        st, body = d.call("POST", f"/erp/purchase/inbound/from-order/{oid}")
        if st == 200 and isinstance(body, dict) and body.get("id"):
            in_id, po_no = body["id"], ono
            print(f"  由采购订单 {ono}(status={ost}) 生成入库单 id={in_id}")
            break
    d.step("采购入库单已由订单生成", in_id is not None,
           f"尝试 {len(cands)} 张候选订单" if in_id is None else f"order={po_no} inbound={in_id}")
    if in_id is None:
        return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha, "aborted": True})

    # 夹具：源订单 warehouse_id=0（ql361 历史数据如此），补成真实仓库，否则定位不到库存行
    d.sql("UPDATE erp_purchase_inbound SET warehouse_id=%s, warehouse_name=%s WHERE id=%s",
          (wh_id, wh_name, in_id))

    items = d.call("GET", f"/erp/purchase/inbound/{in_id}/items")[1] or []
    d.step("入库单有明细", bool(items), f"明细数={len(items)}")
    if not items:
        return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha, "aborted": True})
    pid = items[0].get("productId")
    qty0 = float(items[0].get("orderQuantity") or 0)

    for ep in ("submit", "approve"):
        st, _ = d.call("POST", f"/erp/purchase/inbound/{in_id}/{ep}")
        d.step(f"入库单 {ep}", st == 200, f"HTTP {st} {d.err_text()}")

    # ⚠️ 顺序有讲究（2026-10-02 实跑踩到）：`receiveItem` 的门禁是
    #   「只有**已收货状态**的入库单可以处理明细」（PurchaseInboundServiceImpl:545）
    #   ⇒ 必须**先 `receive`（单头置为已收货）**，再逐条 `receiveItem` 填数量。
    #   反过来做会 500「只有已收货状态的入库单可以处理明细」—— 名字上像是反的，但这就是实现。
    st, _ = d.call("POST", f"/erp/purchase/inbound/{in_id}/receive")
    d.step("入库单收货确认（单头置为已收货）", st == 200, f"HTTP {st} {d.err_text()}")

    # 逐条收货：receiveItem 才会把 inbound_quantity 填上；不填则 updateStock 无数量可入库
    total_qty = 0.0
    ok_items = True
    for it in items:
        q = float(it.get("orderQuantity") or 0)
        st, body = d.call("POST", f"/erp/purchase/inbound/{in_id}/items/{it.get('id')}/receive",
                          params={"inboundQuantity": q})
        if st != 200:
            ok_items = False
            d.step(f"明细 {it.get('productCode')} 收货 {q}", False, f"HTTP {st} {d.err_text()}")
            break
        total_qty += q
    d.step("全部明细已逐条收货（写入 inbound_quantity）", ok_items, f"合计入库量={total_qty}")

    # 夹具：补质检记录（未检不入库是强制门禁）
    ok_insp, insp_msg = ensure_purchase_order_inspection(d, po_no, total_qty or 1)
    d.step("采购订单质检已 PASS（夹具，走质检接口）", ok_insp, insp_msg)

    st, _ = d.call("POST", f"/erp/purchase/inbound/{in_id}/quality-check", params={"result": "PASS"})
    d.step("入库单质检", st == 200, f"HTTP {st} {d.err_text()}")

    before_qty = stock_qty(d, pid, wh_id)
    st, _ = d.call("POST", f"/erp/purchase/inbound/{in_id}/warehouse-confirm")
    after_qty = stock_qty(d, pid, wh_id)
    d.step("确认入库（库存在此刻入账）", st == 200, f"HTTP {st} {d.err_text()}")
    d.step("采购入库后 erp_stock 增加", after_qty > before_qty,
           f"product={pid} wh={wh_id} erp_stock {before_qty} → {after_qty}（本条入库量 {qty0}）")

    # ── 2. 销售出库（decrease 路径 —— 修复前必失败的那条）──
    print("\n【2】销售出库（from-order → 全生命周期 → 发货）")
    so = d.sql("SELECT id, order_no FROM erp_sale_order WHERE tenant_id=%s AND deleted=0 "
               "AND COALESCE(received_amount,0)=0 ORDER BY id DESC LIMIT 1", (TENANT,))
    if not so:
        d.step("取到未收款的销售订单", False, "无候选")
        return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha})
    so_id, so_no = so[0]
    st, outbound = d.call("POST", f"/erp/sale/outbound/from-order/{so_id}")
    if not (st == 200 and isinstance(outbound, dict) and outbound.get("id")):
        d.step("销售出库单已生成", False, f"HTTP {st} {d.err_text()}")
        return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha})
    out_id = outbound["id"]
    d.step("销售出库单已生成", True, f"order={so_no} outbound={out_id}")

    d.sql("UPDATE erp_sale_outbound SET warehouse_id=%s, warehouse_name=%s WHERE id=%s",
          (wh_id, wh_name, out_id))
    out_lines = d.sql("SELECT product_id, COALESCE(outbound_quantity,0) FROM erp_sale_outbound_item "
                      "WHERE outbound_id=%s ORDER BY id", (out_id,))
    if not out_lines:
        d.step("出库单有明细", False, "无明细")
        return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha})
    opid, oqty = out_lines[0][0], float(out_lines[0][1] or 0)

    # 夹具：**只备 ERP 轨**（erp_stock），刻意不碰 WMS 任何表 ——
    # 修复前这里必须同时备 wms_inventory 才能发货，那正是「WMS 成了必经中间层」的现场。
    # 出库单可能多行 ⇒ **逐行**备，只备第一行会让后面的行照样报「无库存行」。
    for p, q in out_lines:
        need = float(q or 0) + 1000
        d.sql("UPDATE erp_stock SET quantity=%s, available_quantity=%s WHERE tenant_id=%s "
              "AND product_id=%s AND warehouse_id=%s AND deleted=0", (need, need, TENANT, p, wh_id))
    print(f"  夹具（只备 ERP 轨）：{len(out_lines)} 行出库明细的 erp_stock 各置为 出库量+1000")
    d.step("出库明细全部备货于 ERP 轨", True, f"明细数={len(out_lines)}，首行 product={opid} 应扣 {oqty}")
    ob = stock_qty(d, opid, wh_id)

    lifecycle_ok, err_msgs = True, []
    for ep, expect in OUTBOUND_STEPS:
        st2, b2 = d.call("POST", f"/erp/sale/outbound/{out_id}/{ep}")
        cur = b2.get("status") if isinstance(b2, dict) else None
        if LEGACY_BROKEN_MSG in str(d.last_json):
            err_msgs.append(f"{ep}: {d.err_text()}")
        ok = st2 == 200 and cur == expect
        if not ok:
            lifecycle_ok = False
            d.step(f"出库 {ep} → status={expect}", False, f"HTTP {st2} status={cur} {d.err_text()}")
            break
        d.step(f"出库 {ep} → status={expect}", True, f"HTTP {st2}")
    d.step("出库全生命周期无一次返回「库存记录不存在，无法扣减」", not err_msgs, f"{err_msgs[:2]}")

    oa = stock_qty(d, opid, wh_id)
    d.step("发货后 erp_stock 精确扣减", lifecycle_ok and abs(oa - (ob - oqty)) < 0.001,
           f"product={opid} wh={wh_id} erp_stock {ob} → {oa}（应扣 {oqty}）")

    # ── 3. 销售退货单（increase 路径的另一种发布方）──
    print("\n【3】销售退货单（创建 → 提交 → 审核）")
    st3, doc = d.call("POST", "/erp/sale/return-doc", {
        "warehouseId": wh_id,
        "warehouseName": wh_name,
        "saleOrderId": so_id,
        "saleOrderNo": so_no,
        "status": 0,
        "items": [{"productId": opid, "returnQuantity": oqty, "warehouseId": wh_id}],
    })
    rid = doc.get("id") if isinstance(doc, dict) else None
    d.step("退货单已创建", st3 == 200 and rid is not None, f"HTTP {st3} id={rid} {d.err_text()}")
    if rid is not None:
        before_r = stock_qty(d, opid, wh_id)
        for ep, expect in (("submit", 1), ("approve", 2)):
            st4, b4 = d.call("POST", f"/erp/sale/return-doc/{rid}/{ep}")
            cur = b4.get("status") if isinstance(b4, dict) else None
            d.step(f"退货单 {ep} → status={expect}", st4 == 200 and cur == expect,
                   f"HTTP {st4} status={cur} {d.err_text()}")
        after_r = stock_qty(d, opid, wh_id)
        d.step("审核后 erp_stock 增加（退货入库）", after_r > before_r,
               f"product={opid} wh={wh_id} erp_stock {before_r} → {after_r}（退货量 {oqty}）")

    # ── 4. 终检：WMS 两表仍为 0 行 ──
    print("\n【4】终检：全程没有写任何 WMS 表")
    wi2, wl2 = wms_rows(d)
    d.step("wms_inventory / wms_inventory_log 仍为 0 行（证明走的是 ERP 直写）",
           wi2 == 0 and wl2 == 0, f"wms_inventory={wi2} wms_inventory_log={wl2}")

    # ── 5. L0-6：ERP 侧库存流水（erp_stock_log）──
    # 这是本闸门后加的收口项：走 ERP 直写的租户**必须**能看到库存流水，
    # 否则"基础模块不断档"只做到了"能扣减"，没做到"能追溯"。
    print("\n【5】ERP 侧库存流水 erp_stock_log")
    total = d.scalar("SELECT COUNT(*) FROM erp_stock_log WHERE tenant_id=%s", (TENANT,)) or 0
    d.step("流水表已有本租户的行", int(total) > 0, f"行数={total}")
    # ⚠️ 关键：租户章必须盖上。没盖上会"写入成功但按租户查 0 条"——
    #    这正是本仓记忆里记过的静默故障（写入路径租户盖章机制）。
    unstamped = d.scalar("SELECT COUNT(*) FROM erp_stock_log WHERE tenant_id IS NULL") or 0
    d.step("没有 tenant_id 为 NULL 的流水行（租户章已盖）", int(unstamped) == 0,
           f"tenant_id IS NULL 的行数={unstamped}")

    kinds = d.sql("SELECT change_type, COUNT(*) FROM erp_stock_log WHERE tenant_id=%s "
                  "GROUP BY change_type ORDER BY change_type", (TENANT,))
    kinds_map = {r[0]: int(r[1]) for r in kinds}
    d.step("三种变动类型都有覆盖（INCREASE / DECREASE；ADJUST 属 T2 调整单路径）",
           kinds_map.get("INCREASE", 0) > 0 and kinds_map.get("DECREASE", 0) > 0,
           f"{kinds_map}")

    # 来源单据号必须落进去 —— 流水账的全部意义就在"这笔变动是哪张单做的"
    sourced = d.scalar("SELECT COUNT(*) FROM erp_stock_log WHERE tenant_id=%s AND source_no IS NOT NULL",
                       (TENANT,)) or 0
    d.step("流水带来源单据号（source_no 非空）", int(sourced) > 0, f"带单号的行数={sourced}")
    for label, doc_no in (("采购入库单", in_id), ("销售出库单", out_id)):
        hit = d.scalar("SELECT COUNT(*) FROM erp_stock_log WHERE tenant_id=%s AND source_id=%s",
                       (TENANT, doc_no)) or 0
        d.step(f"{label} #{doc_no} 在流水里可回溯", int(hit) > 0, f"命中行数={hit}")

    # 流水与汇总账必须对得上：该商品最后一条流水的 after 值 = erp_stock 当前值
    last = d.sql("SELECT after_quantity, after_available FROM erp_stock_log "
                 "WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s "
                 "ORDER BY create_time DESC, id DESC LIMIT 1", (TENANT, opid, wh_id))
    cur = stock_qty(d, opid, wh_id)
    if last:
        after_q, after_a = float(last[0][0] or 0), float(last[0][1] or 0)
        d.step("流水末条的 after 值 = erp_stock 当前值（账实一致）",
               abs(after_q - cur) < 0.001,
               f"product={opid} 流水 after_quantity={after_q} / after_available={after_a}，"
               f"erp_stock.quantity={cur}")
    else:
        d.step("取到该商品的流水末条", False, f"product={opid} wh={wh_id} 无流水")

    # 读接口（stock:log:list → 模块 warehouse）
    st_log, body = d.call("GET", "/erp/stock/log/page", params={"pageNum": 1, "pageSize": 5})
    recs = (body or {}).get("records") if isinstance(body, dict) else None
    d.step("GET /erp/stock/log/page 可达且返回记录", st_log == 200 and bool(recs),
           f"HTTP={st_log} records={len(recs) if recs is not None else None} {d.err_text()[:100]}")

    return write_evidence(d, "l0-erp-direct", {"jar_sha256": args.jar_sha})


if __name__ == "__main__":
    sys.exit(main())
