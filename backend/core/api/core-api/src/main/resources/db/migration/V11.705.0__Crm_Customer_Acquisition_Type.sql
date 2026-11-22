-- CRM 客户成交来源与回捞次数（2026-11-20）
--
-- 用于租户客户考核复盘：区分「新客成交」与「公海退回后再次成交（回捞）」。
--   acquisition_type：1 = 新客；2 = 公海回捞
--   reclaim_count   ：从公海被领取的次数（含首次领取）
--
-- 领取公海客户时由后端更新；新建客户默认 1/0。

ALTER TABLE crm_customer
    ADD COLUMN IF NOT EXISTS acquisition_type INTEGER DEFAULT 1;

ALTER TABLE crm_customer
    ADD COLUMN IF NOT EXISTS reclaim_count INTEGER DEFAULT 0;

COMMENT ON COLUMN crm_customer.acquisition_type IS '成交来源：1新客 2公海回捞';
COMMENT ON COLUMN crm_customer.reclaim_count IS '公海领取/回捞次数';

-- 租户可在「系统参数」覆盖；未配置时读平台默认 60 天
INSERT INTO sys_config (
    param_name, param_key, param_value, config_type, config_group,
    value_type, builtin, remark, tenant_id, deleted
)
SELECT 'CRM公海自动回收天数', 'crm.pool.auto-recovery-days', '60', 'system', 'crm',
       'number', true, '超过 N 天未成交/未跟进自动退回公海', 0, 0
WHERE NOT EXISTS (
    SELECT 1 FROM sys_config
     WHERE param_key = 'crm.pool.auto-recovery-days'
       AND tenant_id = 0
       AND deleted = 0
);
