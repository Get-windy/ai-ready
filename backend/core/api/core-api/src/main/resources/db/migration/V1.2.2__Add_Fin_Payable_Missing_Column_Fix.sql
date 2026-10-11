-- V1.2.2: Add missing columns to fin_payable table (fix)
-- V1.2.1 may have been skipped or the column still missing; re-apply.
-- We also add the column for the erp_finance schema if it uses a separate table.
--
-- ⚠️ B7/C5 修复（2026-10-11）：本脚本原先只判「列不存在」就 ALTER，未判「表是否存在」。
--    而 fin_payable 的建表在 V1.2.5 —— 版本号更大的脚本 ⇒ 在**全新库**上本脚本先执行，
--    基表尚不存在，ALTER TABLE fin_payable 直接失败（ERROR: relation "fin_payable" does not exist），
--    整条 Flyway 迁移链在 V1.2.2 处中断（V1.2.5 及之后 600+ 个迁移全都跑不到）。
--    这与 V1.2.1 的写法不一致：V1.2.1 用的是 `ALTER TABLE IF EXISTS`（表不存在即跳过）。
--    修复：外层加「表存在」判断，语义与 V1.2.1 对齐 —— 表不存在就什么都不做。
DO $$
BEGIN
    -- fin_payable (core-api module)
    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'fin_payable') THEN
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_name = 'fin_payable' AND column_name = 'supplier_name') THEN
            ALTER TABLE fin_payable ADD COLUMN supplier_name VARCHAR(500) DEFAULT NULL;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_name = 'fin_payable' AND column_name = 'contract_id') THEN
            ALTER TABLE fin_payable ADD COLUMN contract_id BIGINT DEFAULT NULL;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_name = 'fin_payable' AND column_name = 'contract_no') THEN
            ALTER TABLE fin_payable ADD COLUMN contract_no VARCHAR(200) DEFAULT NULL;
        END IF;
    END IF;
END $$;
