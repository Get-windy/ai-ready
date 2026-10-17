-- =============================================================================
-- V11.648.0 序列号来源明细行关联
--
-- 背景（2026-10-16）：
--   serial_number 原先只能通过 purchase_order_no / sale_order_no 追溯到单据头，
--   无法定位到**具体明细行**。入库登记与出库核销需要按「来源单据 + 明细行」
--   做幂等判定（同一明细行重复过账不能重复建号/重复写流水），因此补三列：
--
--     source_type     来源类型，如 PURCHASE_INBOUND / SALE_OUTBOUND
--     source_id       来源单据 ID（入库单/出库单的主键）
--     source_item_id  来源明细行 ID（erp_*_item 的主键）
--
--   明细表本身**不加列**：序列号列表通过实体的 @TableField(exist = false)
--   瞬态字段随请求传入，由 SerialCaptureServiceImpl 落到本表。
--
-- 索引：
--   按明细行反查序列号是入库/出库核销与追溯的常用条件，加普通（非唯一）索引。
--   (tenant_id, source_type, source_item_id) —— tenant_id 放最左，与多租户
--   拦截器拼出的 WHERE 条件保持一致的选择性顺序。
--
-- 幂等性：
--   本文件可重复执行（ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS）。
--   不涉及任何 DDL 之外的数据变更，不修改历史迁移 V11.646 / V11.647。
-- =============================================================================

ALTER TABLE public.serial_number
    ADD COLUMN IF NOT EXISTS source_type VARCHAR(64);

ALTER TABLE public.serial_number
    ADD COLUMN IF NOT EXISTS source_id BIGINT;

ALTER TABLE public.serial_number
    ADD COLUMN IF NOT EXISTS source_item_id BIGINT;

-- 普通索引：同一明细行可能对应多个序列号（数量 > 1），因此不能建唯一索引。
CREATE INDEX IF NOT EXISTS idx_serial_number_tenant_source_item
    ON public.serial_number (tenant_id, source_type, source_item_id);
