-- ══════════════════════════════════════════════════════════════════════════════
-- 新租户免费试用 + 平台配置 + 平台手动授予套餐
--
--   所有新租户默认赠送 3 个月试用期，时长由平台配置（sys_platform_setting）；
--   试用期按租户注册时间对齐，试用结束进入付费周期；
--   平台可手动授予任意档位（不经过支付），授予单记录 order_type=GRANT。
-- ══════════════════════════════════════════════════════════════════════════════

ALTER TABLE sys_tenant ADD COLUMN IF NOT EXISTS trial_start_time TIMESTAMP;
ALTER TABLE sys_tenant ADD COLUMN IF NOT EXISTS trial_end_time TIMESTAMP;

ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS months INTEGER;

CREATE TABLE IF NOT EXISTS sys_platform_setting (
    setting_key VARCHAR(100) PRIMARY KEY,
    setting_value VARCHAR(500),
    description VARCHAR(200),
    update_time TIMESTAMP DEFAULT now()
);

INSERT INTO sys_platform_setting (setting_key, setting_value, description)
VALUES ('tenant.trial.months', '3', '新租户免费试用月数')
ON CONFLICT (setting_key) DO NOTHING;

INSERT INTO sys_platform_setting (setting_key, setting_value, description)
VALUES ('ai.token.price_per_1k_fen', '2', 'AI Token 市场价（分/千 tokens），默认 0.02 元/千')
ON CONFLICT (setting_key) DO NOTHING;

INSERT INTO sys_platform_setting (setting_key, setting_value, description)
VALUES ('ai.token.alert_percent', '20', 'AI Token 余额预警阈值（百分比）')
ON CONFLICT (setting_key) DO NOTHING;

-- 已在试用期内的租户补齐 expire_time（若尚未设置）
UPDATE sys_tenant
SET expire_time = trial_end_time, update_time = now()
WHERE trial_end_time IS NOT NULL AND expire_time IS NULL AND deleted = 0;

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM sys_platform_setting
     WHERE setting_key = 'tenant.trial.months';
    IF n <> 1 THEN
        RAISE EXCEPTION 'tenant.trial.months 初始化失败';
    END IF;
END $$;
