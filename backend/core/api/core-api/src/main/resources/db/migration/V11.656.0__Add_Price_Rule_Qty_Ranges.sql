-- 价格规则数量阶梯（2026-10-20）
--
-- 同一客户级别 / 客户，一次拿多拿少可以不同价。三张规则表各加数量区间：
--   min_qty 为空 = 不设下限；max_qty 为空 = 不设上限（即全量）。
-- 取价时按 (min_qty <= qty <= max_qty) 匹配，同商品多条规则时取 min_qty 最大的一档。
-- erp_customer_product_price 已有 min_order_qty（历史字段，沿用为下限）。

ALTER TABLE erp_customer_grade_discount
    ADD COLUMN IF NOT EXISTS min_qty NUMERIC(18, 4),
    ADD COLUMN IF NOT EXISTS max_qty NUMERIC(18, 4);

ALTER TABLE erp_customer_grade_price
    ADD COLUMN IF NOT EXISTS min_qty NUMERIC(18, 4),
    ADD COLUMN IF NOT EXISTS max_qty NUMERIC(18, 4);

ALTER TABLE erp_customer_product_price
    ADD COLUMN IF NOT EXISTS max_qty NUMERIC(18, 4);

COMMENT ON COLUMN erp_customer_grade_discount.min_qty IS '数量阶梯下限（含），NULL=不限';
COMMENT ON COLUMN erp_customer_grade_discount.max_qty IS '数量阶梯上限（含），NULL=不限';
COMMENT ON COLUMN erp_customer_grade_price.min_qty IS '数量阶梯下限（含），NULL=不限';
COMMENT ON COLUMN erp_customer_grade_price.max_qty IS '数量阶梯上限（含），NULL=不限';
COMMENT ON COLUMN erp_customer_product_price.min_order_qty IS '数量阶梯下限（含），NULL=不限';
COMMENT ON COLUMN erp_customer_product_price.max_qty IS '数量阶梯上限（含），NULL=不限';
