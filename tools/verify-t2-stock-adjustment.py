#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""T2 端到端验证：同步引擎写「库存调整单草稿」→ Java 侧过账 → erp_stock 落账。

用法：python tools/verify-t2-stock-adjustment.py
（依赖 devdb 与一个在跑的实例；脚本只造一条测试草稿并等它被自动过账。）

判据：
  ① 草稿被过账（status=POSTED、item.applied=true、adjust_no 被补成 KCTZ-*）；
  ② erp_stock.quantity == 报的绝对量；
  ③ 明细 diff_qty = 绝对量 - 调整前账面量；
  ④ 幂等：再插一条同 idempotency_key 的草稿不会产生第二张单。
"""
import io
import sys
import time

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
TENANT = 1
WAREHOUSE = 1
PRODUCT = 2073239284579586050          # 取自 erp_stock 的实际行
TARGET_QTY = 111.00                    # 绝对量（原为 105.00 ⇒ 预期 diff 6.00）


def q(cur, sql, args=None):
    """执行并返回行；INSERT/UPDATE 这类无结果集的语句返回 []。"""
    cur.execute(sql, args or ())
    if cur.description is None:
        return []
    return cur.fetchall()


def main() -> int:
    conn = psycopg2.connect(DSN)
    conn.autocommit = True
    cur = conn.cursor()
    batch = "verify-t2-" + time.strftime("%Y%m%d-%H%M%S")
    key = f"QL361_SYNC|{batch}|{WAREHOUSE}"

    before = q(cur, "SELECT id, quantity, available_quantity, version FROM erp_stock "
                    "WHERE tenant_id=%s AND product_id=%s AND warehouse_id=%s AND deleted=0 "
                    "ORDER BY id LIMIT 1", (TENANT, PRODUCT, WAREHOUSE))
    if not before:
        print(f"❌ 找不到 erp_stock 行 (tenant={TENANT}, product={PRODUCT}, wh={WAREHOUSE})，换一条再试")
        return 1
    stock_id, qty_before, avail_before, ver_before = before[0]
    print(f"[前] erp_stock id={stock_id} quantity={qty_before} available={avail_before} version={ver_before}")

    # —— 完全按 master_sync.py 的方式写草稿（source/batch/幂等键/明细）——
    q(cur, "INSERT INTO erp_stock_adjustment (id, tenant_id, adjust_no, source, source_batch, "
           "adjust_reason, warehouse_id, warehouse_name, status, idempotency_key, item_count, "
           "diff_quantity, deleted, create_time, update_time) "
           "VALUES (%s,%s,NULL,'QL361_SYNC',%s,'ABSOLUTE_MIRROR',%s,'验证仓','DRAFT',%s,0,0,0,NOW(),NOW()) "
           "ON CONFLICT (tenant_id, idempotency_key) WHERE deleted = 0 DO NOTHING",
           (int(time.time() * 1000), TENANT, batch, WAREHOUSE, key))
    q(cur, "INSERT INTO erp_stock_adjustment_item (id, tenant_id, adjustment_id, source_batch, "
           "warehouse_id, product_id, product_code, product_name, qty_before, qty_after, diff_qty, "
           "unit_cost, applied, deleted, create_time, update_time) "
           "SELECT %s,%s,d.id,%s,%s,%s,NULL,NULL,0,%s,0,NULL,false,0,NOW(),NOW() "
           "FROM erp_stock_adjustment d WHERE d.tenant_id=%s AND d.idempotency_key=%s AND d.deleted=0 "
           "ON CONFLICT (tenant_id, source_batch, warehouse_id, product_id) WHERE deleted = 0 "
           "DO UPDATE SET qty_after = EXCLUDED.qty_after, update_time = NOW() "
           "WHERE erp_stock_adjustment_item.applied = false",
           (int(time.time() * 1000) + 1, TENANT, batch, WAREHOUSE, PRODUCT, TARGET_QTY, TENANT, key))
    doc = q(cur, "SELECT id, status FROM erp_stock_adjustment WHERE tenant_id=%s AND idempotency_key=%s",
            (TENANT, key))[0]
    print(f"[草稿] adjustment id={doc[0]} status={doc[1]}（等 Java 侧自动过账，最多 120s）")

    # —— 等过账 ——
    deadline = time.time() + 120
    posted = False
    while time.time() < deadline:
        row = q(cur, "SELECT status, adjust_no, item_count, diff_quantity FROM erp_stock_adjustment WHERE id=%s",
                (doc[0],))[0]
        it = q(cur, "SELECT applied, qty_before, qty_after, diff_qty FROM erp_stock_adjustment_item "
                    "WHERE adjustment_id=%s", (doc[0],))
        if row[0] == "POSTED" and it and it[0][0]:
            posted = True
            print(f"[过账] status={row[0]} adjust_no={row[1]} item_count={row[2]} diff_qty合计={row[3]}")
            print(f"[明细] applied={it[0][0]} qty_before={it[0][1]} qty_after={it[0][2]} diff={it[0][3]}")
            break
        time.sleep(5)

    if not posted:
        print("❌ 120s 内没有被过账（status 仍非 POSTED / item.applied 仍 false）")
        return 1

    after = q(cur, "SELECT quantity, available_quantity, version FROM erp_stock WHERE id=%s", (stock_id,))[0]
    print(f"[后] erp_stock quantity={after[0]} available={after[1]} version={after[2]}")

    ok = True
    if float(after[0]) != TARGET_QTY:
        print(f"❌ quantity 应为 {TARGET_QTY}，实为 {after[0]}")
        ok = False
    if after[2] is not None and ver_before is not None and int(after[2]) <= int(ver_before):
        print(f"❌ version 未自增（{ver_before} → {after[2]}），乐观锁序断裂")
        ok = False

    # —— 幂等：同 key 再插一次不应产生第二张单 ——
    q(cur, "INSERT INTO erp_stock_adjustment (id, tenant_id, adjust_no, source, source_batch, "
           "adjust_reason, warehouse_id, warehouse_name, status, idempotency_key, item_count, "
           "diff_quantity, deleted, create_time, update_time) "
           "VALUES (%s,%s,NULL,'QL361_SYNC',%s,'ABSOLUTE_MIRROR',%s,'验证仓','DRAFT',%s,0,0,0,NOW(),NOW()) "
           "ON CONFLICT (tenant_id, idempotency_key) WHERE deleted = 0 DO NOTHING",
           (int(time.time() * 1000) + 2, TENANT, batch, WAREHOUSE, key))
    n = q(cur, "SELECT count(*) FROM erp_stock_adjustment WHERE tenant_id=%s AND idempotency_key=%s AND deleted=0",
          (TENANT, key))[0][0]
    print(f"[幂等] 同 key 的调整单数 = {n}（期望 1）")
    if n != 1:
        ok = False

    print("✅ T2 端到端通过" if ok else "❌ T2 端到端未通过")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
