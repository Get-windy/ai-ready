-- =============================================================================
-- V11.647.0 批次台账幂等键
--
-- 背景（2026-10-16 修正）：
--   InventoryChangeEvent 会被重投/补跑（同一张单据再次触发库存过账），
--   而 batch_number 的数量与 batch_flow_record 的流水必须**只入账一次**。
--   应用层先查重，本迁移在数据库侧用部分唯一索引兜底。
--
-- 旧口径的两个缺陷：
--   1. 没有 source_type ⇒ 不同来源表的单据 ID 相同时会被误判为重复；
--   2. 只有单据 ID（flow_id）⇒ 同一张单据里「同商品 + 同批次」的多行明细，
--      第二行会被误判为重复而跳过，导致批次账增量小于 erp_stock。
--
-- 新键（两套，互斥）：
--   ① 有明细行 ID：
--      (tenant_id, source_type, source_item_id, batch_id, flow_type)
--      WHERE source_item_id IS NOT NULL
--   ② 无明细行 ID：
--      (tenant_id, source_type, flow_id, batch_id, flow_type)
--      WHERE source_item_id IS NULL AND flow_id IS NOT NULL
--
--   · flow_id    = 来源单据 ID（事件里的 sourceId）；
--   · source_item_id = 来源明细行 ID（事件里的 sourceItemId）；
--   · flow_type  = IN / OUT；
--   · source_type / flow_id 都为 NULL 的流水不参与唯一性约束。
--
-- 存量数据风险（只读检查，本迁移不执行任何 DML）：
--   batch_flow_record 当前为 0 行；若换到有数据的库，上线前请先跑：
--
--     -- ① 有明细行 ID
--     SELECT tenant_id, source_type, source_item_id, batch_id, flow_type, count(*)
--       FROM public.batch_flow_record
--      WHERE source_item_id IS NOT NULL
--      GROUP BY tenant_id, source_type, source_item_id, batch_id, flow_type
--     HAVING count(*) > 1;
--
--     -- ② 无明细行 ID
--     SELECT tenant_id, source_type, flow_id, batch_id, flow_type, count(*)
--       FROM public.batch_flow_record
--      WHERE source_item_id IS NULL AND flow_id IS NOT NULL
--      GROUP BY tenant_id, source_type, flow_id, batch_id, flow_type
--     HAVING count(*) > 1;
--
--   结果必须均为 0 行。若存在重复，对应的 DO 块会跳过建索引并打 NOTICE，
--   不会让迁移整体失败；此时幂等性暂由应用层查重保证，需人工归并后重跑。
--
-- 说明：
--   1. 本文件可重复执行：ADD COLUMN IF NOT EXISTS / DROP INDEX IF EXISTS /
--      CREATE UNIQUE INDEX IF NOT EXISTS + DO 块判断。
--   2. 这里不用 CREATE INDEX CONCURRENTLY：Flyway 默认在事务中执行迁移，
--      CONCURRENTLY 不能出现在事务块内；当前表为 0 行，普通建索引代价可忽略。
--   3. tenant_id 为 NULL 的行不会互相判重（PostgreSQL 唯一索引中 NULL 互不相等）。
--      业务写入由租户拦截器补 tenant_id。
-- =============================================================================

ALTER TABLE public.batch_flow_record
    ADD COLUMN IF NOT EXISTS source_type VARCHAR(64);

ALTER TABLE public.batch_flow_record
    ADD COLUMN IF NOT EXISTS source_item_id BIGINT;

-- 旧索引不再保留：旧键缺 source_type，且无法区分同一单据的多行明细。
DROP INDEX IF EXISTS public.uk_batch_flow_record_tenant_batch_type_flow;

DO $$
BEGIN
    IF to_regclass('public.batch_flow_record') IS NULL THEN
        RAISE NOTICE 'V11.647.0: batch_flow_record 不存在，跳过';
        RETURN;
    END IF;

    -- ① 有明细行 ID：按「来源行」判重
    IF EXISTS (
        SELECT 1
          FROM public.batch_flow_record
         WHERE source_item_id IS NOT NULL
         GROUP BY tenant_id, source_type, source_item_id, batch_id, flow_type
        HAVING count(*) > 1
    ) THEN
        RAISE NOTICE 'V11.647.0: batch_flow_record 存在 (tenant_id, source_type, source_item_id, batch_id, flow_type) 重复，跳过索引创建';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS uk_batch_flow_record_tenant_source_item_batch_type
            ON public.batch_flow_record (tenant_id, source_type, source_item_id, batch_id, flow_type)
            WHERE source_item_id IS NOT NULL;
        RAISE NOTICE 'V11.647.0: 已创建 uk_batch_flow_record_tenant_source_item_batch_type';
    END IF;

    -- ② 无明细行 ID：退化为按「来源单据」判重
    IF EXISTS (
        SELECT 1
          FROM public.batch_flow_record
         WHERE source_item_id IS NULL
           AND flow_id IS NOT NULL
         GROUP BY tenant_id, source_type, flow_id, batch_id, flow_type
        HAVING count(*) > 1
    ) THEN
        RAISE NOTICE 'V11.647.0: batch_flow_record 存在 (tenant_id, source_type, flow_id, batch_id, flow_type) 重复，跳过索引创建';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS uk_batch_flow_record_tenant_source_flow_batch_type
            ON public.batch_flow_record (tenant_id, source_type, flow_id, batch_id, flow_type)
            WHERE source_item_id IS NULL AND flow_id IS NOT NULL;
        RAISE NOTICE 'V11.647.0: 已创建 uk_batch_flow_record_tenant_source_flow_batch_type';
    END IF;
END
$$;
