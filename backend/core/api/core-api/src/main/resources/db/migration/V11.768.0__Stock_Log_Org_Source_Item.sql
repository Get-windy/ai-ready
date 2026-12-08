-- 库存流水补齐「组织维度」与「来源明细行」：
--   source_item_id：同单多行时用于幂等去重（历史/无明细来源为 NULL）
--   org_id        ：页内组织上下文（无上下文时为 NULL），便于按组织对账
ALTER TABLE erp_stock_log ADD COLUMN IF NOT EXISTS source_item_id BIGINT;
ALTER TABLE erp_stock_log ADD COLUMN IF NOT EXISTS org_id BIGINT;

COMMENT ON COLUMN erp_stock_log.source_item_id IS '来源单据明细行 id；同单多行用于幂等去重，历史/无明细来源为 NULL';
COMMENT ON COLUMN erp_stock_log.org_id IS '组织维度（OrgContextHolder）；无组织上下文时为 NULL';

CREATE INDEX IF NOT EXISTS idx_erp_stock_log_org
    ON erp_stock_log (tenant_id, org_id, product_id);

CREATE INDEX IF NOT EXISTS idx_erp_stock_log_tenant_time
    ON erp_stock_log (tenant_id, create_time DESC);

-- 幂等唯一索引：只在 source_item_id 非空时生效（NULL 行互不冲突）。
-- 若历史数据已经存在重复来源明细行，则跳过并留下 NOTICE，交由人工对账后再建。
DO $$
DECLARE
    dup_exists boolean;
BEGIN
    IF to_regclass('public.erp_stock_log') IS NULL THEN
        RAISE NOTICE 'erp_stock_log 不存在，跳过库存流水索引';
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1 FROM pg_indexes
        WHERE schemaname = 'public' AND indexname = 'uk_erp_stock_log_source_item'
    ) THEN
        RETURN;
    END IF;

    SELECT EXISTS (
        SELECT 1 FROM erp_stock_log
        WHERE source_item_id IS NOT NULL
        GROUP BY tenant_id, source_type, source_id, source_item_id, change_type
        HAVING COUNT(*) > 1
        LIMIT 1
    ) INTO dup_exists;

    IF dup_exists THEN
        RAISE NOTICE 'erp_stock_log 存在重复来源明细行，跳过唯一索引 uk_erp_stock_log_source_item（请先对账）';
    ELSE
        CREATE UNIQUE INDEX uk_erp_stock_log_source_item
            ON erp_stock_log (tenant_id, source_type, source_id, source_item_id, change_type)
            WHERE source_item_id IS NOT NULL;
    END IF;
END $$;
