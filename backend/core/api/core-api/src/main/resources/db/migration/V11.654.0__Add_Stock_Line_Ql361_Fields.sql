-- ============================================================================
-- V11.654.0 仓储域单据明细补齐 ql361 列
-- 对标：tool-results/ql361/column-maps.json
--       其他出库单 711_OtherDocOut_gridElement
--       其他入库单 710_OtherDocIn_gridElement
--       调拨单     702_DiffMoveBill_gridElement
--       报损单     705_LossBills_gridElement
--       报溢单     706_GainBill_gridElement
--       盘点单     709_SingleStockCheck_gridElement
--       成本调价单 707_CostBill_gridElement
--
-- 只补 ql361 明确按明细行存储、且当前库确实缺失的列：
--   批号 / 批次条码 / 浮动单位 / 浮动数量 / 区域 / 成本调价自定义列
-- 口味（erp_product.taste）、可用库存/账面库存等实物库存口径不落明细快照，
-- 由 Product / Stock 联表展示；序列号沿用 serial_number 台账，不新增快照列。
--
-- 全部新列可空，仅新增列，不改动历史数据。
-- ============================================================================

-- ── 其他入库单明细：图片 / 区域 / 批号 / 浮动单位 / 浮动数量 ────────────────
ALTER TABLE erp_stock_in_item ADD COLUMN IF NOT EXISTS image VARCHAR(500);
ALTER TABLE erp_stock_in_item ADD COLUMN IF NOT EXISTS region VARCHAR(64);
ALTER TABLE erp_stock_in_item ADD COLUMN IF NOT EXISTS batch_no VARCHAR(64);
ALTER TABLE erp_stock_in_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_in_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_in_item.image IS '图片';
COMMENT ON COLUMN erp_stock_in_item.region IS '区域';
COMMENT ON COLUMN erp_stock_in_item.batch_no IS '批号';
COMMENT ON COLUMN erp_stock_in_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_in_item.float_quantity IS '浮动数量';

-- ── 其他出库单明细：图片 / 区域 / 批号 / 浮动单位 / 浮动数量 ────────────────
ALTER TABLE erp_stock_out_item ADD COLUMN IF NOT EXISTS image VARCHAR(500);
ALTER TABLE erp_stock_out_item ADD COLUMN IF NOT EXISTS region VARCHAR(64);
ALTER TABLE erp_stock_out_item ADD COLUMN IF NOT EXISTS batch_no VARCHAR(64);
ALTER TABLE erp_stock_out_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_out_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_out_item.image IS '图片';
COMMENT ON COLUMN erp_stock_out_item.region IS '区域';
COMMENT ON COLUMN erp_stock_out_item.batch_no IS '批号';
COMMENT ON COLUMN erp_stock_out_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_out_item.float_quantity IS '浮动数量';

-- ── 调拨单明细：浮动单位 / 浮动数量（区域、批次条码、批号已存在） ───────────
ALTER TABLE erp_stock_transfer_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_transfer_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_transfer_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_transfer_item.float_quantity IS '浮动数量';

-- ── 报损单明细：浮动单位 / 浮动数量（区域、批次条码、批号已存在） ───────────
ALTER TABLE erp_stock_damage_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_damage_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_damage_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_damage_item.float_quantity IS '浮动数量';

-- ── 报溢单明细：浮动单位 / 浮动数量（区域、批次条码、批号已存在） ───────────
ALTER TABLE erp_stock_overflow_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_overflow_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_overflow_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_overflow_item.float_quantity IS '浮动数量';

-- ── 盘点单明细：批号 / 浮动库存数量 / 浮动单位 / 浮动盘点 / 浮动盈亏 ────────
ALTER TABLE erp_stock_take_item ADD COLUMN IF NOT EXISTS batch_no VARCHAR(64);
ALTER TABLE erp_stock_take_item ADD COLUMN IF NOT EXISTS float_book_quantity NUMERIC(18, 4);
ALTER TABLE erp_stock_take_item ADD COLUMN IF NOT EXISTS float_unit VARCHAR(50);
ALTER TABLE erp_stock_take_item ADD COLUMN IF NOT EXISTS float_quantity NUMERIC(18, 4);
ALTER TABLE erp_stock_take_item ADD COLUMN IF NOT EXISTS float_diff_quantity NUMERIC(18, 4);

COMMENT ON COLUMN erp_stock_take_item.batch_no IS '批号';
COMMENT ON COLUMN erp_stock_take_item.float_book_quantity IS '浮动库存数量（账面）';
COMMENT ON COLUMN erp_stock_take_item.float_unit IS '浮动单位';
COMMENT ON COLUMN erp_stock_take_item.float_quantity IS '浮动盘点数量';
COMMENT ON COLUMN erp_stock_take_item.float_diff_quantity IS '浮动盈亏数量';

-- ── 成本调价单明细：区域 / 批次条码 / 生产日期 / 图片 / 单据自定义 ──────────
-- 注：实体 StockCostAdjustItem 已声明 itemExtNum1~3 / itemExtText1~2，
--     但历史迁移从未建列，记账时会因列不存在失败；此处一并补齐。
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS region VARCHAR(64);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS batch_code VARCHAR(100);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS production_date DATE;
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS image VARCHAR(500);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS item_ext_num1 NUMERIC(18, 4);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS item_ext_num2 NUMERIC(18, 4);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS item_ext_num3 NUMERIC(18, 4);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS item_ext_text1 VARCHAR(200);
ALTER TABLE erp_stock_cost_adjust_item ADD COLUMN IF NOT EXISTS item_ext_text2 VARCHAR(200);

COMMENT ON COLUMN erp_stock_cost_adjust_item.region IS '区域';
COMMENT ON COLUMN erp_stock_cost_adjust_item.batch_code IS '批次条码';
COMMENT ON COLUMN erp_stock_cost_adjust_item.production_date IS '生产日期';
COMMENT ON COLUMN erp_stock_cost_adjust_item.image IS '图片';
COMMENT ON COLUMN erp_stock_cost_adjust_item.item_ext_num1 IS '单据自定义1(数字字段)';
COMMENT ON COLUMN erp_stock_cost_adjust_item.item_ext_num2 IS '单据自定义2(数字字段)';
COMMENT ON COLUMN erp_stock_cost_adjust_item.item_ext_num3 IS '单据自定义3(数字字段)';
COMMENT ON COLUMN erp_stock_cost_adjust_item.item_ext_text1 IS '单据自定义4(文本字段)';
COMMENT ON COLUMN erp_stock_cost_adjust_item.item_ext_text2 IS '单据自定义5(文本字段)';
