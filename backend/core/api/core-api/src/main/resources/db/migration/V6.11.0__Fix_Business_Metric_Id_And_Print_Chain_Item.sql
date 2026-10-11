-- V6.11.0: Fix erp_business_metric.id sequence and add missing columns to sys_print_chain_item

-- 1. Fix erp_business_metric: id column lacks auto-increment sequence
-- ⚠️ 2026-10-11「全新库可重放」修复：`erp_business_metric` 由 V9.34.0 创建，版本号晚于本脚本
--    ⇒ 全新库跑到这里时表还不存在。
--    **注意守卫粒度**：序列 `erp_business_metric_id_seq` 必须**无条件**创建 —— 它不依赖表，
--    且 **V9.34.0 会引用它**（`nextval('erp_business_metric_id_seq')`）。若把它一起关进守卫，
--    V9.34.0 就会因"序列不存在"整脚本中断，连带十几个表建不出来（实测：失败数一度从 27 涨到 57）。
CREATE SEQUENCE IF NOT EXISTS erp_business_metric_id_seq;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'erp_business_metric') THEN
        ALTER TABLE erp_business_metric ALTER COLUMN id SET DEFAULT nextval('erp_business_metric_id_seq');
        PERFORM setval('erp_business_metric_id_seq', COALESCE((SELECT MAX(id) FROM erp_business_metric), 0) + 1, false);
    END IF;
END $$;

-- 2. Add missing columns to sys_print_chain_item
ALTER TABLE sys_print_chain_item ADD COLUMN IF NOT EXISTS screenshot_mode VARCHAR(20) NOT NULL DEFAULT 'DISABLED';
ALTER TABLE sys_print_chain_item ADD COLUMN IF NOT EXISTS screenshot_confirm_timeout INTEGER DEFAULT 300;
COMMENT ON COLUMN sys_print_chain_item.screenshot_mode IS '截图模式: DISABLED / MANUAL_CONFIRM / AUTO_CONFIRM';
COMMENT ON COLUMN sys_print_chain_item.screenshot_confirm_timeout IS '截图确认超时时间(秒)';
