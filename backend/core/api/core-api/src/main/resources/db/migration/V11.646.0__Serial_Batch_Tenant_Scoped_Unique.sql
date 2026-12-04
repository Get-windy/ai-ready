-- =============================================================================
-- V11.646.0 序列号 / 批次号唯一键改为「租户内唯一」
--
-- 背景（2026-10-16 实库核对）：
--   V9.12.0 建的是**全局**唯一索引：
--     uk_serial_number_serial_no  ON serial_number(serial_no)
--     uk_batch_number_batch_no    ON batch_number(batch_no)
--   这两个索引不含 tenant_id，多租户下 A 租户用过的序列号/批次号，B 租户再建
--   就会撞唯一键（报 400「数据不完整或存在冲突」），属于租户隔离缺口。
--
-- 目标：
--   serial_number  → (tenant_id, serial_no)                                  WHERE is_deleted = 0
--   batch_number   → (tenant_id, product_id, warehouse_id, batch_no)         WHERE is_deleted = 0
--
--   batch_number 必须带 warehouse_id：批次数量是「仓库 × 商品 × 批次」维度的，
--   只按 (tenant_id, product_id, batch_no) 唯一会让两个仓库的同一批次共用一行，
--   调拨「调出 -N / 调入 +N」净额变 0，仓库维度丢失。
--   加 is_deleted = 0 的部分索引，是为了让逻辑删除后的旧行不再占用唯一键
--   （与 MyBatis-Plus @TableLogic 的语义一致：删掉后可重新录入同号）。
--
-- ── 存量重复数据风险（只读检查，未执行任何 DDL/DML）────────────────────────────
--   2026-10-16 在 devdb 上执行：
--     SELECT count(*) FROM serial_number;  -- = 0
--     SELECT count(*) FROM batch_number;   -- = 0
--   两张表均为 0 行，因此创建唯一索引不会因存量重复失败。
--   上线前若换成有数据的库，请先跑下面两条只读 SQL，结果必须为 0 行：
--
--     SELECT tenant_id, serial_no, count(*)
--       FROM serial_number
--      WHERE is_deleted = 0
--      GROUP BY tenant_id, serial_no
--     HAVING count(*) > 1;
--
--     SELECT tenant_id, product_id, warehouse_id, batch_no, count(*)
--       FROM batch_number
--      WHERE is_deleted = 0
--      GROUP BY tenant_id, product_id, warehouse_id, batch_no
--     HAVING count(*) > 1;
--
--   若有重复，下面的 DO 块会跳过建索引并只打 NOTICE，不会让迁移整体失败；
--   但此时唯一性并未生效，需要先人工归并重复数据后重跑本迁移。
--
-- 说明：
--   1. 本文件可重复执行：DROP INDEX IF EXISTS / CREATE UNIQUE INDEX IF NOT EXISTS
--      + DO 块判断。Flyway 正常只会应用一次，这里的幂等主要防手工重放。
--   2. 这里不用 CREATE INDEX CONCURRENTLY：Flyway 默认在事务中执行迁移，
--      CONCURRENTLY 不能出现在事务块内。当前两张表均为 0 行，普通建索引代价可忽略。
--   3. tenant_id 为 NULL 的行不会互相判重（PostgreSQL 唯一索引中 NULL 互不相等）。
--      业务写入由租户拦截器补 tenant_id；若发现 NULL 行应先回填再依赖本索引。
-- =============================================================================

-- ── 0. 兼容历史：补 tenant_id ─────────────────────────────────────────────────
--   建表迁移（V9.12.0）没有给 serial_number / batch_number 带 tenant_id，
--   空库首启到此会因 `column "tenant_id" does not exist` 直接失败（生产已实测）。
--   这里先补列再建租户级唯一索引；IF EXISTS/IF NOT EXISTS 保证幂等，已补过的库无副作用。
ALTER TABLE IF EXISTS public.serial_number ADD COLUMN IF NOT EXISTS tenant_id BIGINT;
ALTER TABLE IF EXISTS public.batch_number  ADD COLUMN IF NOT EXISTS tenant_id BIGINT;

-- ── 1. serial_number ──────────────────────────────────────────────────────────
DROP INDEX IF EXISTS public.uk_serial_number_serial_no;

DO $$
BEGIN
    IF to_regclass('public.serial_number') IS NULL THEN
        RAISE NOTICE 'V11.646.0: serial_number 不存在，跳过';
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1
          FROM public.serial_number
         WHERE is_deleted = 0
         GROUP BY tenant_id, serial_no
        HAVING count(*) > 1
    ) THEN
        RAISE NOTICE 'V11.646.0: serial_number 存在 (tenant_id, serial_no) 重复，跳过唯一索引创建';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS uk_serial_number_tenant_serial_no
            ON public.serial_number (tenant_id, serial_no)
            WHERE is_deleted = 0;
        RAISE NOTICE 'V11.646.0: 已创建 uk_serial_number_tenant_serial_no';
    END IF;
END
$$;

-- ── 2. batch_number ───────────────────────────────────────────────────────────
DROP INDEX IF EXISTS public.uk_batch_number_batch_no;
-- 旧版本（本文件上一稿）曾建过不带仓库维度的索引；本迁移尚未在任何库执行，
-- 这里仍显式清理，便于手工重放时从旧版口径切换过来。
DROP INDEX IF EXISTS public.uk_batch_number_tenant_product_batch_no;

DO $$
BEGIN
    IF to_regclass('public.batch_number') IS NULL THEN
        RAISE NOTICE 'V11.646.0: batch_number 不存在，跳过';
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1
          FROM public.batch_number
         WHERE is_deleted = 0
         GROUP BY tenant_id, product_id, warehouse_id, batch_no
        HAVING count(*) > 1
    ) THEN
        RAISE NOTICE 'V11.646.0: batch_number 存在 (tenant_id, product_id, warehouse_id, batch_no) 重复，跳过唯一索引创建';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS uk_batch_number_tenant_product_warehouse_batch
            ON public.batch_number (tenant_id, product_id, warehouse_id, batch_no)
            WHERE is_deleted = 0;
        RAISE NOTICE 'V11.646.0: 已创建 uk_batch_number_tenant_product_warehouse_batch';
    END IF;
END
$$;
