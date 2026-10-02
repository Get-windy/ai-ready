-- ============================================================
-- 指标数据「去伪造 + 口径可追溯」（第二批整改指令 T1）
--
-- ## 一、为什么要删数据（实测证据，2026-10-02）
--
-- `erp_business_metric` 有 3,058,354 行 / 35 个 metric_code（2026-06-16 ~ 2026-10-02）。
-- 逐点比对后发现：**2026-10-02 之前的采集值全部与业务表对不上**，是随机数时代的产物：
--
--   · `order_today_count` 在 2026-10-01 00:00~00:05 取值为 125 / 147 / 171 / 122 / 143 / 168，
--     而当日 `erp_sale_order`（tenant=1）实际订单数 = **0**；
--   · `inventory_total_value` 在 2026-10-01 10:00 → 10:01 由 577421 跳到 510973；
--   · `inventory_sku_count` 同一分钟内 307 → 332 —— 而底层 `erp_stock` 是**静态表**，
--     一分钟内不可能变 25 个 SKU；
--   · 对照：2026-10-02 00:19 之后的取值**稳定且可复现** ——
--     `inventory_sku_count` 恒为 4，与 `SELECT COUNT(DISTINCT product_id) FROM erp_stock
--      WHERE deleted=0 AND tenant_id=1` = 4 一致；`order_today_count` 恒为 0，与当日订单 0 一致。
--
-- ⇒ 分界取 **2026-10-02 00:00:00**（早于此的整段删除）。
--   删除前已出 CSV 快照留档（不入库）：`tools/backups/erp_business_metric-snapshot-20261002.csv.gz`，
--   并另有全库迁移前备份 `tools/backups/devdb_premigrate_20261002_130923.dump`。
--
-- ## 二、"不可重建"的显式声明（不伪造）
--
--   2026-06-16 ~ 2026-10-01 这一段**不重建**：
--   · 流量类指标（order/sales/purchase/finance 按 create_time 聚合）理论上可回算，
--     但本表是**分钟级快照**语义，回算只能给"当日累计"粒度，与原语义不一致；
--   · 快照类指标（inventory_*）**根本无法重建** —— `erp_stock` 只保存当前数量，
--     历史上某一分钟的库存量在库里不存在任何副本。任何"回填"都只能靠猜。
--   ⇒ 按口径"不许伪造精确值"，该段显式记为**不可重建**，留空由后续采集自然累积。
--
-- ## 三、删除"为不存在功能服务"的列（T1.1-2）
--
--   `target_value` / `completion_rate` / `chain_ratio` / `year_ratio` 属于「销售目标/达成率」体系，
--   而该体系**没有表、没有入口**（`SaleAnalysisReportServiceImpl:45` 自述）。
--   实测：全仓 `getTargetValue/getCompletionRate/setTargetValue/setCompletionRate` 零命中，
--   采集器 `createMetric()` 从不写这四列 ⇒ 纯死列。本迁移删除。
--   （同步删除：`sales_target_completion` 的行 —— 该指标无任何数据来源。）
--
-- ## 四、口径可追溯（T1.1-3）
--
--   新增三列，让"哪些行是旧口径"可被识别（口径将来必然会变，有标记才不用重建全表）：
--     · `source`       —— 来源表/公式标识（如 `erp_stock.quantity*unit_price`）
--     · `calc_version` —— 口径版本号
--     · `calc_batch`   —— 重算批次
--
-- 幂等：ADD/DROP COLUMN IF NOT EXISTS、DELETE 带条件，重复执行无副作用。
-- ============================================================

-- ① 口径可追溯标记
ALTER TABLE erp_business_metric ADD COLUMN IF NOT EXISTS source       VARCHAR(128);
ALTER TABLE erp_business_metric ADD COLUMN IF NOT EXISTS calc_version VARCHAR(32);
ALTER TABLE erp_business_metric ADD COLUMN IF NOT EXISTS calc_batch   VARCHAR(64);

COMMENT ON COLUMN erp_business_metric.source       IS '指标来源（表/公式标识），口径可追溯用';
COMMENT ON COLUMN erp_business_metric.calc_version IS '口径版本号，口径变更时递增，用于识别旧口径行';
COMMENT ON COLUMN erp_business_metric.calc_batch   IS '重算批次标识，便于按批回滚/比对';

