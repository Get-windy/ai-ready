#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""L0b 验收闸门：**开通了 WMS、但库位账一行都没有**的租户，ERP 库存全链路仍不断档。

## 为什么单独有这道闸门

2026-10-02 19:46 实测到一个真实状态：给老租户补开了 wms 模块，但它的
wms_inventory 从未建档（该租户有 1860 行 erp_stock、0 行 wms_inventory）。
改造前，这种状态下的**出库必失败** —— 监听器无条件走 InventoryService.decrease，
库位账无行就抛「库存记录不存在，无法扣减」，基础单据被可选模块挡住。

这正是用户口径要防的那件事：
「销售及采购发生的库存变化都应该归 ERP 系统的库存管理模块管……只要有基础模块就不会断档」。

## 断言什么

1. 前置：租户**开通了** wms，且 wms_inventory 仍是 0 行（库位账为空）；
2. **出库（decrease 路径）**：销售出库全生命周期跑通，全程无「库存记录不存在，无法扣减」，
   erp_stock 精确扣减；
3. **库位账由 ERP 派生**：出库后该「商品×仓库」出现仓库级 wms_inventory 行，且
   Σ(wms 可用量) == erp_stock 可用量（对账口径一致）—— 库位账是跟随者，不是拦路者；
4. **入库（increase 路径）**：销售退货单审核后 erp_stock 增加，且两轨仍然一致；
5. 收尾：把夹具改过的 erp_stock 与派生出的 wms_inventory 复原，不在共享库留残留。

## 用法

    python tools/verify-l0b-wms-open-empty-ledger.py --base http://localhost:5695/api --db devdb

证据落在 tools/logs/l0b-wms-open-empty-<时间戳>.json。
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
# erp_driver 已经把 stdout 包成 UTF-8（Windows 控制台默认 GBK 会炸中文），不要再包一次
from erp_driver import Driver, write_evidence  # noqa: E402

TENANT = 2104228493089542145          # 已开通 wms、且库位账为空的那个真实租户
LEGACY_BROKEN_MSG = "库存记录不存在，无法扣减"
OUTBOUND_STEPS = [("submit", 1), ("approve", 2), ("start-picking", 4), ("complete-picking", 5),
                  ("start-packing", 7), ("complete-packing", 8), ("ship", 10), ("complete", 11)]


def erp_stock(d, pid, wh):
    """返回 (quantity, available_quantity)，无行返回 (None, None)。"""
    r = d.sql("SELECT quantity, available_quantity FROM erp_stock WHERE tenant_id=%s AND product_id=%s "
              "AND warehouse_id=%s AND deleted=0 ORDER BY id LIMIT 1", (TENANT, pid, wh))
    return (float(r[0][0]), float(r[0][1])) if r else (None, None)


def wms_avail_sum(d, pid, wh):
    """该商品×仓库下**所有** wms 行的可用量合计（对账口径）。"""
    v = d.scalar("SELECT COALESCE(SUM(available_quantity),0) FROM wms_inventory "
                 "WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s", (TENANT, pid, wh))
    return float(v or 0)


def wms_wh_rows(d, pid, wh):
    """仓库级（无库位无批次）行数。"""
    v = d.scalar("SELECT COUNT(*) FROM wms_inventory WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s "
                 "AND location_id IS NULL AND batch_no IS NULL", (TENANT, pid, wh))
    return int(v or 0)


