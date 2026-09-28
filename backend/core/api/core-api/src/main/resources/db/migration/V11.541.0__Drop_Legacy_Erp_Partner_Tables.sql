-- V11.541.0: 彻底下线 erp_partner 系列遗留表（往来单位统一到 biz_party）
--
-- 背景（docs/往来单位与配送模块合并方案-20260928.md §2）：
--   `V9.13.2__Drop_ERP_Partner_Tables.sql` 在 2026-06-30 **已成功执行**（flyway_schema_history 可查），
--   但表至今仍在 —— 根因是 `DatabaseInitializer.java` 里有旧种子在**每次启动时重新建表**：
--     - safeCreateTable("erp_partner", ...)          （原 812-830 行）
--     - safeCreateTable("erp_partner_category", ...) （原 832-838 行）
--   本次先摘掉这两段建表语句，再由本迁移执行 DROP；否则 DROP 一定被下一次启动还原。
--
--   除这两张外，库中还存在 3 张同名系列的残留表（V3.1.0 建、V9.13.2 未覆盖、无任何 Java 实体）：
--     erp_partner_contact / erp_partner_role / erp_partner_logistics_ext
--   一并清理。
--
-- ⚠️ `erp_partner_attachment` **不在删除范围** —— 它是**活表**（11 行），
--    由 `cn.aiedge.erp.party.entity.PartyAttachment` 与前端 `CertUploadList`（证件上传）在用，
--    只是名字沿用了旧前缀，与本次清理无关。
--
-- 处置前实核 devdb（2026-09-28）：5 张表**均 0 行**，且**无任何外键指向它们**（pg_constraint 已查），
-- 故 DROP 无数据损失、无级联副作用。

-- 1) 残留数据自检：非 0 行只报警不阻断（本迁移不动数据，交由人工复核后再删）
DO $$
DECLARE
    t TEXT;
    n BIGINT;
BEGIN
    FOREACH t IN ARRAY ARRAY['erp_partner', 'erp_partner_category', 'erp_partner_contact',
                             'erp_partner_role', 'erp_partner_logistics_ext'] LOOP
        BEGIN
            EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
            IF n > 0 THEN
                RAISE WARNING '遗留表 % 仍有 % 行数据，本次将被 DROP（请确认已迁移到 biz_party）', t, n;
            END IF;
        EXCEPTION WHEN undefined_table THEN
            NULL;  -- 表本就不存在（已被 V9.13.2 删掉）→ 跳过
        END;
    END LOOP;
END $$;

-- 2) 删除遗留表（幂等）
DROP TABLE IF EXISTS erp_partner CASCADE;
DROP TABLE IF EXISTS erp_partner_category CASCADE;
DROP TABLE IF EXISTS erp_partner_contact CASCADE;
DROP TABLE IF EXISTS erp_partner_role CASCADE;
DROP TABLE IF EXISTS erp_partner_logistics_ext CASCADE;

-- 3) 记录迁移日志（供追溯与回滚；biz_migration_log 无 tenant_id 列，已在租户忽略清单内）
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('erp_partner',               'biz_party', 0, 'SUCCESS', NOW()),
    ('erp_partner_category',      'biz_party_category', 0, 'SUCCESS', NOW()),
    ('erp_partner_contact',       'biz_party_contact', 0, 'SUCCESS', NOW()),
    ('erp_partner_role',          'biz_party_role', 0, 'SUCCESS', NOW()),
    ('erp_partner_logistics_ext', 'dms_channel', 0, 'SUCCESS', NOW());
