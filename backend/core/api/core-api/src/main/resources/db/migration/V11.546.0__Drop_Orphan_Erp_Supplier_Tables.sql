-- V11.546.0（原拟 11.545.0，与同事的 V11.545.0__Retire_Role_Effective_Menu 撞号，按「让号判据」让出）: 清掉 erp_supplier 系列的 3 张孤儿表
--
-- 背景：V11.544.0 把供应商主数据并入 biz_party 之后，`erp_supplier*` 只剩这 3 张表。
-- 判定依据（2026-09-28 实核，脚本 tools/audit-orphan-tables.py）：
--   · **0 行**（逐表 count(*) 确认）
--   · **全仓无任何运行期消费方** —— 既无 `@TableName` / JPA `@Table` 实体映射，
--     也无 Java/XML/Python/前端里的 SQL 引用（`FROM|JOIN|INTO|UPDATE|TABLE` 邻接均无）
--   · **不在 `DatabaseInitializer.safeCreateTable` 里** ⇒ 删掉不会像 erp_partner / erp_supplier
--     那样被每次启动重建（那两次的根因见 V11.541.0 / V11.544.0 注释）
--
-- 三张表各自的由来（供追溯，不代表有消费方）：
--   erp_supplier_benefit       —— 供应商权益（对应已下线的 erp_supplier_level.benefit_count）
--   erp_supplier_notification  —— 供应商通知（通知模块的实体实际映射的是
--                                 supplier_notification_config / _record，与这张表无关）
--   erp_supplier_points_rule   —— 积分规则（superseded by biz_party_points_record 的流水设计）
--
-- ⚠️ 这三张表不在方案《往来单位与配送模块合并方案-20260928.md》§3.2 的清单里，
--    属于「并表后暴露出来的遗留孤儿」，由用户 2026-09-28 单独批准清理。

-- 自检：非 0 行只报警不阻断（本批实测均 0 行；有数据时先人工核对）
DO $$
DECLARE
    t TEXT;
    n BIGINT;
BEGIN
    FOREACH t IN ARRAY ARRAY['erp_supplier_benefit', 'erp_supplier_notification', 'erp_supplier_points_rule'] LOOP
        BEGIN
            EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
            IF n > 0 THEN
                RAISE WARNING '孤儿表 % 仍有 % 行数据，本次将被 DROP（请确认无需保留）', t, n;
            END IF;
        EXCEPTION WHEN undefined_table THEN
            NULL;  -- 表本就不存在 → 跳过
        END;
    END LOOP;
END $$;

DROP TABLE IF EXISTS erp_supplier_benefit CASCADE;
DROP TABLE IF EXISTS erp_supplier_notification CASCADE;
DROP TABLE IF EXISTS erp_supplier_points_rule CASCADE;

INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('erp_supplier_benefit',      '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('erp_supplier_notification', '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('erp_supplier_points_rule',  '(DROP 孤儿表)', 0, 'SUCCESS', NOW());
