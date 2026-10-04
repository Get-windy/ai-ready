-- ============================================================
-- 销售出库单「库存过账标记」（2026-10-04）
-- 依据：docs/库存扣减点裁决书-20261004.md §六-1
--
-- ## 一、为什么需要
--
-- 出库过账（postOutbound）有两个触发源：
--   ① ERP 端手工发货 `SaleOutboundServiceImpl.ship()`；
--   ② WMS 回写 `confirmFromWms()`（进程内事件触发，见裁决书 §四-裁决1）。
-- 客户可能两处都操作（先 ERP 打包发货、再 WMS 确认，或反过来）⇒ 没有幂等标记就会**各扣一次 erp_stock**。
-- 原 `updateStock` 里的 `boolean anyPosted` 只判"有没有可过账明细"，**不判是否已过账** —— 这就是重复扣的真正入口。
-- 本列即该幂等判据。
--
-- 幂等：ADD COLUMN IF NOT EXISTS，重复执行无副作用。
-- 回滚：确认无代码引用后再 DROP COLUMN。
-- ============================================================

ALTER TABLE erp_sale_outbound
    ADD COLUMN IF NOT EXISTS stock_posted      INTEGER NOT NULL DEFAULT 0;
ALTER TABLE erp_sale_outbound
    ADD COLUMN IF NOT EXISTS stock_posted_time TIMESTAMP;

COMMENT ON COLUMN erp_sale_outbound.stock_posted IS
    '库存是否已过账：0=未过账 1=已过账（ship 与 confirmFromWms 共用的幂等判据，防重复扣 erp_stock）';
COMMENT ON COLUMN erp_sale_outbound.stock_posted_time IS
    '库存过账时间';

-- ── 自检：断言不变量（只断言本迁移建的列都在）──────────────────────
DO $$
DECLARE
    v_col INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'erp_sale_outbound'
       AND column_name IN ('stock_posted', 'stock_posted_time');
    IF v_col <> 2 THEN
        RAISE EXCEPTION 'V11.610.0 自检失败：erp_sale_outbound 缺 stock_posted/stock_posted_time（count=%）', v_col;
    END IF;
END $$;

-- ── 变更清单落 biz_migration_log ───────────────────────────────────
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '销售出库库存过账标记',
       '(erp_sale_outbound.stock_posted / stock_posted_time)',
       16,
       'SUCCESS',
       '新增 stock_posted/stock_posted_time，作为 postOutbound 的幂等判据：'
       'ship()（ERP 手工发货）与 confirmFromWms()（WMS 回写）两个触发源共用，'
       '消除"同一出库单两处各扣一次 erp_stock"的入口。判据=docs/库存扣减点裁决书-20261004.md §六-1。',
       NOW()
WHERE NOT EXISTS (SELECT 1 FROM biz_migration_log
                   WHERE source_table = '销售出库库存过账标记'
                     AND target_table = '(erp_sale_outbound.stock_posted / stock_posted_time)');
