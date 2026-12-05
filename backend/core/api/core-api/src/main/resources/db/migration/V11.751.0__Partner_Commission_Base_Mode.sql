-- ══════════════════════════════════════════════════════════════════════════════
-- 伙伴佣金基数口径：平台可按伙伴合同选择「含税实收 / 不含税实收」
--
--   INCLUSIVE（默认）：基数 = 档位含税实收（平台支出更高）
--   EXCLUSIVE       ：基数 = 含税实收 ÷ (1 + 税率)，按 partner.tax_rate 换算
--
-- 每条佣金快照 base_mode，合同中途改口径不影响历史台账。
-- ══════════════════════════════════════════════════════════════════════════════

ALTER TABLE partner
    ADD COLUMN IF NOT EXISTS commission_base_mode VARCHAR(16) NOT NULL DEFAULT 'INCLUSIVE';

ALTER TABLE partner_commission
    ADD COLUMN IF NOT EXISTS base_mode VARCHAR(16) NOT NULL DEFAULT 'INCLUSIVE';

INSERT INTO sys_platform_setting (setting_key, setting_value, description)
VALUES ('partner.commission.base_mode', 'INCLUSIVE',
        '伙伴佣金基数默认口径：INCLUSIVE 含税实收 / EXCLUSIVE 不含税实收')
ON CONFLICT (setting_key) DO NOTHING;

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM information_schema.columns
     WHERE table_name = 'partner' AND column_name = 'commission_base_mode';
    IF n = 0 THEN
        RAISE EXCEPTION 'partner.commission_base_mode 未创建';
    END IF;

    SELECT count(*) INTO n FROM information_schema.columns
     WHERE table_name = 'partner_commission' AND column_name = 'base_mode';
    IF n = 0 THEN
        RAISE EXCEPTION 'partner_commission.base_mode 未创建';
    END IF;
END $$;