-- ② 删除伪造时代（2026-10-02 之前）的全部行；删除清单落 biz_migration_log
DO $$
DECLARE
    v_fake INTEGER;
    v_tgt  INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_fake FROM erp_business_metric WHERE stat_time < TIMESTAMP '2026-10-02 00:00:00';
    SELECT COUNT(*) INTO v_tgt  FROM erp_business_metric WHERE metric_code = 'sales_target_completion';

    IF v_fake > 0 OR v_tgt > 0 THEN
        INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
        VALUES ('erp_business_metric（随机数时代数据）',
                '(DELETE 伪造行)',
                v_fake,
                'SUCCESS',
                format('删除 %s 行 2026-10-02 之前的伪造指标行 + %s 行无来源的 sales_target_completion；'
                       '判据=采集值与业务表对不上（order_today_count=150 而当日订单 0；库存额/分钟抖动）；'
                       '快照留档 tools/backups/erp_business_metric-snapshot-20261002.csv.gz',
                       v_fake, v_tgt),
                NOW());
    END IF;

    DELETE FROM erp_business_metric WHERE stat_time < TIMESTAMP '2026-10-02 00:00:00';
    DELETE FROM erp_business_metric WHERE metric_code = 'sales_target_completion';

    RAISE NOTICE 'V11.593.0：已删除伪造指标行 % 行、sales_target_completion % 行', v_fake, v_tgt;
END $$;

-- ③ 给留存下来的真实行补齐口径标记（这些行由修复后的采集器产生，口径版本记为 v1）
UPDATE erp_business_metric
   SET source       = COALESCE(source, 'MetricCollector'),
       calc_version = COALESCE(calc_version, 'v1'),
       calc_batch   = COALESCE(calc_batch, 'post-purge-20261002')
 WHERE source IS NULL OR calc_version IS NULL OR calc_batch IS NULL;

-- ④ 删除为不存在功能服务（销售目标/达成率）的死列
ALTER TABLE erp_business_metric DROP COLUMN IF EXISTS target_value;
ALTER TABLE erp_business_metric DROP COLUMN IF EXISTS completion_rate;
ALTER TABLE erp_business_metric DROP COLUMN IF EXISTS chain_ratio;
ALTER TABLE erp_business_metric DROP COLUMN IF EXISTS year_ratio;

-- ============================================================
-- ⑤ 自检：只断言不变量
-- ============================================================
DO $$
DECLARE
    v_fake     INTEGER;
    v_target   INTEGER;
    v_cols     INTEGER;
    v_missing  INTEGER;
BEGIN
    -- 不变量 1：不再存在 2026-10-02 之前的行
    SELECT COUNT(*) INTO v_fake FROM erp_business_metric WHERE stat_time < TIMESTAMP '2026-10-02 00:00:00';
    IF v_fake > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 行伪造时代的指标数据', v_fake;
    END IF;

    -- 不变量 2：sales_target_completion 已清空
    SELECT COUNT(*) INTO v_target FROM erp_business_metric WHERE metric_code = 'sales_target_completion';
    IF v_target > 0 THEN
        RAISE EXCEPTION '自检失败：sales_target_completion 仍有 % 行', v_target;
    END IF;

    -- 不变量 3：四个死列已删除
    SELECT COUNT(*) INTO v_cols FROM information_schema.columns
     WHERE table_name = 'erp_business_metric'
       AND column_name IN ('target_value', 'completion_rate', 'chain_ratio', 'year_ratio');
    IF v_cols > 0 THEN
        RAISE EXCEPTION '自检失败：死列仍存在 % 个（target_value/completion_rate/chain_ratio/year_ratio）', v_cols;
    END IF;

    -- 不变量 4：三个口径标记列已建立
    SELECT COUNT(*) INTO v_missing FROM information_schema.columns
     WHERE table_name = 'erp_business_metric'
       AND column_name IN ('source', 'calc_version', 'calc_batch');
    IF v_missing <> 3 THEN
        RAISE EXCEPTION '自检失败：口径标记列只建立了 % 个（期望 3）', v_missing;
    END IF;

    -- 不变量 5：留存行不得有口径标记为空
    SELECT COUNT(*) INTO v_fake FROM erp_business_metric
     WHERE source IS NULL OR calc_version IS NULL OR calc_batch IS NULL;
    IF v_fake > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 行缺少口径标记', v_fake;
    END IF;

    RAISE NOTICE 'V11.593.0 自检通过：伪造行已清空，死列已删，留存 % 行均有口径标记',
        (SELECT COUNT(*) FROM erp_business_metric);
END $$;
