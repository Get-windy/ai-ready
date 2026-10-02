-- ============================================================
-- 打印 v1 整链退役 + 清掉「只写不读」的死表 biz_party_transaction
--
-- 取号说明：磁盘上 11.575/576/577 已被占用（576/577 为并行会话所加、库里尚未跑到），
--   故本文件**故意跳过 578/579** 取 11.580.0 —— 并发加迁移时挨着取号会撞
--   `Found more than one migration with version ...`（解析阶段拒启，见 V11.545/546 那次）。
--
-- ## 一、打印 v1 的 5 张表（整链退役的第 2 步）
-- 判定依据 `docs/decisions-20260930/DECISIONS-三项拍板建议.md` §3 + 本次独立复核：
--   · v1 与 v2 **完全隔离**：v2 只用 `SysPrintXxx`（实体/Mapper/MQ/调度器全属 v2），
--     全仓无跨模块引用（`grep 'printing.entity.|printing.service.'` 在 erp-printing 之外零命中）；
--   · 前端打印前缀是 `/v2/print`；唯一的 v1 前端引用是**孤儿组件** `PrintPreview.vue`（全仓无 import，已删）；
--   · 5 张表逐张 `count(*)` 实测 **0 行**；
--   · 不在 `DatabaseInitializer.safeCreateTable` / `DataFixController` / `SystemRebuildService` 里。
-- 同批删除的代码：4 Controller + 5 实体 + 5 Mapper + 4 对 Service/Impl + 8 个随之失去引用的
--   DTO/枚举（BatchPrintRequest/BatchPrintResult/PrinterStatusDTO/PrintLogDTO/PrintLogQueryRequest/
--   PrintStatisticsDTO/PrintTaskCreateRequest/TaskStatus）+ 2 个单测；
--   并同步改 `tools/verify-module-authz.cjs`（7 行 v1 断言）与
--   `tools/gen-module-permission-seed.py`（/api/v1/print/* 的 code_rules）。
--
-- ⚠️ **不在本表范围**：`set_print_config`（表名不属 erp_print_* 命名空间，容易被误圈）——
--   实测 2 行，被 v2 的 `DocumentPrintServiceImpl` 与 `support/PrintBehaviorApplier` 直接使用
--   ⇒ `PrintConfigController` + `SetPrintConfig` + `SetPrintConfigMapper` + `PrintConfigService` **必须保留**。
--
-- ## 二、biz_party_transaction（0 行 / 无实体 / 无写入 / 无读取）
-- 它此前**唯一**的引用是 `PartyMapper.hasTransactions` —— 而那是个恒返回 false 的死检查
-- （查的表没人写，"检查往来单位是否有交易记录"形同虚设）。
-- 本次已把 `hasTransactions` 改为直接查真实业务单据表（29 张表的 customer/supplier/partner_id 并集）
-- ⇒ 本表成为真孤儿，按本仓既定的删表三条前置（0 行 + 不在 safeCreateTable + 全仓零引用）清掉，
-- 并同步从 `MyBatisPlusConfig.IGNORE_TENANT_TABLES` 移除条目（否则留下指向已删表的死条目）。
-- 若将来要做「往来单位交易流水」台账，重建成本仅一条迁移。
--
-- ## 安全设计（沿用 V11.547.0 / V11.562.0）
-- 逐表先 `count(*)`，**非空只 WARNING 跳过、绝不 RAISE** ——
-- 迁移里 RAISE 会让 Flyway 失败 ⇒ 整个应用起不来；为一张意外非空的表把全站拖下水不划算。
-- 非空只跳过 + 日志足以让人发现并人工处置。
DO $$
DECLARE
    targets TEXT[] := ARRAY[
        -- 一、打印 v1（5 张）
        'erp_print_template', 'erp_print_task', 'erp_print_log',
        'erp_printer', 'erp_printer_group',
        -- 二、恒空且已无消费方的镜像表
        'biz_party_transaction'
    ];
    t TEXT;
    n BIGINT;
    dropped INT := 0;
    skipped TEXT[] := ARRAY[]::TEXT[];
BEGIN
    FOREACH t IN ARRAY targets LOOP
        IF to_regclass('public.' || t) IS NULL THEN
            CONTINUE;  -- 本就不存在（幂等重跑）
        END IF;

        EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
        IF n > 0 THEN
            RAISE WARNING '表 % 有 % 行数据，按「非空不删」跳过（请人工核对后再处置）', t, n;
            skipped := array_append(skipped, t || '(' || n || ')');
            CONTINUE;
        END IF;

        EXECUTE format('DROP TABLE IF EXISTS %I CASCADE', t);
        dropped := dropped + 1;
    END LOOP;

    RAISE NOTICE '打印 v1 + 死表清理完成：DROP % 张，跳过 % 张 %',
        dropped, COALESCE(array_length(skipped, 1), 0), COALESCE(skipped::TEXT, '{}');
END $$;

-- 迁移追溯（biz_migration_log 是「只写不读」但必须保留的审计日志，见 V11.562.0 的说明）
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('erp_print_*(5 张, v1 打印链)', '(DROP 退役)', 0, 'SUCCESS', NOW()),
    ('biz_party_transaction',        '(DROP 死表)', 0, 'SUCCESS', NOW());
