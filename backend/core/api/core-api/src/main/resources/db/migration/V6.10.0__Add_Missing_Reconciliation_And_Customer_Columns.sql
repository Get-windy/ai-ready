-- =====================================================
-- V6.10.0: 补充 fin_reconciliation 和 crm_customer 缺失字段
-- =====================================================

-- 1. fin_reconciliation 表缺少 reconciliation_type 字段
-- ⚠️ 2026-10-11「全新库可重放」修复：`fin_reconciliation` 由 V9.34.0 创建，版本号晚于本脚本
--    ⇒ 全新库跑到这里时表还不存在。包一层「表存在才执行」；已有库该脚本早已执行过，不受影响。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'fin_reconciliation') THEN
        ALTER TABLE fin_reconciliation ADD COLUMN IF NOT EXISTS reconciliation_type VARCHAR(32);
        COMMENT ON COLUMN fin_reconciliation.reconciliation_type IS '对账类型: BANK-银行 CUSTOMER-客户 SUPPLIER-供应商';
        CREATE INDEX IF NOT EXISTS idx_reconciliation_type ON fin_reconciliation(tenant_id, reconciliation_type);
    END IF;
END $$;

-- 2. crm_customer 表缺少 department_name 字段
-- ⚠️ 2026-10-11「全新库可重放」修复：`crm_customer` 由 V9.11.0 创建，版本号晚于本脚本 ⇒ 守卫。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'crm_customer') THEN
        ALTER TABLE crm_customer ADD COLUMN IF NOT EXISTS department_name VARCHAR(200);
        COMMENT ON COLUMN crm_customer.department_name IS '部门名称';
        CREATE INDEX IF NOT EXISTS idx_customer_department_name ON crm_customer(tenant_id, department_name);
    END IF;
END $$;
