-- V11.562.0: 清理遗留备份表与占位表（7 张）
--
-- 承接 V11.547.0（已清 51 张孤儿表），处理上一轮**有意留下、需单独裁定**的表。
-- 方案与逐张证据：docs/遗留孤儿表清理方案-20260929.md（用户 2026-09-29 批准执行）。
--
-- ⚠️ 取号说明：本方案初稿拟用 11.548.0，取号时双查发现**已被占用**
--    （`V11.548.0__Fix_SaleOutboundItem_ExpiryDate_Column_Type` 已在库里 applied）。
--    最终取 11.562.0（取号前同时查了目录最大号与 flyway_schema_history —— 2026-09-28 因只看目录撞过号，
--    那次是解析阶段拒启、应用连库都连不上）。
--
-- ══════════════════════════════════════════════════════════════════
-- 一、4 张手工备份表（**有数据**，删除前已导出 CSV 留档）
-- ══════════════════════════════════════════════════════════════════
-- 留档位置：tool-results/legacy-backup-20260929/*.csv
--   sys_role_backup_20260927.csv(5) / sys_user_role_backup_20260927.csv(46)
--   / sys_role_permission_backup_20260927.csv(2981) / finance_ledger_backup_20260926.csv(22)
--
-- 判定依据（键级差异，不是只看行数 —— 只看行数会误判：
-- `sys_user_role_backup`(46) 比在用的 `sys_user_role`(45) 还**多一行**）：
--   · 三张权限/角色备份里「在用表没有」的行**全部**指向同一个 E2E 测试主体
--     （角色 `E2E_T2_ADMIN` id 2099000000000009031、用户 2099000000000009021）
--     ⇒ 唯一独有内容是后来被清掉的 E2E 残留，业务价值为零。
--   · `finance_ledger_backup_20260926` 是 2026-09-26 总账重算前的快照，
--     与在用 `finance_ledger` **18/22 行数值不同**，唯一键对不上的是那行 `tenant_id IS NULL`
--     的科目 2203（旧 period_credit=2500/closing=-140 → 修正后 0/0）
--     ⇒ 它保存的是**已被凭证口径证伪的旧值**，留着只会把修好的总账改回错的。
--   · 4 张表均**不被任何代码/迁移引用**（只出现在本迁移与审计文档里）。
--
-- 这 4 张是非空表 ⇒ **不做「非空跳过」保护**（做了会被静默跳过、清理失效），
-- 但删前逐张 RAISE WARNING 报出行数，让"删了有数据的东西"在日志里留痕、可追溯。
DO $$
DECLARE
    t TEXT;
    n BIGINT;
    targets TEXT[] := ARRAY[
        'sys_role_backup_20260927',
        'sys_user_role_backup_20260927',
        'sys_role_permission_backup_20260927',
        'finance_ledger_backup_20260926'
    ];
BEGIN
    FOREACH t IN ARRAY targets LOOP
        IF to_regclass('public.' || t) IS NULL THEN CONTINUE; END IF;
        EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
        RAISE WARNING 'DROP 手工备份表 %（% 行）—— 已导出 CSV 到 tool-results/legacy-backup-20260929/', t, n;
        EXECUTE format('DROP TABLE IF EXISTS %I CASCADE', t);
    END LOOP;
END $$;

-- ══════════════════════════════════════════════════════════════════
-- 二、3 张「看着像孤儿、其实被代码牵着」的占位/死条目表（均为 0 行）
-- ══════════════════════════════════════════════════════════════════
-- 这三张的引用都是**空操作/死条目**，可删，但必须**同批完成代码侧改动**（本提交已含）：
--   · erp_finance_subject —— 仅由 DataFixController#fixSchema() 的第 8 个手写 DDL 块创建，
--     零读零写；会计科目真身是 finance_account_subject。代码侧已移除该 DDL 块，
--     否则调一次端点就会把表重新建出来、清理不闭环。
--   · sys_job_log —— 只是 DataMaintenanceProperties.Cleanup.allowedTables 白名单里的一个字符串
--     （该类自带 information_schema 存在性校验，死条目会被静默过滤，故从未报错、也就从未被发现）。
--     在用的调度日志是 scheduled_task_log；旧调度族 sys_job/sys_scheduled_task 已在 V11.547.0 删除。
--     代码侧已移除该白名单条目。
--   · biz_party_address —— 无实体、无写入、无读取；唯一引用是 SystemRebuildService 的
--     delByParent（对恒空表是空操作）+ IGNORE_TENANT_TABLES 条目（已移除）。
--     它是「往来单位多地址」的设计占位，该功能从未实现（biz_party 只有单个 address 列，
--     前端也无任何地址簿页面）。将来要做就重新建表，成本很低。
--
-- ⚠️ 迁移中的 CREATE 来源（保证全新库回放一致：先被这些迁移建出、再被本迁移删掉）：
--    erp_finance_subject ← V6.8.0；sys_job_log ← V9.32.0；biz_party_address ← V9.14.0。
--    已核：这三张表在其中**只有 CREATE，无任何 INSERT/UPDATE/SELECT**，故 DROP 不影响回放。
DO $$
DECLARE
    t TEXT;
    n BIGINT;
    targets TEXT[] := ARRAY['erp_finance_subject', 'sys_job_log', 'biz_party_address'];
    skipped TEXT[] := ARRAY[]::TEXT[];
BEGIN
    FOREACH t IN ARRAY targets LOOP
        IF to_regclass('public.' || t) IS NULL THEN CONTINUE; END IF;
        EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
        IF n > 0 THEN
            -- 沿用 V11.547.0 的取舍：非空只跳过**不 RAISE** ——
            -- 迁移里 RAISE 会让 Flyway 失败 ⇒ 整个应用起不来，为一张表把全站拖下水不划算。
            RAISE WARNING '占位表 % 意外有 % 行数据，按「非空不删」跳过（请人工核对）', t, n;
            skipped := array_append(skipped, t || '(' || n || ')');
            CONTINUE;
        END IF;
        EXECUTE format('DROP TABLE IF EXISTS %I CASCADE', t);
    END LOOP;
    RAISE NOTICE '占位表清理：跳过 % 张 %', COALESCE(array_length(skipped, 1), 0), COALESCE(skipped::TEXT, '{}');
END $$;

-- ══════════════════════════════════════════════════════════════════
-- 三、迁移日志
-- ══════════════════════════════════════════════════════════════════
-- ⚠️ `biz_migration_log` 本身**必须保留**（本方案的唯一"不能删"）：
--    8 份历史迁移里有 `INSERT INTO biz_migration_log`，DROP 它会让**全新环境**回放迁移时
--    `relation does not exist` ⇒ 迁移失败 ⇒ 应用起不来；且那些迁移多数已应用，
--    改其内容不会重跑（只会被 repair() 改写 checksum、validate 假装通过）。
--    详见 docs/遗留孤儿表清理方案-20260929.md §3。
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('sys_role_backup_20260927 / sys_user_role_backup_20260927 / sys_role_permission_backup_20260927',
     '(DROP 手工备份表，已导出 CSV)', 0, 'SUCCESS', NOW()),
    ('finance_ledger_backup_20260926', '(DROP 手工备份表，已导出 CSV)', 0, 'SUCCESS', NOW()),
    ('erp_finance_subject / sys_job_log / biz_party_address', '(DROP 占位表)', 0, 'SUCCESS', NOW());
