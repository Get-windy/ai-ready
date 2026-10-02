-- ============================================================
-- 删除死列 reserved_quantity（T4 清剿 #3）
--
-- ## 为什么必须做（代码形态证据）
--
-- `batch_number.reserved_quantity`（V9.12.0:493 建列）与
-- `batch_snapshot_cache.reserved_quantity`（V9.34.0:68 建列）是「字段在、逻辑无」的典型：
--
--   1. **唯一读点**：`BatchNumberMapper#selectStockSummary` 里的
--      `SUM(reserved_quantity) AS reserved_quantity`（自定义聚合 SQL）；
--   2. **写入方：全仓不存在**。`BatchNumber.reservedQuantity` /
--      `CreateBatchRequest.reservedQuantity` 只是字段声明，没有任何 setter 调用、
--      没有 INSERT/UPDATE 写入路径，DB 里恒为建列默认值 0 / NULL；
--   3. **消费方：无**。聚合结果映射回 `BatchNumber.reservedQuantity`，全仓无业务读取。
--
-- 该字段本意是「批次级预留 / ATP（可用量 = 数量 − 预留）」，但该功能从未立项：
-- 无出库预占、无取消释放、无可用量口径改造。按《整改指令-第二批-开发阶段口径-20261002》
-- 「开发阶段不允许字段在、逻辑无」，本批按**删除**执行；将来真做 ATP 时按新语义重新加列。
--
-- ⚠️ 订正：`erp_stock` / `wms_inventory` **本来就没有** reserved_quantity 列，
--    本迁移不涉及这两张表（指令原文有误，已实测核对）。
--
-- ## 回滚方式
--
-- 本迁移为纯删列，被删列从未写入过业务数据（恒为建列默认值），回滚只补结构不补数据：
--   ALTER TABLE batch_number        ADD COLUMN IF NOT EXISTS reserved_quantity DECIMAL(18,4) DEFAULT 0;
--   ALTER TABLE batch_snapshot_cache ADD COLUMN IF NOT EXISTS reserved_quantity NUMERIC(18,4)  DEFAULT 0;
-- 并同步恢复 `BatchNumber.reservedQuantity`、`CreateBatchRequest.reservedQuantity` 字段
-- 与 `BatchNumberMapper#selectStockSummary` 的聚合列。
--
-- 幂等：DROP COLUMN IF EXISTS，重复执行无副作用。
-- ============================================================

-- ① 体检：报告目标列当前是否存在（NOTICE，不中断；列不存在说明已清理过）
DO $$
DECLARE
    bn_exists  INTEGER;
    bsc_exists INTEGER;
    bn_cnt     BIGINT;
    bsc_cnt    BIGINT;
BEGIN
    SELECT COUNT(*) INTO bn_exists
      FROM information_schema.columns
     WHERE table_name = 'batch_number' AND column_name = 'reserved_quantity';

    SELECT COUNT(*) INTO bsc_exists
      FROM information_schema.columns
     WHERE table_name = 'batch_snapshot_cache' AND column_name = 'reserved_quantity';

    IF bn_exists > 0 AND to_regclass('batch_number') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM batch_number' INTO bn_cnt;
        RAISE NOTICE '体检：batch_number.reserved_quantity 存在，batch_number 现有 % 行', bn_cnt;
    ELSE
        RAISE NOTICE '体检：batch_number.reserved_quantity 不存在（已清理或未建），跳过';
    END IF;

    IF bsc_exists > 0 AND to_regclass('batch_snapshot_cache') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM batch_snapshot_cache' INTO bsc_cnt;
        RAISE NOTICE '体检：batch_snapshot_cache.reserved_quantity 存在，表现有 % 行', bsc_cnt;
    ELSE
        RAISE NOTICE '体检：batch_snapshot_cache.reserved_quantity 不存在（已清理或未建），跳过';
    END IF;
END $$;

-- ② 改：删除两处死列
-- ⚠️ `ALTER TABLE IF EXISTS` 不可省：`DROP COLUMN IF EXISTS` 只保护**列**不存在，
--    不保护**表**不存在 —— 实测 devdb 上 `batch_snapshot_cache` 表本身就没有
--    （V9.34.0 建的备份表后来被清理掉了），少了 `IF EXISTS` 会报
--    `SQL State 42P01: 关系 "batch_snapshot_cache" 不存在` 并让整条迁移回滚。
ALTER TABLE IF EXISTS batch_number          DROP COLUMN IF EXISTS reserved_quantity;
ALTER TABLE IF EXISTS batch_snapshot_cache  DROP COLUMN IF EXISTS reserved_quantity;

-- ③ 自检：断言两列已不存在（只查 information_schema，不做行数快照）
DO $$
DECLARE
    remaining INTEGER;
BEGIN
    SELECT COUNT(*) INTO remaining
      FROM information_schema.columns
     WHERE column_name = 'reserved_quantity'
       AND table_name IN ('batch_number', 'batch_snapshot_cache');
    IF remaining > 0 THEN
        RAISE EXCEPTION 'reserved_quantity 死列清理失败：batch_number / batch_snapshot_cache 上仍有 % 列', remaining;
    END IF;

    RAISE NOTICE 'reserved_quantity 死列清理自检通过';
END $$;
