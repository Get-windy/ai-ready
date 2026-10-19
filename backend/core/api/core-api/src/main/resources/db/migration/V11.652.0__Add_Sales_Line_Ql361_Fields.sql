-- ============================================================
-- V11.652.0: 销售域单据明细补齐 ql361 有、本系统缺的字段
--
-- 口径：
--   1. 只补「明细行快照」字段；商品自定义字段 1-5、口味、实物库存等
--      属于 Product / Stock 主数据属性，不在此重复落列，由 DTO/VO 透出。
--   2. 全部列可空、带 COMMENT，PostgreSQL 方言，可重复执行。
--   3. 已存在的列（税率/批次条码/价格等级/自定义字段等）不重复新增。
-- ============================================================

-- ────────────────────────────────────────────────────────────
-- 1. 销售订单明细 erp_sale_order_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS batch_number VARCHAR(100);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS received_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS rejected_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS box_no VARCHAR(100);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS is_contract_goods BOOLEAN;
ALTER TABLE erp_sale_order_item ADD COLUMN IF NOT EXISTS contract_goods_amount DECIMAL(18, 2);

COMMENT ON COLUMN erp_sale_order_item.batch_number IS '批号（ql361 batchno，区别于批次条码 batch_code）';
COMMENT ON COLUMN erp_sale_order_item.received_quantity IS '已签收数量（ql361 finishedreceiveqty）';
COMMENT ON COLUMN erp_sale_order_item.rejected_quantity IS '拒收数量（ql361 bizrejectmqty）';
COMMENT ON COLUMN erp_sale_order_item.box_no IS '箱号（ql361 boxno）';
COMMENT ON COLUMN erp_sale_order_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_sale_order_item.float_quantity IS '浮动数量（ql361 floatqty）';
COMMENT ON COLUMN erp_sale_order_item.is_contract_goods IS '费用商品（ql361 iscontractgoods）';
COMMENT ON COLUMN erp_sale_order_item.contract_goods_amount IS '兑付金额（ql361 contractgoodsmoney）';

-- ────────────────────────────────────────────────────────────
-- 2. 销售退货申请明细 erp_sale_return_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS return_stock_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18, 2);
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS unit_price_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS amount_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);

COMMENT ON COLUMN erp_sale_return_item.return_stock_quantity IS '退货货位库存（ql361 returnstockqty）';
COMMENT ON COLUMN erp_sale_return_item.tax_amount IS '税额（ql361 taxmoney）';
COMMENT ON COLUMN erp_sale_return_item.unit_price_with_tax IS '税后单价（ql361 mtaxedprice）';
COMMENT ON COLUMN erp_sale_return_item.amount_with_tax IS '价税合计（ql361 taxedmoney）';
COMMENT ON COLUMN erp_sale_return_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_sale_return_item.float_quantity IS '浮动数量（ql361 floatqty）';

-- ────────────────────────────────────────────────────────────
-- 3. 销售出库单明细 erp_sale_outbound_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS batch_number VARCHAR(100);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS pending_receive_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS received_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS rejected_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS wms_in_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS unit_price_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS amount_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS is_contract_goods BOOLEAN;
ALTER TABLE erp_sale_outbound_item ADD COLUMN IF NOT EXISTS contract_goods_amount DECIMAL(18, 2);

COMMENT ON COLUMN erp_sale_outbound_item.batch_number IS '批号（ql361 batchno，区别于批次条码 batch_no）';
COMMENT ON COLUMN erp_sale_outbound_item.pending_receive_quantity IS '待签数量（ql361 canreceivemqty）';
COMMENT ON COLUMN erp_sale_outbound_item.received_quantity IS '签收数量（ql361 receivemqty）';
COMMENT ON COLUMN erp_sale_outbound_item.rejected_quantity IS '拒收数量（ql361 rejectmqty）';
COMMENT ON COLUMN erp_sale_outbound_item.wms_in_quantity IS '收货小单位数量（ql361 wmsinqty）';
COMMENT ON COLUMN erp_sale_outbound_item.tax_amount IS '税额（ql361 taxmoney）';
COMMENT ON COLUMN erp_sale_outbound_item.unit_price_with_tax IS '税后单价（ql361 mtaxedprice）';
COMMENT ON COLUMN erp_sale_outbound_item.amount_with_tax IS '价税合计（ql361 taxedmoney）';
COMMENT ON COLUMN erp_sale_outbound_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_sale_outbound_item.float_quantity IS '浮动数量（ql361 floatqty）';
COMMENT ON COLUMN erp_sale_outbound_item.is_contract_goods IS '费用商品（ql361 iscontractgoods）';
COMMENT ON COLUMN erp_sale_outbound_item.contract_goods_amount IS '兑付金额（ql361 contractgoodsmoney）';

