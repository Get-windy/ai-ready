-- V11.543.0: 供应商绩效 / 积分找到新落点（改名到 biz_party_* 命名体系）
--
-- 方案：docs/往来单位与配送模块合并方案-20260928.md §3.2
--   往来单位一律统一到 biz_party，供应商只是**往来单位的一个类型**（roles='SUPPLIER'）。
--   落点表：
--     erp_supplier                 → biz_party（roles='SUPPLIER'）     ⏸ 未落地（见文末）
--     erp_supplier_level           → biz_supplier_grade                ✅ V11.542.0 已完成
--     erp_supplier_performance     → biz_party_performance             ✅ 本迁移
--     erp_supplier_points_record   → biz_party_points_record           ✅ 本迁移
--     erp_inquiry_quotation        → 保留（属采购协同），supplier_id 改指 biz_party.id
--     supplier_notification_*      → 保留，同上
--
-- 处置前实核 devdb（2026-09-28）：两张明细表**均为 0 行** ⇒ 改名不涉及数据搬运，也不需要 id 映射表。
--
-- ⚠️ 两张明细表的 `tenant_id` 建成了 **character varying**，而 MyBatis 租户拦截器注入的是 Long
--    ⇒ 现有查询本就会报「operator does not exist: character varying = bigint」
--    （且这两张表**不在** IGNORE_TENANT_TABLES 清单内）。本次一并改成 BIGINT。
--
-- ⚠️ 为什么**没有**在本迁移里 DROP `erp_supplier`：
--    `/api/supplier/**` 仍被**在用页面**当下拉源（采购合同、发票表单、对账管理），
--    `SupplierServiceImpl` 的 30 个方法全部读写 erp_supplier。必须先完成「服务改走
--    Party/biz_party」这一步，才能在同一次构建里 DROP；否则供应商下拉与供应商详情会整块 500。
--    另外 `DatabaseInitializer` 里还有 `safeCreateTable("erp_supplier", ...)` + 一段
--    safeAddColumn —— **DROP 之前必须先摘掉**，否则与 erp_partner 一样会被每次启动重建
--    （V11.541.0 的实证：写了 DROP，表照样在）。

-- ══════════════════════════════════════════════════════════════════
-- 一、绩效表：erp_supplier_performance → biz_party_performance
-- ══════════════════════════════════════════════════════════════════
DO $$
BEGIN
    IF to_regclass('public.erp_supplier_performance') IS NOT NULL
       AND to_regclass('public.biz_party_performance') IS NULL THEN
        ALTER TABLE erp_supplier_performance RENAME TO biz_party_performance;
        RAISE NOTICE 'erp_supplier_performance 已改名为 biz_party_performance';
    END IF;

    IF to_regclass('public.biz_party_performance') IS NOT NULL THEN
        -- 语义列改名：这是「往来单位」的绩效，不再专指 erp_supplier
        IF EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'biz_party_performance' AND column_name = 'supplier_id') THEN
            ALTER TABLE biz_party_performance RENAME COLUMN supplier_id TO party_id;
        END IF;
        IF EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'biz_party_performance' AND column_name = 'supplier_code') THEN
            ALTER TABLE biz_party_performance RENAME COLUMN supplier_code TO party_code;
        END IF;
        -- 租户列类型对齐（原为 varchar，租户拦截器注入 Long ⇒ 类型不匹配必报错）
        IF (SELECT data_type FROM information_schema.columns
             WHERE table_name = 'biz_party_performance' AND column_name = 'tenant_id') <> 'bigint' THEN
            ALTER TABLE biz_party_performance
                ALTER COLUMN tenant_id TYPE BIGINT USING NULLIF(tenant_id, '')::BIGINT;
            RAISE NOTICE 'biz_party_performance.tenant_id 已改为 BIGINT';
        END IF;
        CREATE INDEX IF NOT EXISTS idx_bpp_party ON biz_party_performance(party_id);
        CREATE INDEX IF NOT EXISTS idx_bpp_tenant ON biz_party_performance(tenant_id);
    END IF;
END $$;
COMMENT ON TABLE biz_party_performance IS '往来单位绩效（原 erp_supplier_performance；party_id 指向 biz_party）';
COMMENT ON COLUMN biz_party_performance.party_id IS '往来单位ID（biz_party.id；供应商时 biz_party.roles=SUPPLIER）';

-- ══════════════════════════════════════════════════════════════════
-- 二、积分表：erp_supplier_points_record → biz_party_points_record
-- ══════════════════════════════════════════════════════════════════
DO $$
BEGIN
    IF to_regclass('public.erp_supplier_points_record') IS NOT NULL
       AND to_regclass('public.biz_party_points_record') IS NULL THEN
        ALTER TABLE erp_supplier_points_record RENAME TO biz_party_points_record;
        RAISE NOTICE 'erp_supplier_points_record 已改名为 biz_party_points_record';
    END IF;

    IF to_regclass('public.biz_party_points_record') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'biz_party_points_record' AND column_name = 'supplier_id') THEN
            ALTER TABLE biz_party_points_record RENAME COLUMN supplier_id TO party_id;
        END IF;
        IF EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'biz_party_points_record' AND column_name = 'supplier_code') THEN
            ALTER TABLE biz_party_points_record RENAME COLUMN supplier_code TO party_code;
        END IF;
        IF (SELECT data_type FROM information_schema.columns
             WHERE table_name = 'biz_party_points_record' AND column_name = 'tenant_id') <> 'bigint' THEN
            ALTER TABLE biz_party_points_record
                ALTER COLUMN tenant_id TYPE BIGINT USING NULLIF(tenant_id, '')::BIGINT;
            RAISE NOTICE 'biz_party_points_record.tenant_id 已改为 BIGINT';
        END IF;
        CREATE INDEX IF NOT EXISTS idx_bppr_party ON biz_party_points_record(party_id);
        CREATE INDEX IF NOT EXISTS idx_bppr_tenant ON biz_party_points_record(tenant_id);
    END IF;
END $$;
COMMENT ON TABLE biz_party_points_record IS '往来单位积分流水（原 erp_supplier_points_record；party_id 指向 biz_party）';
COMMENT ON COLUMN biz_party_points_record.party_id IS '往来单位ID（biz_party.id；供应商时 biz_party.roles=SUPPLIER）';

-- ══════════════════════════════════════════════════════════════════
-- 三、迁移日志
-- ══════════════════════════════════════════════════════════════════
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('erp_supplier_performance',   'biz_party_performance',   0, 'SUCCESS', NOW()),
    ('erp_supplier_points_record', 'biz_party_points_record', 0, 'SUCCESS', NOW());
