-- 上线前/迁移失败后的重复单号排查脚本（只读，不修改数据）。
-- 用法：
--   psql -h <host> -U <user> -d <db> -f scripts/db/check-duplicate-order-nos.sql
--
-- 口径与 V11.769.0 一致：
--   销售订单：(tenant_id, order_no, source_id) —— 仅同步单（source_id 非空）
--   零售单  ：(tenant_id, retail_no)
--   库存流水：(tenant_id, source_type, source_id, source_item_id, change_type) —— 仅 source_item_id 非空

\echo '== erp_sale_order 重复（同步单） =='
SELECT tenant_id, order_no, source_id, COUNT(*) AS cnt
FROM erp_sale_order
WHERE deleted = 0 AND source_id IS NOT NULL
GROUP BY tenant_id, order_no, source_id
HAVING COUNT(*) > 1
ORDER BY cnt DESC, tenant_id, order_no
LIMIT 200;

\echo '== erp_retail_order 重复 =='
SELECT tenant_id, retail_no, COUNT(*) AS cnt
FROM erp_retail_order
WHERE deleted = 0
GROUP BY tenant_id, retail_no
HAVING COUNT(*) > 1
ORDER BY cnt DESC, tenant_id, retail_no
LIMIT 200;

\echo '== erp_stock_log 重复来源明细 =='
SELECT tenant_id, source_type, source_id, source_item_id, change_type, COUNT(*) AS cnt
FROM erp_stock_log
WHERE source_item_id IS NOT NULL
GROUP BY tenant_id, source_type, source_id, source_item_id, change_type
HAVING COUNT(*) > 1
ORDER BY cnt DESC, tenant_id, source_type, source_id
LIMIT 200;
