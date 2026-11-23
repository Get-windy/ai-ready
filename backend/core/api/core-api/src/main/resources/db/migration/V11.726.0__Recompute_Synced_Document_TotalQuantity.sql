-- ── 同步单据：表头数量合计 = 明细数量合计 ──────────────────────────────────
--
-- 采购入库/销售订单历史数据里，表头 total_quantity 仍停留在旧口径（基础单位或
-- 采集时的另一套值），与明细（已是选择单位）对不上：列表「数量」列和打印合计
-- 会出现两种数字。数量合计没有折扣/费用那种「头级独立值」的语义，直接按明细重算。
--
-- 只处理带同步来源标记（ext_info._source）的单据；本系统自录单据不动。
-- ────────────────────────────────────────────────────────────────────────────

UPDATE erp_purchase_inbound h SET total_quantity = d.q
FROM (
    SELECT inbound_id, SUM(inbound_quantity) q
    FROM erp_purchase_inbound_item
    GROUP BY inbound_id
) d
WHERE h.id = d.inbound_id
  AND h.deleted = 0
  AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;

UPDATE erp_sale_order h SET total_quantity = d.q
FROM (
    SELECT order_id, SUM(quantity) q
    FROM erp_sale_order_item
    GROUP BY order_id
) d
WHERE h.id = d.order_id
  AND h.deleted = 0
  AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;
