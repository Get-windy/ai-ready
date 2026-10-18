-- 销售订单库存预占标记（2026-10-19）
--
-- 用途：配合配置项 stock.reserve.sale-order（NONE / DRAFT / SUBMITTED / APPROVED），
-- 记录该订单当前是否已经冻结（占用）可用库存，保证 create/submit/approve/cancel 多次流转
-- 不会重复冻结或漏解冻。
ALTER TABLE erp_sale_order
    ADD COLUMN IF NOT EXISTS stock_reserved SMALLINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN erp_sale_order.stock_reserved IS
    '是否已预占可用库存：0-否 1-是；由 stock.reserve.sale-order 与状态流转维护';
