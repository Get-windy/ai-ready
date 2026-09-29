-- 修正 erp_sale_outbound_item.expiry_date 的列类型
--
-- 背景：实体 `SaleOutboundItem.expiryDate` 是 `LocalDate`（同表 production_date 是
-- LocalDateTime、validity_date 是 timestamp，均正常），但该列在库里是 `character varying`
-- —— 全库只有这一张表的 expiry_date 是 varchar（其余 16 张表的同名列都是 date）。
--
-- 症状：只要该表有数据，销售明细查询就会在读取结果集时抛
--   BadSqlGrammarException: Error attempting to get column 'expiry_date' from result set.
--   Cause: Cannot convert the column of type VARCHAR to requested type java.time.LocalDate
-- ⇒ 「销售 → 销售明细查询」页整页 500（SalesDetailQueryServiceImpl.queryRows:87）。
--
-- 幂等：已是 date 时跳过；空串按 NULL 处理，避免转换失败。

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'erp_sale_outbound_item'
          AND column_name = 'expiry_date'
          AND data_type <> 'date'
    ) THEN
        ALTER TABLE erp_sale_outbound_item
            ALTER COLUMN expiry_date TYPE DATE USING NULLIF(expiry_date, '')::date;
    END IF;
END $$;
