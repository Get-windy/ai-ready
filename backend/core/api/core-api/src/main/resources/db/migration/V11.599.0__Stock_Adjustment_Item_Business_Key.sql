-- ============================================================
-- 库存调整单明细：唯一键改为**业务键**（裁决书 §1.1）
--
-- ## 为什么改
--
-- V11.597.0 的明细唯一键是 `(tenant_id, adjustment_id, product_id)` —— 它把幂等
-- **绑死在"先建单"这个动作上**，挡不住三种情形：
--   ① 建单成功但明细批量插入部分失败后重试；
--   ② 单据被软删后重建（新单 id 不同 ⇒ 旧明细不冲突 ⇒ 重复入账）；
--   ③ 误建第二张同批次单。
--
-- 改为**业务键** `(tenant_id, source_batch, warehouse_id, product_id) WHERE deleted=0`：
--   · 与本仓既有口径一致（`erp_stock` tenant+product+warehouse、`payment_record`
--     tenant+channel+trade_no、`erp_product` tenant+code，都是"业务键 + WHERE deleted=0"）；
--   · 三种情形全挡。
-- `(adjustment_id, product_id)` 降级为**普通索引**（同单内查重仍由业务键覆盖）。
--
-- ## 附带
--
-- 明细表补两列 `source_batch` / `warehouse_id`（业务键的组成部分；由父单冗余下来，
-- 这样明细自身就能独立判幂等，不依赖父单是否还在）。存量行按父单回填。
--
-- 幂等：ADD COLUMN IF NOT EXISTS + DROP/CREATE INDEX IF NOT EXISTS + 条件回填。
-- 回滚：删两列、把唯一键改回 `(tenant_id, adjustment_id, product_id)`。
-- ============================================================

-- ① 体检
DO $$
DECLARE
    v_rows  BIGINT;
    v_null  BIGINT;
BEGIN
    SELECT COUNT(*) INTO v_rows FROM erp_stock_adjustment_item WHERE deleted = 0;
    RAISE NOTICE '体检：erp_stock_adjustment_item 在世行=%', v_rows;
    SELECT COUNT(*) INTO v_null
      FROM erp_stock_adjustment_item i
      LEFT JOIN erp_stock_adjustment d ON d.id = i.adjustment_id
     WHERE i.deleted = 0 AND d.id IS NULL;
    IF v_null > 0 THEN
        RAISE NOTICE '体检：有 % 条明细找不到父单（回填时会被跳过）', v_null;
    END IF;
END $$;

-- ② 补两列（业务键的组成部分）
ALTER TABLE erp_stock_adjustment_item ADD COLUMN IF NOT EXISTS source_batch VARCHAR(64);
ALTER TABLE erp_stock_adjustment_item ADD COLUMN IF NOT EXISTS warehouse_id BIGINT;

-- ③ 存量行按父单回填
UPDATE erp_stock_adjustment_item i
   SET source_batch = COALESCE(i.source_batch, d.source_batch),
       warehouse_id = COALESCE(i.warehouse_id, d.warehouse_id)
  FROM erp_stock_adjustment d
 WHERE d.id = i.adjustment_id
   AND (i.source_batch IS NULL OR i.warehouse_id IS NULL);

-- ③' 业务键列必须 NOT NULL：唯一索引里 NULL 互不相等，允许空值等于索引失效
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM erp_stock_adjustment_item
                    WHERE source_batch IS NULL OR warehouse_id IS NULL) THEN
        ALTER TABLE erp_stock_adjustment_item ALTER COLUMN source_batch SET NOT NULL;
        ALTER TABLE erp_stock_adjustment_item ALTER COLUMN warehouse_id SET NOT NULL;
    ELSE
        RAISE EXCEPTION '回填后仍有明细缺 source_batch/warehouse_id，不能加 NOT NULL（先人工核对）';
    END IF;
END $$;

-- ④ 换唯一键：业务键（部分唯一索引，与 erp_stock 等同款写法）
DROP INDEX IF EXISTS uk_stock_adj_item_tenant_doc_product;
CREATE UNIQUE INDEX IF NOT EXISTS uk_stock_adj_item_biz_key
    ON erp_stock_adjustment_item (tenant_id, source_batch, warehouse_id, product_id)
    WHERE deleted = 0;

-- ⑤ 原唯一键降级为普通索引（同单内查重/查询用）
CREATE INDEX IF NOT EXISTS idx_stock_adj_item_doc_product
    ON erp_stock_adjustment_item (adjustment_id, product_id);

-- ⑥ 变更留痕
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT 'erp_stock_adjustment_item（唯一键改业务键）', '(ALTER + INDEX)', 1, 'SUCCESS',
       '按裁决书 §1.1：明细幂等从 (tenant, adjustment_id, product) 改为业务键 '
       '(tenant, source_batch, warehouse_id, product) WHERE deleted=0，'
       '以挡住"建单后部分失败重试/单据软删后重建/误建第二张同批次单"三种情形；'
       '原键降级为普通索引。明细补 source_batch/warehouse_id 两列（自父单冗余）',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = 'erp_stock_adjustment_item（唯一键改业务键）'
       AND target_table = '(ALTER + INDEX)'
);

-- ⑦ 自检：只断言不变量
DO $$
DECLARE
    v_biz   INTEGER;
    v_old   INTEGER;
    v_cols  INTEGER;
    v_null  BIGINT;
BEGIN
    -- 不变量 1：业务键唯一索引在位
    SELECT COUNT(*) INTO v_biz FROM pg_indexes
     WHERE schemaname = 'public' AND indexname = 'uk_stock_adj_item_biz_key'
       AND indexdef LIKE '%WHERE (deleted = 0)%';
    IF v_biz <> 1 THEN
        RAISE EXCEPTION '自检失败：业务键唯一索引 uk_stock_adj_item_biz_key 未按 deleted=0 部分索引建立';
    END IF;

    -- 不变量 2：旧唯一索引已降级（同名唯一索引不应再存在）
    SELECT COUNT(*) INTO v_old FROM pg_indexes
     WHERE schemaname = 'public' AND indexname = 'uk_stock_adj_item_tenant_doc_product';
    IF v_old > 0 THEN
        RAISE EXCEPTION '自检失败：旧唯一索引 uk_stock_adj_item_tenant_doc_product 仍存在';
    END IF;

    -- 不变量 3：两列已建
    SELECT COUNT(*) INTO v_cols FROM information_schema.columns
     WHERE table_name = 'erp_stock_adjustment_item'
       AND column_name IN ('source_batch', 'warehouse_id');
    IF v_cols <> 2 THEN
        RAISE EXCEPTION '自检失败：业务键列只建了 % 个（期望 2）', v_cols;
    END IF;

    -- 不变量 4：在世明细不得缺业务键（否则唯一索引等于失效）
    SELECT COUNT(*) INTO v_null FROM erp_stock_adjustment_item
     WHERE deleted = 0 AND (source_batch IS NULL OR warehouse_id IS NULL);
    IF v_null > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 条在世明细缺 source_batch/warehouse_id', v_null;
    END IF;

    RAISE NOTICE 'V11.599.0 自检通过：明细唯一键已改为业务键 (tenant, source_batch, warehouse, product)';
END $$;
