-- ============================================================
-- 指标值存储双表收敛为一张（第三批整改指令 T1 / 拍板 D3）
--
-- ## 一、问题：同一个指标有两份"值"
--
--   · `erp_metric_data`（JPA，`MetricData`/`MetricDataRepository`/`MetricsCalculationServiceImpl`）
--     —— **没有 `tenant_id`、没有来源标记**；
--   · `erp_business_metric`（MyBatis-Plus，`erp.monitor.MetricCollectorServiceImpl`）
--     —— 有 `tenant_id` + `source/calc_version/calc_batch`（V11.593.0 加的 provenance）。
--
--   两套各有一个写入方（`MetricsScheduler` 每 5 秒 / `MetricCollectorConfig` 每 60 秒）
--   与一个读取方，同一个看板数字来自哪张表取决于走哪条路径 ⇒ **双事实源**。
--
-- ## 二、为什么 `erp_metric_data` 必须整表废弃（实测，2026-10-02）
--
--   · 行数 **17,187,700**、`pg_total_relation_size` = **3,562 MB**；
--   · 15 个 `metric_code`，**每个恰好 1,145,813 行** —— 分钟级 795 天的量级，
--     而本库业务数据最早 2026-07、`erp_stock` 2026-09-28 才建 ⇒ 几乎必为合成/回填数据；
--   · 表结构**无 `tenant_id`** ⇒ 多租户指标跨租户混装；
--   · `erp_metric_aggregation`（配套的聚合缓存表）**0 行**，且 `MetricAggregationRepository`
--     只被 `MetricsServiceImpl` 的历史分支引用（该分支在当前数据下恒空）。
--
-- ## 三、处置：唯一值存储 = `erp_business_metric`
--
--   代码侧同步（见本次提交）：
--     · `MetricsServiceImpl` 的**所有取值**改读 `erp_business_metric`（显式 tenant_id + deleted=0）；
--     · 手动刷新 `/api/erp/metrics/refresh` 改为委托**唯一写入口**
--       `MetricCollectorService.batchCollectAndSave`，本类不再自己写指标；
--     · 删除 `MetricData` / `MetricAggregation` / 两个 Repository /
--       `MetricsCalculationService(+Impl)` / `MetricsScheduler`（5 秒写第二张表的调度器）。
--   `erp_metric_def` **保留**：它是**指标定义/阈值**表（`MetricsAlertServiceImpl` 的阈值告警要
--   `threshold_*` 列），不是值存储。⚠️ 该表当前 0 行 ⇒ 阈值告警实际不触发，属待办（另立任务）。
--
-- 回滚：结构可重建（见 `V9.33.0__Fill_JPA_Missing_Tables.sql:105` 的建表语句），
--       **数据依赖全库备份** `tools/backups/devdb_premigrate_20261002_130923.dump`（含该表 1718 万行）。
--       注意：不重建也不影响任何在用功能（代码已不再引用）。
--
-- 幂等：`DROP TABLE IF EXISTS`，重复执行无副作用。
-- ============================================================

-- ① 体检：报告两表当前规模与依赖（NOTICE，不中断）
DO $$
DECLARE
    v_rows BIGINT;
    v_size TEXT;
    v_codes INTEGER;
    v_deps INTEGER;
BEGIN
    IF to_regclass('erp_metric_data') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM erp_metric_data' INTO v_rows;
        SELECT pg_size_pretty(pg_total_relation_size('erp_metric_data')) INTO v_size;
        EXECUTE 'SELECT COUNT(DISTINCT metric_code) FROM erp_metric_data' INTO v_codes;
        RAISE NOTICE '体检：erp_metric_data 行数=%，总大小=%，metric_code 数=%', v_rows, v_size, v_codes;
    ELSE
        RAISE NOTICE '体检：erp_metric_data 不存在（已删或全新库），幂等跳过';
    END IF;

    IF to_regclass('erp_metric_aggregation') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM erp_metric_aggregation' INTO v_rows;
        RAISE NOTICE '体检：erp_metric_aggregation 行数=%（预期 0）', v_rows;
    ELSE
        RAISE NOTICE '体检：erp_metric_aggregation 不存在，幂等跳过';
    END IF;

    -- 前置检查：确认没有别的东西（外键/视图）依赖这两张表；有则本迁移会失败并要求人工介入
    SELECT COUNT(*) INTO v_deps
      FROM pg_constraint c
      JOIN pg_class t ON t.oid = c.conrelid
     WHERE t.relname IN ('erp_metric_data', 'erp_metric_aggregation')
       AND c.contype = 'f';
    RAISE NOTICE '体检：指向这两张表的外键数=%（预期 0）', v_deps;
END $$;

-- ② 改：删除第二值存储与未使用的聚合缓存表（不用 CASCADE —— 有依赖就让它报错）
DROP TABLE IF EXISTS erp_metric_data;
DROP TABLE IF EXISTS erp_metric_aggregation;

-- ③ 删除清单落 biz_migration_log
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT 'erp_metric_data / erp_metric_aggregation（第二指标值存储）',
       '(DROP TABLE)',
       2,
       'SUCCESS',
       'T1/D3 收敛：删除无 tenant_id 的第二值存储 erp_metric_data（1718 万行 / 3.56GB / 15 码各 1,145,813 行 ≈ 合成数据）'
       '与 0 行的 erp_metric_aggregation；唯一值存储改为 erp_business_metric（有 tenant_id + provenance）。'
       '代码侧删除 MetricData/MetricAggregation/两个 Repository/MetricsCalculationService(+Impl)/MetricsScheduler；'
       '回滚数据依赖全库备份 tools/backups/devdb_premigrate_20261002_130923.dump',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = 'erp_metric_data / erp_metric_aggregation（第二指标值存储）'
       AND target_table = '(DROP TABLE)'
);

-- ============================================================
-- ④ 自检：只断言不变量
-- ============================================================
DO $$
DECLARE
    v_exists    INTEGER;
    v_bad       BIGINT;
BEGIN
    -- 不变量 1：两张被废弃的表已不存在
    IF to_regclass('erp_metric_data') IS NOT NULL THEN
        RAISE EXCEPTION '自检失败：erp_metric_data 仍存在';
    END IF;
    IF to_regclass('erp_metric_aggregation') IS NOT NULL THEN
        RAISE EXCEPTION '自检失败：erp_metric_aggregation 仍存在';
    END IF;

    -- 不变量 2：唯一值存储必须存在
    IF to_regclass('erp_business_metric') IS NULL THEN
        RAISE EXCEPTION '自检失败：唯一指标值存储 erp_business_metric 不存在';
    END IF;

    -- 不变量 3：唯一值存储里每一行都必须有 tenant_id 与来源标记
    --           （这正是被删那张表缺的两样，写成不变量防止新写入方再漏）
    SELECT COUNT(*) INTO v_bad
      FROM erp_business_metric
     WHERE deleted = 0
       AND (tenant_id IS NULL OR tenant_id = 0
            OR source IS NULL OR calc_version IS NULL OR calc_batch IS NULL);
    IF v_bad > 0 THEN
        RAISE EXCEPTION '自检失败：erp_business_metric 有 % 行缺少 tenant_id 或 provenance', v_bad;
    END IF;

    RAISE NOTICE 'V11.596.0 自检通过：第二值存储已删除，erp_business_metric 为唯一值存储且 % 行均有租户+来源',
        (SELECT COUNT(*) FROM erp_business_metric WHERE deleted = 0);
END $$;
