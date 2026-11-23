-- ── 历史同步单据：把「单据选择单位」从 small_* 换回主字段（不限 source_id）────
--
-- V11.723.0 只修了 source_id 非空的同步行；实测大量历史单据 source_id 为空
-- （旧版同步未回写 source_id），但 small_unit / small_unit_quantity / small_unit_price
-- 已经正确保存了「选择单位」那套值。这里按同一口径补齐：
--   主字段 = 选择单位；small_* = 基础单位；conversion_relation 保留换算。
-- 只处理「主单位 ≠ small_unit」的真正多单位行；单单位行本来两套值就相同。
-- ────────────────────────────────────────────────────────────────────────────

-- 销售出库单：出库数量为空的 351,801 行（源明细没有 outqty，数量在 qty/mqty）
UPDATE erp_sale_outbound_item i SET
    outbound_quantity   = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.order_quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND (i.outbound_quantity IS NULL OR i.outbound_quantity = 0);

-- 销售出库单：单单位行直接把数量补上（等于 order_quantity）
UPDATE erp_sale_outbound_item i SET
    outbound_quantity = i.small_unit_quantity
WHERE i.small_unit_quantity IS NOT NULL
  AND (i.outbound_quantity IS NULL OR i.outbound_quantity = 0)
  AND i.product_unit IS NOT DISTINCT FROM i.small_unit;

-- 采购入库单：ext_info 缺失/无 mqty 的残余行，按订货数量兜底（基础单位自洽）
UPDATE erp_purchase_inbound_item i SET
    inbound_quantity = i.order_quantity
WHERE (i.inbound_quantity IS NULL OR i.inbound_quantity = 0)
  AND i.order_quantity IS NOT NULL
  AND i.order_quantity <> 0;

-- 销售订单
UPDATE erp_sale_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 销售订单（残余：旧映射把「选择单位」也写进了 unit，只有数量/单价还是基础口径）
UPDATE erp_sale_order_item i SET
    quantity            = i.small_unit_quantity,
    unit_price          = i.small_unit_price,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.conversion_relation::numeric > 1
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.quantity IS NOT NULL
  AND abs(i.quantity - i.small_unit_quantity * i.conversion_relation::numeric) < 0.01
  AND abs(i.quantity - i.small_unit_quantity) > 0.01
  AND i.unit IS NOT DISTINCT FROM i.small_unit;

-- 采购订单
UPDATE erp_purchase_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 采购退货单
UPDATE erp_purchase_return_item i SET
    return_quantity     = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 销售退货单（602）
UPDATE erp_sale_return_doc_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 销售退货申请单（605）
UPDATE erp_sale_return_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 零售单
UPDATE erp_retail_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 预订货单
UPDATE erp_sale_pre_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 调拨单
UPDATE erp_stock_transfer_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 其他出库单
UPDATE erp_stock_out_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;

-- 组装单
UPDATE erp_stock_assemble_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
WHERE i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND i.small_unit_quantity <> 0;
