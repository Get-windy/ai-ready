-- 订单 ↔ 出入库关联回填（2026-10-19）
--
-- 背景：源端 601/501 同步只落 order_no，不落本地 order_id/order_item_id；
-- 实测 erp_sale_outbound.order_id、erp_purchase_inbound.order_id 及两张明细表的
-- order_item_id 全为 NULL。没有关联，履约回写、部分发货、取消回退、超量校验全部失效。
--
-- 口径：先按单号补表头；再按「订单 + 商品 + 行号」补明细（行号一致才补，避免错配）。
-- 本脚本只补 NULL，不覆盖已有值，可重复执行。
--
-- 注意：明细使用子查询而不是 UPDATE ... FROM 里的 JOIN —— PostgreSQL 不允许在
-- FROM 的 JOIN ON 里引用 UPDATE 目标表别名。

UPDATE erp_sale_outbound o
SET order_id = so.id
FROM erp_sale_order so
WHERE o.tenant_id = so.tenant_id
  AND o.deleted = 0 AND so.deleted = 0
  AND o.order_id IS NULL
  AND o.order_no IS NOT NULL
  AND o.order_no = so.order_no;

UPDATE erp_sale_outbound_item oi
SET order_item_id = m.order_item_id
FROM (
    SELECT oi2.id AS item_id, soi.id AS order_item_id
    FROM erp_sale_outbound_item oi2
    JOIN erp_sale_outbound o
      ON o.id = oi2.outbound_id
     AND o.tenant_id = oi2.tenant_id
     AND o.deleted = 0
    JOIN erp_sale_order so
      ON so.tenant_id = o.tenant_id
     AND so.order_no = o.order_no
     AND so.deleted = 0
    JOIN erp_sale_order_item soi
      ON soi.order_id = so.id
     AND soi.product_id = oi2.product_id
     AND soi.line_no = oi2.line_no
    WHERE oi2.deleted = 0
      AND oi2.order_item_id IS NULL
) m
WHERE oi.id = m.item_id;

UPDATE erp_purchase_inbound p
SET order_id = po.id
FROM erp_purchase_order po
WHERE p.tenant_id = po.tenant_id
  AND p.deleted = 0 AND po.deleted = 0
  AND p.order_id IS NULL
  AND p.order_no IS NOT NULL
  AND p.order_no = po.order_no;

UPDATE erp_purchase_inbound_item pi
SET order_item_id = m.order_item_id
FROM (
    SELECT pi2.id AS item_id, poi.id AS order_item_id
    FROM erp_purchase_inbound_item pi2
    JOIN erp_purchase_inbound p
      ON p.id = pi2.inbound_id
     AND p.tenant_id = pi2.tenant_id
     AND p.deleted = 0
    JOIN erp_purchase_order po
      ON po.tenant_id = p.tenant_id
     AND po.order_no = p.order_no
     AND po.deleted = 0
    JOIN erp_purchase_order_item poi
      ON poi.order_id = po.id
     AND poi.product_id = pi2.product_id
     AND poi.line_no = pi2.line_no
    WHERE pi2.deleted = 0
      AND pi2.order_item_id IS NULL
) m
WHERE pi.id = m.item_id;
