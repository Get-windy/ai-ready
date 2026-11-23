-- ── 多单位单据：把「单据选择单位」从 small_* 换回主字段 ──────────────────────
--
-- 背景（2026-11-22 采购入库单打印实踩）：
--   ql361 的商品行同时给两套数量：
--     qty  / nufullname / price   —— 基础单位（650 袋 @5.8）
--     mqty / mufullname / mprice  —— 录单时选择的单位（65 件 @58）
--   旧映射把 qty 落到主数量列、mufullname/mqty/mprice 落到 small_unit /
--   small_unit_quantity / small_unit_price，且 501 的 inbound_quantity 映射到了
--   源行里根本不存在的 inqty ⇒ 打印「入库数量 0、合计 105、金额 6510」。
--
-- 本迁移只处理**来源是外链同步**的单据（主表 source_id 非空），且只处理真正
-- 多单位（主单位 <> small_unit）的行；本系统自己录的单（单单位）不受影响。
-- 幂等口径：Flyway 只跑一次；WHERE 里再按「原主数量为空/0 或单位确实不同」限制，
-- 避免二次执行把数据换回去。
--
-- 目标结构：
--   主字段（数量/单位/单价）= 单据选择的单位
--   small_*（数量/单位/单价）= 基础单位，conversion_relation 保留换算关系
-- ────────────────────────────────────────────────────────────────────────────

-- 采购入库单：入库数量 = 选择单位数量
UPDATE erp_purchase_inbound_item i SET
    inbound_quantity   = i.small_unit_quantity,
    product_unit       = i.small_unit,
    unit_price         = i.small_unit_price,
    small_unit         = i.product_unit,
    small_unit_quantity = i.order_quantity,
    small_unit_price   = i.unit_price
FROM erp_purchase_inbound m
WHERE i.inbound_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND (i.inbound_quantity IS NULL OR i.inbound_quantity = 0);

-- 销售出库单：出库数量 = 选择单位数量
UPDATE erp_sale_outbound_item i SET
    outbound_quantity   = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.order_quantity,
    small_unit_price    = i.unit_price
FROM erp_sale_outbound m
WHERE i.outbound_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit
  AND (i.outbound_quantity IS NULL OR i.outbound_quantity = 0);

-- 采购订单
UPDATE erp_purchase_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_purchase_order m
WHERE i.order_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 销售订单
UPDATE erp_sale_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_sale_order m
WHERE i.order_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 采购退货单
UPDATE erp_purchase_return_item i SET
    return_quantity     = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
FROM erp_purchase_return m
WHERE i.return_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit;

-- 销售退货单（602）
UPDATE erp_sale_return_doc_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
FROM erp_sale_return_doc m
WHERE i.return_doc_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 销售退货申请单（605）
UPDATE erp_sale_return_item i SET
    return_quantity     = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.return_quantity,
    small_unit_price    = i.unit_price
FROM erp_sale_return m
WHERE i.return_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 零售单
UPDATE erp_retail_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_retail_order m
WHERE i.order_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 预订货单
UPDATE erp_sale_pre_order_item i SET
    quantity            = i.small_unit_quantity,
    unit                = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_sale_pre_order m
WHERE i.order_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.unit IS DISTINCT FROM i.small_unit;

-- 调拨单
UPDATE erp_stock_transfer_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_stock_transfer m
WHERE i.transfer_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit;

-- 其他出库单
UPDATE erp_stock_out_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_stock_out m
WHERE i.stock_out_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit;

-- 组装单
UPDATE erp_stock_assemble_item i SET
    quantity            = i.small_unit_quantity,
    product_unit        = i.small_unit,
    unit_price          = i.small_unit_price,
    small_unit          = i.product_unit,
    small_unit_quantity = i.quantity,
    small_unit_price    = i.unit_price
FROM erp_stock_assemble m
WHERE i.assemble_id = m.id
  AND m.source_id IS NOT NULL
  AND i.small_unit IS NOT NULL
  AND i.small_unit_quantity IS NOT NULL
  AND i.small_unit_price IS NOT NULL
  AND i.unit_price IS NOT NULL
  AND i.product_unit IS DISTINCT FROM i.small_unit;
