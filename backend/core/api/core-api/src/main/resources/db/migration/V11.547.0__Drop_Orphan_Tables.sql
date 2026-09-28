-- V11.547.0: 清理全仓孤儿表（51 张）
--
-- 判定依据：`tools/audit-orphan-tables.py`（只读审计，明细 `tool-results/orphan-tables.json`），
-- 用户 2026-09-28 逐项复核后批准全部清理。
--
-- 【什么叫孤儿】真库存在，但**全仓找不到任何运行期消费方**：
--   · 无 MyBatis-Plus `@TableName` 映射、无 JPA `@Table` 映射；
--   · Java / mapper XML / sync-engine Python / 前端 `.ts|.vue` 里都没有 SQL 引用
--     （`FROM|JOIN|INTO|UPDATE|TRUNCATE|REFERENCES|TABLE` 邻接）；
--   · 逐表 `count(*)` = **0**；
--   · **不在 `DatabaseInitializer.safeCreateTable` 里** —— 在里面就删不掉，
--     每次启动会被重建（`erp_partner` V11.541.0 / `erp_supplier` V11.544.0 两次实证）。
--
-- 【为什么有 51 张】多套设计被替换后旧表没清：
--   fin_* 9（旧报表设计，已改用 finance_report / report_definition）
--   fee_* 7（旧费用设计，已改用 erp_expense_doc）
--   erp_marketing_* 6（旧促销引擎）、purchase_* 6（旧询比价/候选供应商）
--   erp_kit_* 4（旧组装拆卸）、batch* 3、inventory_* 3、sys_* 3、其余散表
--   以及 4 张「名字与在用表撞车」的旧表：
--     mall_order / mall_order_item（`ErpSaleOrderMall` 的 javadoc 明写「替代 mall_order 表」，
--     实际映射 erp_sale_order / erp_sale_order_item）、
--     purchase_order_item（在用 erp_purchase_order_item）、
--     erp_purchase_cost_sharing（在用 erp_cost_sharing）
--
-- ⚠️ **明确不在清理范围**：4 张**有数据的手工备份表**，一张都不动 ——
--   sys_role_permission_backup_20260927(2981) / sys_user_role_backup_20260927(46)
--   / finance_ledger_backup_20260926(22) / sys_role_backup_20260927(5)
-- ⚠️ 另有 4 张**看着像孤儿其实在用**，也不动 ——
--   biz_migration_log（迁移审计日志）、biz_party_address（SystemRebuildService 清理路径）、
--   erp_finance_subject（DataFixController 的 DDL 端点会建它）、sys_job_log（维护白名单配置）。
--
-- 【安全设计】**非空则跳过、不阻断**：逐表先 count(*)，为 0 才 DROP；
-- 万一有数据只 WARNING 并跳过该表（不 RAISE EXCEPTION）。
-- 理由：迁移里 RAISE 会让 Flyway 失败 ⇒ **整个应用起不来**（见 V11.545/546 重号那次），
-- 为一张意外非空的表把全站拖下水不划算；跳过 + 日志足以让人发现并人工处置。

DO $$
DECLARE
    orphans TEXT[] := ARRAY[
        -- 旧报表设计（已改用 finance_report / report_definition）
        'fin_analysis_report', 'fin_balance_sheet', 'fin_cash_flow_statement',
        'fin_chart_config', 'fin_data_analysis', 'fin_data_source',
        'fin_financial_report', 'fin_report_instance', 'fin_report_template',
        'fin_profit_statement',
        -- 旧费用设计（已改用 erp_expense_doc）
        'fee_application', 'fee_application_item', 'fee_approval_record',
        'fee_payment_record', 'fee_reimbursement', 'fee_reimbursement_item',
        'fee_statistics',
        -- 旧促销引擎
        'erp_marketing_discount', 'erp_marketing_freight', 'erp_marketing_gift',
        'erp_marketing_rule_product', 'erp_marketing_threshold', 'erp_marketing_tiered',
        -- 旧询比价 / 候选供应商
        'purchase_order_item', 'purchase_quote_comparison', 'purchase_quote_contract',
        'purchase_supplier_candidate', 'purchase_supplier_evaluation', 'purchase_supplier_quotation',
        -- 旧组装拆卸
        'erp_kit_assembly', 'erp_kit_assembly_item',
        'erp_kit_disassembly', 'erp_kit_disassembly_item',
        -- 批次 / 缓存 / 日志类
        'batch_rule', 'batch_snapshot_cache', 'batchsn_audit_log',
        'inventory_query_cache', 'inventory_report_items', 'inventory_reports',
        'serial_status_cache', 'traceability_log',
        -- 旧调度设计（在用是 scheduled_task / scheduled_task_log）
        'sys_job', 'sys_scheduled_task', 'sys_task_execute_log',
        -- 名字与在用表撞车的旧表
        'mall_order', 'mall_order_item', 'mall_category',
        -- 其余散表
        'erp_commission_settlement_config', 'erp_purchase_sales_driven',
        'erp_purchase_cost_sharing', 'finance_auxiliary_balance'
    ];
    t TEXT;
    n BIGINT;
    dropped INT := 0;
    skipped TEXT[] := ARRAY[]::TEXT[];
BEGIN
    FOREACH t IN ARRAY orphans LOOP
        IF to_regclass('public.' || t) IS NULL THEN
            CONTINUE;  -- 本就不存在（幂等重跑）
        END IF;

        EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
        IF n > 0 THEN
            RAISE WARNING '孤儿表 % 有 % 行数据，按「非空不删」跳过（请人工核对后再处置）', t, n;
            skipped := array_append(skipped, t || '(' || n || ')');
            CONTINUE;
        END IF;

        EXECUTE format('DROP TABLE IF EXISTS %I CASCADE', t);
        dropped := dropped + 1;
    END LOOP;

    RAISE NOTICE '孤儿表清理完成：DROP % 张，跳过 % 张 %',
        dropped, COALESCE(array_length(skipped, 1), 0), COALESCE(skipped::TEXT, '{}');
END $$;

-- 迁移日志（按簇记，便于追溯；这张表本身是「看着像孤儿其实在用」的审计日志，不在清理范围）
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('fin_*(10 张)',        '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('fee_*(7 张)',         '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('erp_marketing_*(6 张)', '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('purchase_*(6 张)',    '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('erp_kit_*(4 张)',     '(DROP 孤儿表)', 0, 'SUCCESS', NOW()),
    ('batch*/inventory_*/sys_*/杂表(18 张)', '(DROP 孤儿表)', 0, 'SUCCESS', NOW());
