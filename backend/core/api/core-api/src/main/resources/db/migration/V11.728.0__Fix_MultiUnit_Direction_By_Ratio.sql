-- ── 多单位方向校正（补充）：单价为 0 时按数量比例判定 ──────────────────────
--
-- V11.727.0 按「small 单价 > 主单价」判定方向；但赠品/0 价单据两边单价都是 0，
-- 会漏掉（实测 XSTHD-20260429-002：主数量 10 袋、表头却是 1 箱）。
-- 数量关系同样能判定：主数量 ≈ small数量 × 换算率 ⇒ 主字段还是基础数量。
-- 只处理多单位行，再执行条件不成立，幂等。
-- ────────────────────────────────────────────────────────────────────────────

UPDATE erp_sale_return_doc_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.return_quantity IS NOT NULL
  AND i.small_unit_quantity <> i.return_quantity
  AND abs(i.return_quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_sale_outbound_item i SET
    outbound_quantity   = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.outbound_quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.outbound_quantity IS NOT NULL
  AND i.small_unit_quantity <> i.outbound_quantity
  AND abs(i.outbound_quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_purchase_inbound_item i SET
    inbound_quantity    = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.inbound_quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.inbound_quantity IS NOT NULL
  AND i.small_unit_quantity <> i.inbound_quantity
  AND abs(i.inbound_quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_sale_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_purchase_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_purchase_return_item i SET
    return_quantity     = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.return_quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.return_quantity IS NOT NULL
  AND i.small_unit_quantity <> i.return_quantity
  AND abs(i.return_quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_sale_return_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.return_quantity IS NOT NULL
  AND i.small_unit_quantity <> i.return_quantity
  AND abs(i.return_quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_retail_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_sale_pre_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_stock_transfer_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_stock_out_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

UPDATE erp_stock_assemble_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL AND i.quantity IS NOT NULL
  AND i.small_unit_quantity <> i.quantity
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01;

-- 方向校正后按明细重算同步单据的表头数量合计
UPDATE erp_purchase_inbound h SET total_quantity = d.q
FROM (SELECT inbound_id, SUM(inbound_quantity) q FROM erp_purchase_inbound_item GROUP BY inbound_id) d
WHERE h.id = d.inbound_id AND h.deleted = 0 AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;

UPDATE erp_sale_order h SET total_quantity = d.q
FROM (SELECT order_id, SUM(quantity) q FROM erp_sale_order_item GROUP BY order_id) d
WHERE h.id = d.order_id AND h.deleted = 0 AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;
