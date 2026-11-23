-- ── 多单位方向校正：主单价 < small 单价 ⇒ 主字段还是基础单位，small 才是选择单位 ──
--
-- V11.725.0 在「手工执行过一遍 + Flyway 再执行一遍」的库上会被执行两次，
-- 多单位行被换回基础单位。本迁移按**价格方向**判定并纠正（选择单位单价 = 基础单价 × 换算率，
-- 因此选择单位单价必然更大）：只处理 conversion_relation>1 且 small_unit_price > unit_price 的行。
-- 再执行时条件不再成立（主单价已大于 small 单价），幂等。
-- ────────────────────────────────────────────────────────────────────────────

-- 销售出库单
UPDATE erp_sale_outbound_item i SET
    outbound_quantity   = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.order_quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 采购入库单
UPDATE erp_purchase_inbound_item i SET
    inbound_quantity    = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.order_quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 销售订单 / 采购订单
UPDATE erp_sale_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

UPDATE erp_purchase_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 采购退货单
UPDATE erp_purchase_return_item i SET
    return_quantity     = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 销售退货单（602）
UPDATE erp_sale_return_doc_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 销售退货申请单（605）
UPDATE erp_sale_return_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 零售单
UPDATE erp_retail_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 预订货单
UPDATE erp_sale_pre_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 调拨单 / 其他出库单 / 组装单
UPDATE erp_stock_transfer_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

UPDATE erp_stock_out_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

UPDATE erp_stock_assemble_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit IS NOT NULL AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL AND i.unit_price IS NOT NULL
  AND i.small_unit_price > i.unit_price;

-- 主表数量合计按明细重算（方向校正后）
UPDATE erp_purchase_inbound h SET total_quantity = d.q
FROM (SELECT inbound_id, SUM(inbound_quantity) q FROM erp_purchase_inbound_item GROUP BY inbound_id) d
WHERE h.id = d.inbound_id AND h.deleted = 0 AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;

UPDATE erp_sale_order h SET total_quantity = d.q
FROM (SELECT order_id, SUM(quantity) q FROM erp_sale_order_item GROUP BY order_id) d
WHERE h.id = d.order_id AND h.deleted = 0 AND h.ext_info LIKE '%"_source"%'
  AND h.total_quantity IS DISTINCT FROM d.q;
