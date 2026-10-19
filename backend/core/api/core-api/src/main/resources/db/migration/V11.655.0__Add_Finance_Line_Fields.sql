-- ============================================================
-- V11.655.0: 财务域单据字段补全（对标 ql361 财务文档）
--
-- 口径说明：
--   1) 仅补「ql361 文档明确列出、现有实体/表确实没有」的字段；
--      部门/仓库/单位编号等主数据维度按联表展示处理，不重复落列。
--   2) 新增列一律可空（无 NOT NULL），并带 COMMENT。
--   3) 收款期限仅在收款单明细行落列：付款单明细已有 payment_term，
--      收/付两侧保持对称；其余主数据仍联表取。
-- ============================================================

-- ── 收款单主表：摘要 / 附件 / 打印次数 ──
ALTER TABLE erp_receipt ADD COLUMN IF NOT EXISTS summary VARCHAR(500);
COMMENT ON COLUMN erp_receipt.summary IS '摘要';
ALTER TABLE erp_receipt ADD COLUMN IF NOT EXISTS attachment VARCHAR(1000);
COMMENT ON COLUMN erp_receipt.attachment IS '附件';
ALTER TABLE erp_receipt ADD COLUMN IF NOT EXISTS print_count INTEGER DEFAULT 0;
COMMENT ON COLUMN erp_receipt.print_count IS '打印次数';

-- ── 收款单明细：收款期限（ql361 可配置列） ──
ALTER TABLE erp_receipt_item ADD COLUMN IF NOT EXISTS receipt_term VARCHAR(100);
COMMENT ON COLUMN erp_receipt_item.receipt_term IS '收款期限';

-- ── 付款单主表：摘要 / 附件 / 打印次数 ──
ALTER TABLE erp_payment ADD COLUMN IF NOT EXISTS summary VARCHAR(500);
COMMENT ON COLUMN erp_payment.summary IS '摘要';
ALTER TABLE erp_payment ADD COLUMN IF NOT EXISTS attachment VARCHAR(1000);
COMMENT ON COLUMN erp_payment.attachment IS '附件';
ALTER TABLE erp_payment ADD COLUMN IF NOT EXISTS print_count INTEGER DEFAULT 0;
COMMENT ON COLUMN erp_payment.print_count IS '打印次数';

-- ── 预收款单主表：附件（摘要/打印次数 V11.80.0 已有） ──
ALTER TABLE erp_pre_receipt ADD COLUMN IF NOT EXISTS attachment VARCHAR(1000);
COMMENT ON COLUMN erp_pre_receipt.attachment IS '附件';

-- ── 费用单主表：附件（ql361 标题行有附件入口） ──
ALTER TABLE erp_expense_doc ADD COLUMN IF NOT EXISTS attachment VARCHAR(1000);
COMMENT ON COLUMN erp_expense_doc.attachment IS '附件';
