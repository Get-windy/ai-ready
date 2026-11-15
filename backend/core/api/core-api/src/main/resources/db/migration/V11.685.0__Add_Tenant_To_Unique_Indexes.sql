-- ============================================================
-- V11.685.0: 业务编码唯一索引补 tenant_id
--
-- 问题（2026-11-15 全量审计）：单列唯一索引让「编号/编码」在全库唯一，
-- A 租户占用的编号会让 B 租户无法使用 —— 而编号本身只在租户内有业务意义。
-- 实测 31 个索引命中该模式；本迁移统一重建为 (tenant_id, 原列)，保留原索引名
-- （代码里的 ON CONFLICT / 索引提示不需要改）与原部分索引谓词（WHERE deleted = 0）。
--
-- 刻意**不**改的索引（附理由，避免下次审计又被当成漏改）：
--   · agreement* / party：在 IGNORE_TENANT_TABLES 里，是跨租户共享/系统级表，
--     编码全局唯一正是期望语义；
--   · sys_user.uk_sys_user_username_active：用户名是登录入口的全局身份，跨租户必须唯一；
--   · sys_user.uk_super_admin：partial unique，用来保证「全平台只有一个超管」；
--   · sys_config / sys_tenant_package / sys_module：平台级字典，编码全局唯一；
--   · erp_sale_order_ext_info / partner_snapshot / points_journal / settlement：
--     唯一键是父单 id（FK 语义），父单 id 本身全局唯一，无需再叠租户；
--   · biz_party_supplier_ext.uk_bpse_party：唯一键是 party_id，party 是共享层主体。
--
-- 幂等：DROP INDEX IF EXISTS + CREATE UNIQUE INDEX。重复执行会重建同名索引。
-- ============================================================

-- ── 预算 / 费用 / 固定资产 ──
DROP INDEX IF EXISTS public.uk_annual_budget_no;
CREATE UNIQUE INDEX uk_annual_budget_no ON public.annual_budget (tenant_id, budget_no);

DROP INDEX IF EXISTS public.uk_budget_adjustment_no;
CREATE UNIQUE INDEX uk_budget_adjustment_no ON public.budget_adjustment (tenant_id, adjustment_no);

DROP INDEX IF EXISTS public.uk_budget_template_code;
CREATE UNIQUE INDEX uk_budget_template_code ON public.budget_template (tenant_id, template_code);

-- 这一个最初是建表时的 UNIQUE 约束，不是裸索引：DROP INDEX 会被依赖拦住，
-- 必须先删约束（删约束会连带删掉同名索引）。
ALTER TABLE public.expense_application DROP CONSTRAINT IF EXISTS uk_expense_application_code;
DROP INDEX IF EXISTS public.uk_expense_application_code;
CREATE UNIQUE INDEX uk_expense_application_code ON public.expense_application (tenant_id, application_code);

DROP INDEX IF EXISTS public.idx_fixed_asset_code;
CREATE UNIQUE INDEX idx_fixed_asset_code ON public.fixed_asset (tenant_id, asset_code);

DROP INDEX IF EXISTS public.uk_fixed_asset_purchase_no;
CREATE UNIQUE INDEX uk_fixed_asset_purchase_no ON public.fixed_asset_purchase (tenant_id, purchase_no);

