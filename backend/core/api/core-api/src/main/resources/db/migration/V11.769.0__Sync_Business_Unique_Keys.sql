-- 外链同步业务主表的幂等唯一键。
--
-- 同步适配器的逻辑唯一键是 (单号, source_id)；但业务表此前没有对应唯一索引，
-- 并发/重跑时「先查后写」存在竞态，可能插出重复单。这里补 partial unique index：
--   · 只约束 source_id 非空的同步单（本地自建单 source_id 为 NULL，不受影响）；
--   · 建索引前先查重，已有重复则跳过并留 NOTICE，交由人工对账后再建。
DO $$
DECLARE
    dup_exists boolean;
BEGIN
    IF to_regclass('public.erp_sale_order') IS NOT NULL
       AND EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = 'public' AND table_name = 'erp_sale_order'
                     AND column_name = 'source_id')
       AND NOT EXISTS (SELECT 1 FROM pg_indexes
                       WHERE schemaname = 'public' AND indexname = 'uk_erp_sale_order_tenant_no_src')
    THEN
        SELECT EXISTS (
            SELECT 1 FROM erp_sale_order
            WHERE deleted = 0 AND source_id IS NOT NULL
            GROUP BY tenant_id, order_no, source_id
            HAVING COUNT(*) > 1
            LIMIT 1
        ) INTO dup_exists;

        IF dup_exists THEN
            RAISE NOTICE 'erp_sale_order 存在重复(单号+来源)行，跳过 uk_erp_sale_order_tenant_no_src';
        ELSE
            CREATE UNIQUE INDEX uk_erp_sale_order_tenant_no_src
                ON erp_sale_order (tenant_id, order_no, source_id)
                WHERE deleted = 0 AND source_id IS NOT NULL;
        END IF;
    END IF;
END $$;

-- 零售单：retail_no 由本系统/POS 生成，按租户唯一。
DO $$
DECLARE
    dup_exists boolean;
BEGIN
    IF to_regclass('public.erp_retail_order') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM pg_indexes
                       WHERE schemaname = 'public' AND indexname = 'uk_erp_retail_order_tenant_no')
    THEN
        SELECT EXISTS (
            SELECT 1 FROM erp_retail_order
            WHERE deleted = 0
            GROUP BY tenant_id, retail_no
            HAVING COUNT(*) > 1
            LIMIT 1
        ) INTO dup_exists;

        IF dup_exists THEN
            RAISE NOTICE 'erp_retail_order 存在重复(租户+零售单号)行，跳过 uk_erp_retail_order_tenant_no';
        ELSE
            CREATE UNIQUE INDEX uk_erp_retail_order_tenant_no
                ON erp_retail_order (tenant_id, retail_no)
                WHERE deleted = 0;
        END IF;
    END IF;
END $$;