def wms_tenant_rows(d):
    a = d.scalar("SELECT COUNT(*) FROM wms_inventory WHERE tenant_id=%s", (TENANT,)) or 0
    b = d.scalar("SELECT COUNT(*) FROM wms_inventory_log WHERE tenant_id=%s", (TENANT,)) or 0
    return int(a), int(b)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5695/api")
    ap.add_argument("--db", default="devdb")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db, TENANT)
    print(f"== L0b 闸门（开通 WMS 但库位账为空）:: 库={args.db} 实例={args.base} "
          f"jar_sha256={args.jar_sha or '(未提供)'} tenant={TENANT} ==")
    d.login()

    # ── 0. 前置：开通了 wms + 库位账为空 ──
    print()
    print("【0】前置：租户已开通 wms 模块，且库位账为空")
    mods = sorted(r[0] for r in d.sql("SELECT module_code FROM sys_tenant_module WHERE tenant_id=%s "
                                      "AND deleted=0 AND status=0", (TENANT,)))
    d.step("租户模块清单包含 wms（本场景的前提）", "wms" in mods, f"modules={mods}")
    wi, wl = wms_tenant_rows(d)
    d.step("wms_inventory 为 0 行（库位账尚未建档）", wi == 0, f"wms_inventory={wi} wms_inventory_log={wl}")

    wh = d.sql("SELECT id, warehouse_name FROM erp_warehouse WHERE tenant_id=%s AND deleted=0 "
               "ORDER BY id LIMIT 1", (TENANT,))
    if not wh:
        raise SystemExit("该租户没有仓库，无法验证")
    wh_id, wh_name = wh[0]
    print(f"  试样仓库：{wh_name}({wh_id})")

    # ── 1. 销售出库（decrease 路径 —— 改造前必失败的那条）──
    print()
    print("【1】销售出库全生命周期（from-order → … → complete）")
    so = d.sql("SELECT o.id, o.order_no FROM erp_sale_order o WHERE o.tenant_id=%s AND o.deleted=0 "
               "AND EXISTS (SELECT 1 FROM erp_sale_order_item i WHERE i.order_id=o.id "
               "            AND COALESCE(i.quantity,0)>0) ORDER BY o.id DESC LIMIT 1", (TENANT,))
    if not so:
        d.step("取到一张有明细的销售订单", False, "无候选")
        return write_evidence(d, "l0b-wms-open-empty", {"jar_sha256": args.jar_sha})
    so_id, so_no = so[0]

    st, outbound = d.call("POST", f"/erp/sale/outbound/from-order/{so_id}")
    if not (st == 200 and isinstance(outbound, dict) and outbound.get("id")):
        d.step("销售出库单已生成", False, f"HTTP {st} {d.err_text()}")
        return write_evidence(d, "l0b-wms-open-empty", {"jar_sha256": args.jar_sha})
    out_id = outbound["id"]
    d.step("销售出库单已生成", True, f"order={so_no} outbound={out_id}")

    # 源订单仓库多为 0，补成真实仓库，否则定位不到库存行
    d.sql("UPDATE erp_sale_outbound SET warehouse_id=%s, warehouse_name=%s WHERE id=%s",
          (wh_id, wh_name, out_id))
    lines = d.sql("SELECT product_id, COALESCE(outbound_quantity,0) FROM erp_sale_outbound_item "
                  "WHERE outbound_id=%s ORDER BY id", (out_id,))
    if not lines:
        d.step("出库单有明细", False, "无明细")
        return write_evidence(d, "l0b-wms-open-empty", {"jar_sha256": args.jar_sha})
    opid, oqty = lines[0][0], float(lines[0][1] or 0)

    # 夹具：把 erp_stock 备足(出库量+1000)，并**清掉该键的库位账行** —— 这就是要验的现场
    restore = []
    for p, q in lines:
        need = float(q or 0) + 1000
        before = erp_stock(d, p, wh_id)
        restore.append((p, before[0], before[1]))
        d.sql("UPDATE erp_stock SET quantity=%s, available_quantity=%s WHERE tenant_id=%s "
              "AND product_id=%s AND warehouse_id=%s AND deleted=0", (need, need, TENANT, p, wh_id))
        d.sql("DELETE FROM wms_inventory WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s",
              (TENANT, p, wh_id))
    print(f"  夹具：{len(lines)} 行明细的 erp_stock 各置为 出库量+1000，并清空对应 wms 行")
    d.step("出库明细全部备货于 ERP 轨，且库位账无对应行", True,
           f"明细数={len(lines)}，首行 product={opid} 应扣 {oqty}")

    ob = erp_stock(d, opid, wh_id)[1]
    err_msgs = []
    lifecycle_ok = True
    for ep, expect in OUTBOUND_STEPS:
        st2, b2 = d.call("POST", f"/erp/sale/outbound/{out_id}/{ep}")
        if st2 != 200:
            err_msgs.append(d.err_text())
        cur = b2.get("status") if isinstance(b2, dict) else None
        if st2 != 200 or cur != expect:
            d.step(f"出库 {ep} → status={expect}", False, f"HTTP {st2} status={cur} {d.err_text()[:160]}")
            lifecycle_ok = False
            break
        d.step(f"出库 {ep} → status={expect}", True, f"HTTP {st2}")
    d.step("出库全生命周期无一次返回「库存记录不存在，无法扣减」",
           not any(LEGACY_BROKEN_MSG in m for m in err_msgs), f"{err_msgs[:2]}")

    oa = erp_stock(d, opid, wh_id)[1]
    d.step("发货后 erp_stock 精确扣减（ERP 账是裁决者）",
           lifecycle_ok and oa is not None and ob is not None and abs(oa - (ob - oqty)) < 0.001,
           f"product={opid} wh={wh_id} erp_stock {ob} → {oa}（应扣 {oqty}）")

    # ── 2. 本次改造的核心断言：库位账由 ERP 派生 ──
    print()
    print("【2】库位账已由 ERP 账派生（本次改造的核心）")
    rows = wms_wh_rows(d, opid, wh_id)
    d.step("出现了仓库级 wms_inventory 行（派生建档成功）", rows > 0,
           f"warehouse 级行数={rows}（product={opid} wh={wh_id}）")
    wsum = wms_avail_sum(d, opid, wh_id)
    eavail = erp_stock(d, opid, wh_id)[1]
    d.step("两轨对账口径一致（Σwms 可用量 == erp 可用量）",
           eavail is not None and abs(wsum - eavail) < 0.001,
           f"Σwms={wsum} erp={eavail}")
    wl_after = d.scalar("SELECT COUNT(*) FROM wms_inventory_log WHERE tenant_id=%s AND warehouse_id=%s",
                        (TENANT, wh_id)) or 0
    d.step("库位账有变动流水（wms_inventory_log）", int(wl_after) > 0, f"行数={wl_after}")

    # ── 3. 入库方向：销售退货单（increase 路径）──
    print()
    print("【3】销售退货单（increase 路径）：审核后 erp 增加且两轨仍一致")
    st3, doc = d.call("POST", "/erp/sale/return-doc", {
        "warehouseId": wh_id, "warehouseName": wh_name,
        "saleOrderId": so_id, "saleOrderNo": so_no, "status": 0,
        "items": [{"productId": opid, "returnQuantity": oqty, "warehouseId": wh_id}],
    })
    rid = doc.get("id") if isinstance(doc, dict) else None
    d.step("退货单已创建", st3 == 200 and rid is not None, f"HTTP {st3} id={rid} {d.err_text()[:120]}")
    if rid is not None:
        before_r = erp_stock(d, opid, wh_id)[1]
        for ep, expect in (("submit", 1), ("approve", 2)):
            st4, b4 = d.call("POST", f"/erp/sale/return-doc/{rid}/{ep}")
            cur = b4.get("status") if isinstance(b4, dict) else None
            d.step(f"退货单 {ep} → status={expect}", st4 == 200 and cur == expect,
                   f"HTTP {st4} status={cur} {d.err_text()[:120]}")
        after_r = erp_stock(d, opid, wh_id)[1]
        d.step("审核后 erp_stock 增加（ERP 账仍被写）",
               before_r is not None and after_r is not None and after_r > before_r,
               f"erp_stock {before_r} → {after_r}（退货量 {oqty}）")
        wsum2 = wms_avail_sum(d, opid, wh_id)
        eavail2 = erp_stock(d, opid, wh_id)[1]
        d.step("入库方向两轨仍一致（Σwms == erp）",
               eavail2 is not None and abs(wsum2 - eavail2) < 0.001, f"Σwms={wsum2} erp={eavail2}")

    # ── 4. 复原：不留残留 ──
    print()
    print("【4】复原夹具（共享库不留残留）")
    for p, q0, a0 in restore:
        if q0 is None:
            d.sql("DELETE FROM erp_stock WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s",
                  (TENANT, p, wh_id))
        else:
            d.sql("UPDATE erp_stock SET quantity=%s, available_quantity=%s WHERE tenant_id=%s "
                  "AND product_id=%s AND warehouse_id=%s AND deleted=0", (q0, a0, TENANT, p, wh_id))
        d.sql("DELETE FROM wms_inventory WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s",
              (TENANT, p, wh_id))
    wi2, _ = wms_tenant_rows(d)
    d.step("已复原：该租户 wms_inventory 回到 0 行（与验前一致）", wi2 == 0, f"wms_inventory={wi2}")

    return write_evidence(d, "l0b-wms-open-empty", {"jar_sha256": args.jar_sha})


if __name__ == "__main__":
    sys.exit(main())