-- ────────────────────────────────────────────────────────────
-- 4. 零售单明细 erp_retail_order_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS batch_number VARCHAR(100);
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18, 2);
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS unit_price_with_tax DECIMAL(18, 2);
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS amount_with_tax DECIMAL(18, 2);
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_retail_order_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);

COMMENT ON COLUMN erp_retail_order_item.batch_number IS '批号（ql361 batchno）';
COMMENT ON COLUMN erp_retail_order_item.tax_amount IS '税额（ql361 taxmoney）';
COMMENT ON COLUMN erp_retail_order_item.unit_price_with_tax IS '税后单价（ql361 mtaxedprice）';
COMMENT ON COLUMN erp_retail_order_item.amount_with_tax IS '价税合计（ql361 taxedmoney）';
COMMENT ON COLUMN erp_retail_order_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_retail_order_item.float_quantity IS '浮动数量（ql361 floatqty）';

-- ────────────────────────────────────────────────────────────
-- 5. 预订货单明细 erp_sale_pre_order_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS tax_rate DECIMAL(8, 2);
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18, 2);
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS unit_price_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS amount_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_sale_pre_order_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);

COMMENT ON COLUMN erp_sale_pre_order_item.tax_rate IS '税率(%)（ql361 tax）';
COMMENT ON COLUMN erp_sale_pre_order_item.tax_amount IS '税额（ql361 taxmoney）';
COMMENT ON COLUMN erp_sale_pre_order_item.unit_price_with_tax IS '税后单价（ql361 mtaxedprice）';
COMMENT ON COLUMN erp_sale_pre_order_item.amount_with_tax IS '价税合计（ql361 taxedmoney）';
COMMENT ON COLUMN erp_sale_pre_order_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_sale_pre_order_item.float_quantity IS '浮动数量（ql361 floatqty）';

-- ────────────────────────────────────────────────────────────
-- 6. 销售退货单明细 erp_sale_return_doc_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS return_plan_name VARCHAR(200);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS final_warehouse_name VARCHAR(200);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS final_location VARCHAR(200);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS delivery_quantity DECIMAL(18, 2);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS batch_number VARCHAR(100);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS tax_rate DECIMAL(8, 2);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18, 2);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS unit_price_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS amount_with_tax DECIMAL(18, 2);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_sale_return_doc_item ADD COLUMN IF NOT EXISTS float_quantity DECIMAL(18, 2);

COMMENT ON COLUMN erp_sale_return_doc_item.return_plan_name IS '退货处理方案（ql361 returnplanname）';
COMMENT ON COLUMN erp_sale_return_doc_item.final_warehouse_name IS '最终仓库（ql361 finalsfullname）';
COMMENT ON COLUMN erp_sale_return_doc_item.final_location IS '最终货位（ql361 finalgpcode）';
COMMENT ON COLUMN erp_sale_return_doc_item.delivery_quantity IS '交货数量（ql361 deliverymqty）';
COMMENT ON COLUMN erp_sale_return_doc_item.batch_number IS '批号（ql361 batchno）';
COMMENT ON COLUMN erp_sale_return_doc_item.tax_rate IS '税率(%)（ql361 tax）';
COMMENT ON COLUMN erp_sale_return_doc_item.tax_amount IS '税额（ql361 taxmoney）';
COMMENT ON COLUMN erp_sale_return_doc_item.unit_price_with_tax IS '税后单价（ql361 mtaxedprice）';
COMMENT ON COLUMN erp_sale_return_doc_item.amount_with_tax IS '价税合计（ql361 taxedmoney）';
COMMENT ON COLUMN erp_sale_return_doc_item.float_unit IS '浮动单位（ql361 floatufullname）';
COMMENT ON COLUMN erp_sale_return_doc_item.float_quantity IS '浮动数量（ql361 floatqty）';
