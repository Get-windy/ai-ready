# -*- coding: utf-8 -*-
"""指标可复现性独立复算（第二批整改指令 T1.2-3 / T1.3）。

**不经过被改代码**：本脚本直接用 psycopg2 跑业务表 SQL，与 `erp_business_metric`
里该 metric_code 的最新一行比对，差异必须为 0。

口径来源：`MetricCollectorServiceImpl`（order/inventory 两段，2026-10-02 实测抄录）。
若采集器改了口径，本脚本会报差异 —— 这正是它存在的意义（口径漂移会被当场发现）。

用法：
  python tools/verify-metrics-reproducible.py [tenant_id]      # 默认 1
退出码：0 = 全部差异为 0；1 = 有差异或缺少行。
"""
import sys
import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

# metric_code -> (口径说明, 复算 SQL 模板，参数用 %s 占位)
# 模板里的 {t} 会替换成 tenant_id（只用于拼接整数，不涉及注入面）
CHECKS = {
    "order_today_count": (
        "erp_sale_order.order_date=当日 COUNT(*)",
        "SELECT COUNT(*) FROM erp_sale_order WHERE deleted=0 AND tenant_id=%s AND order_date::date = CURRENT_DATE",
    ),
    "order_today_amount": (
        "erp_sale_order.total_amount 当日 SUM",
        "SELECT COALESCE(SUM(total_amount),0) FROM erp_sale_order "
        "WHERE deleted=0 AND tenant_id=%s AND order_date::date = CURRENT_DATE",
    ),
    "order_pending_count": (
        "erp_sale_order.status IN(1,2,3) COUNT(*)",
        "SELECT COUNT(*) FROM erp_sale_order WHERE deleted=0 AND tenant_id=%s AND status IN (1,2,3)",
    ),
    "order_completed_count": (
        "erp_sale_order.status=5 COUNT(*)",
        "SELECT COUNT(*) FROM erp_sale_order WHERE deleted=0 AND tenant_id=%s AND status=5",
    ),
    "inventory_total_quantity": (
        "erp_stock SUM(quantity)",
        "SELECT COALESCE(SUM(quantity),0) FROM erp_stock WHERE deleted=0 AND tenant_id=%s",
    ),
    "inventory_total_value": (
        "erp_stock SUM(quantity*COALESCE(unit_price,0)) —— 唯一事实源 unit_price",
        "SELECT COALESCE(SUM(quantity*COALESCE(unit_price,0)),0) FROM erp_stock WHERE deleted=0 AND tenant_id=%s",
    ),
    "inventory_sku_count": (
        "erp_stock COUNT(DISTINCT product_id)",
        "SELECT COUNT(DISTINCT product_id) FROM erp_stock WHERE deleted=0 AND tenant_id=%s",
    ),
    "inventory_low_stock_count": (
        "erp_stock 可用量<=安全库存(且安全库存>0)",
        "SELECT COUNT(*) FROM erp_stock WHERE deleted=0 AND tenant_id=%s "
        "AND COALESCE(available_quantity,0) <= COALESCE(safety_stock, min_stock, 0) "
        "AND COALESCE(safety_stock, min_stock, 0) > 0",
    ),
    "inventory_out_of_stock_count": (
        "erp_stock 可用量<=0",
        "SELECT COUNT(*) FROM erp_stock WHERE deleted=0 AND tenant_id=%s "
        "AND COALESCE(available_quantity,0) <= 0",
    ),
}


def main():
    tenant = int(sys.argv[1]) if len(sys.argv) > 1 else 1
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    print("=" * 78)
    print("指标独立复算（tenant=%d）—— 表内最新行 vs 业务表现算" % tenant)
    print("=" * 78)

    diffs, missing, ok = [], [], 0
    for code, (desc, sql) in CHECKS.items():
        cur.execute(
            "SELECT metric_value, stat_time, COALESCE(source,'') FROM erp_business_metric "
            "WHERE tenant_id=%s AND metric_code=%s AND deleted=0 "
            "ORDER BY stat_time DESC LIMIT 1", (tenant, code))
        row = cur.fetchone()
        if row is None:
            missing.append(code)
            print("  [缺失] %-32s 表内无该指标的行" % code)
            continue
        stored, stat_time, source = row
        cur.execute(sql, (tenant,))
        recomputed = cur.fetchone()[0]
        a, b = float(stored), float(recomputed)
        if abs(a - b) < 1e-6:
            ok += 1
            print("  [一致] %-32s 表内=%.4f 复算=%.4f  (%s)" % (code, a, b, desc))
        else:
            diffs.append((code, a, b))
            print("  [差异] %-32s 表内=%.4f 复算=%.4f  <== %s" % (code, a, b, desc))

    print("-" * 78)
    print("一致 %d / 差异 %d / 缺失 %d" % (ok, len(diffs), len(missing)))
    cur.close()
    conn.close()
    if diffs or missing:
        print("结论：未通过（存在差异或缺失）")
        return 1
    print("结论：通过（所有抽样指标差异为 0）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
