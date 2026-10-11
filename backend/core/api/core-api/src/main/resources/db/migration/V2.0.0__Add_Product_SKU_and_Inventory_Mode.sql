-- =====================================================
-- V2.0.0: 产品增加SKU、库存增加序列号/SKU、库存管理模式配置
-- =====================================================

-- 1. erp_product 增加 sku 字段
ALTER TABLE erp_product
    ADD COLUMN IF NOT EXISTS sku VARCHAR(100);

COMMENT ON COLUMN erp_product.sku IS 'SKU(库存单位编码)，用于SKU管理模式';
CREATE INDEX IF NOT EXISTS idx_product_sku ON erp_product(tenant_id, sku);

-- 2. erp_stock 增加序列号和SKU字段（用于SERIAL/SKU管理模式）
ALTER TABLE erp_stock
    ADD COLUMN IF NOT EXISTS serial_no VARCHAR(100),
    ADD COLUMN IF NOT EXISTS sku VARCHAR(100);

COMMENT ON COLUMN erp_stock.serial_no IS '序列号（序列号管理模式使用）';
COMMENT ON COLUMN erp_stock.sku IS 'SKU（SKU管理模式使用）';
CREATE INDEX IF NOT EXISTS idx_stock_serial ON erp_stock(tenant_id, serial_no);
CREATE INDEX IF NOT EXISTS idx_stock_sku ON erp_stock(tenant_id, sku);

-- 3. 库存管理模式配置（默认BATCH）
-- ⚠️ 2026-10-11「全新库可重放」修复：`sys_project_config` 由 V5.0.0 创建，版本号晚于本脚本
--    ⇒ 全新库跑到这里时表还不存在。包一层「表存在才执行」；已有库在 baseline 之前，不执行。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'sys_project_config') THEN
        INSERT INTO sys_project_config (tenant_id, config_key, config_value, config_type, config_group, description, status)
        VALUES (0, 'inventory.mode', 'BATCH', 'string', 'inventory', '库存管理模式: BATCH-批次管理 SERIAL-序列号管理 SKU-SKU管理', 1)
        ON CONFLICT DO NOTHING;
    END IF;
END $$;
