-- =====================================================================
-- V11.730.0  外链同步：红冲单唯一键补齐（全部业务主表）
--
-- 背景（2026-12-03 同步日志）：
--   ql361 的红冲单与原单**共用单据号**，但部分业务表仍保留
--   `(tenant_id, 单据号)` 的旧唯一索引。同步按 `(单据号, source_id)` 判重，
--   原单先落库后，红冲单再 INSERT 就撞旧唯一索引：
--
--     UniqueViolationError: 重复键违反唯一约束 "uk_erp_sale_outbound_tenant_no"
--     UniqueViolationError: 重复键违反唯一约束 "uk_cash_transfer_docno"
--     UniqueViolationError: 重复键违反唯一约束 "uk_expense_doc_docno"
--
--   结果是**业务表只剩红冲单、原单丢失**（601/901/903 实测各若干张）。
--   V11.640.0 只处理了 erp_purchase_inbound / erp_stock_transfer 两张表，
--   其余带旧唯一索引的表仍有同样的缺口。
--
-- 修法：
--   唯一键改为 `(tenant_id, 单据号, COALESCE(source_id, 0))`：
--     · 红冲单与原单 source_id 不同 ⇒ 两张都能落库，仍幂等；
--     · 本系统手工录的单 source_id 为 NULL ⇒ 统一折成 0，仍按单据号唯一。
--   旧索引先保留、新索引建成后再删，避免迁移窗口内失去唯一性。
-- =====================================================================

-- 1) 销售出库单
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_outbound_no_tenant_src
    ON erp_sale_outbound (tenant_id, outbound_no, COALESCE(source_id, 0))
    WHERE deleted = 0 AND outbound_no IS NOT NULL;
DROP INDEX IF EXISTS uk_erp_sale_outbound_tenant_no;

-- 2) 提现/存现/转款单
CREATE UNIQUE INDEX IF NOT EXISTS uk_cash_transfer_docno_src
    ON erp_cash_transfer (tenant_id, doc_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_cash_transfer_docno;

-- 3) 费用单
CREATE UNIQUE INDEX IF NOT EXISTS uk_expense_doc_docno_src
    ON erp_expense_doc (tenant_id, doc_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_expense_doc_docno;

-- 4) 采购订单
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_purchase_order_no_tenant_src
    ON erp_purchase_order (tenant_id, order_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_erp_purchase_order_no_tenant;

-- 5) 采购退货单
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_purchase_return_no_tenant_src
    ON erp_purchase_return (tenant_id, return_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_erp_purchase_return_no_tenant;

-- 6) 销售换货单
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_exchange_tenant_no_src
    ON erp_sale_exchange (tenant_id, exchange_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_erp_sale_exchange_tenant_no;

-- 7) 销售退货申请单
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_return_no_src
    ON erp_sale_return (tenant_id, return_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_erp_sale_return_no;

-- 8) 预订货单（旧索引由 DatabaseInitializer 创建，那边同步改成新名字/新列）
CREATE UNIQUE INDEX IF NOT EXISTS uk_pre_order_no_src
    ON erp_sale_pre_order (tenant_id, order_no, COALESCE(source_id, 0))
    WHERE deleted = 0;
DROP INDEX IF EXISTS uk_pre_order_no;