-- ── CRM ──
DROP INDEX IF EXISTS public.uk_crm_contract_no;
CREATE UNIQUE INDEX uk_crm_contract_no ON public.crm_contract (tenant_id, contract_no) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_contract_change_no;
CREATE UNIQUE INDEX uk_crm_contract_change_no ON public.crm_contract_change (tenant_id, change_no) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_customer_code;
CREATE UNIQUE INDEX uk_crm_customer_code ON public.crm_customer (tenant_id, customer_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_follow_up_code;
CREATE UNIQUE INDEX uk_crm_follow_up_code ON public.crm_customer_follow_up (tenant_id, follow_up_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_lead_code;
CREATE UNIQUE INDEX uk_crm_lead_code ON public.crm_customer_lead (tenant_id, lead_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_opportunity_code;
CREATE UNIQUE INDEX uk_crm_opportunity_code ON public.crm_customer_opportunity (tenant_id, opportunity_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_campaign_code;
CREATE UNIQUE INDEX uk_crm_campaign_code ON public.crm_marketing_campaign (tenant_id, campaign_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_channel_code;
CREATE UNIQUE INDEX uk_crm_channel_code ON public.crm_marketing_channel (tenant_id, channel_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_content_code;
CREATE UNIQUE INDEX uk_crm_content_code ON public.crm_marketing_content (tenant_id, content_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_quotation_no;
CREATE UNIQUE INDEX uk_crm_quotation_no ON public.crm_quotation (tenant_id, quotation_no) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_quotation_template_code;
CREATE UNIQUE INDEX uk_crm_quotation_template_code ON public.crm_quotation_template (tenant_id, template_code) WHERE deleted = 0;

DROP INDEX IF EXISTS public.uk_crm_visit_plan_no;
CREATE UNIQUE INDEX uk_crm_visit_plan_no ON public.crm_visit_plan (tenant_id, plan_no) WHERE deleted = 0;

-- ── 财务 / 单据 ──
DROP INDEX IF EXISTS public.uk_ar_ap_adjust_docno;
CREATE UNIQUE INDEX uk_ar_ap_adjust_docno ON public.erp_ar_ap_adjust (tenant_id, doc_no);

DROP INDEX IF EXISTS public.uk_cash_transfer_docno;
CREATE UNIQUE INDEX uk_cash_transfer_docno ON public.erp_cash_transfer (tenant_id, doc_no);

DROP INDEX IF EXISTS public.uk_expense_doc_docno;
CREATE UNIQUE INDEX uk_expense_doc_docno ON public.erp_expense_doc (tenant_id, doc_no);

DROP INDEX IF EXISTS public.uk_loyalty_coupon_code;
CREATE UNIQUE INDEX uk_loyalty_coupon_code ON public.erp_loyalty_coupon (tenant_id, code);

DROP INDEX IF EXISTS public.uk_retail_shift_no;
CREATE UNIQUE INDEX uk_retail_shift_no ON public.erp_retail_shift (tenant_id, shift_no);

DROP INDEX IF EXISTS public.uk_erp_sale_return_no;
CREATE UNIQUE INDEX uk_erp_sale_return_no ON public.erp_sale_return (tenant_id, return_no);

DROP INDEX IF EXISTS public.uk_erp_stock_check_no;
CREATE UNIQUE INDEX uk_erp_stock_check_no ON public.erp_stock_check (tenant_id, check_no);

DROP INDEX IF EXISTS public.uk_invoice_number;
CREATE UNIQUE INDEX uk_invoice_number ON public.invoice (tenant_id, invoice_number);

DROP INDEX IF EXISTS public.uk_invoice_application_number;
CREATE UNIQUE INDEX uk_invoice_application_number ON public.invoice_application (tenant_id, application_number);

DROP INDEX IF EXISTS public.uk_invoice_payment_number;
CREATE UNIQUE INDEX uk_invoice_payment_number ON public.invoice_payment (tenant_id, payment_number);

DROP INDEX IF EXISTS public.uk_invoice_payment_record_ref;
CREATE UNIQUE INDEX uk_invoice_payment_record_ref ON public.invoice_payment_record (tenant_id, payment_reference);

-- ── 同步 / WMS ──
-- 同上：建表时是 `fingerprint VARCHAR(256) NOT NULL UNIQUE`，名下的唯一约束
-- sync_dead_letter_fingerprint_key 依赖索引，需先删约束。
ALTER TABLE public.sync_dead_letter DROP CONSTRAINT IF EXISTS sync_dead_letter_fingerprint_key;
DROP INDEX IF EXISTS public.sync_dead_letter_fingerprint_key;
CREATE UNIQUE INDEX sync_dead_letter_fingerprint_key ON public.sync_dead_letter (tenant_id, fingerprint);

DROP INDEX IF EXISTS public.uk_wms_borrow_order_no;
CREATE UNIQUE INDEX uk_wms_borrow_order_no ON public.wms_borrow_order (tenant_id, order_no);

-- ------------------------------------------------------------
-- 自检：上述索引必须都已包含 tenant_id
-- ------------------------------------------------------------
DO $$
DECLARE missing INT;
BEGIN
    SELECT count(*) INTO missing
      FROM pg_indexes
     WHERE schemaname = 'public'
       AND indexname IN (
           'uk_annual_budget_no','uk_budget_adjustment_no','uk_budget_template_code',
           'uk_expense_application_code','idx_fixed_asset_code','uk_fixed_asset_purchase_no',
           'uk_crm_contract_no','uk_crm_contract_change_no','uk_crm_customer_code',
           'uk_crm_follow_up_code','uk_crm_lead_code','uk_crm_opportunity_code',
           'uk_crm_campaign_code','uk_crm_channel_code','uk_crm_content_code',
           'uk_crm_quotation_no','uk_crm_quotation_template_code','uk_crm_visit_plan_no',
           'uk_ar_ap_adjust_docno','uk_cash_transfer_docno','uk_expense_doc_docno',
           'uk_loyalty_coupon_code','uk_retail_shift_no','uk_erp_sale_return_no',
           'uk_erp_stock_check_no','uk_invoice_number','uk_invoice_application_number',
           'uk_invoice_payment_number','uk_invoice_payment_record_ref',
           'sync_dead_letter_fingerprint_key','uk_wms_borrow_order_no'
       )
       AND indexdef NOT LIKE '%(tenant_id,%';
    IF missing > 0 THEN
        RAISE EXCEPTION 'V11.685.0 自检失败：% 个唯一索引仍未包含 tenant_id', missing;
    END IF;
END $$;
