-- ============================================================
-- 删除死列 exchange_rate（T4 清剿 #4：发票/付款记录）
--
-- ## 为什么必须做（代码形态证据）
--
-- `invoice.exchange_rate`、`invoice_application.exchange_rate`、
-- `invoice_payment_record.exchange_rate`（对应实体 Invoice / InvoiceApplication / PaymentRecord）
-- 三处「汇率」字段**全仓 0 处折算**（无任何乘法/除法换汇），只有「复制」：
--
--   * `InvoiceServiceImpl:175`（申请 → 发票时整段属性拷贝）；
--   * `InvoiceServiceImpl:332`（红冲发票复制原票属性）；
--   * `InvoiceApplicationServiceImpl:98`（更新申请时整段属性拷贝）；
--   * `PaymentRecord.exchangeRate` **从未被赋值**（恒空）。
--
-- 即：没有币种字典、没有汇率主数据表、没有本位币口径，金额从未参与换汇。
-- 该字段本意是「多币种折算」，但多币种功能未立项。按
-- 《整改指令-第二批-开发阶段口径-20261002》「开发阶段不允许字段在、逻辑无」，本批按**删除**执行。
-- 将来真做多币种时，须连同币种字典 / 汇率表 / 本位币口径一起按新语义重建。
--
-- ⚠️ 表名订正：指令原文写 `payment_record`，但 invoice 域 `PaymentRecord` 实体
--    `@Table(name = "invoice_payment_record")`（见 V11.3.0__Fix_Invoice_Payment_Record_Table_Conflict.sql:15），
--    该表才是持列的表；core-payment 的 `payment_record`（V8.10.0:32）是另一套第三方支付回调表，
--    **没有** exchange_rate 列，不在本次范围，故不动。
--
-- ⚠️ 不在范围：`erp_purchase_order` / `crm_contract` / `crm_quotation` 也有同名 exchange_rate 列，
--    属采购 / CRM 域，本迁移不触碰。
--
-- ## 回滚方式
--
-- 纯删列，被删列从未参与任何折算（仅被原样复制，业务无意义），回滚只补结构：
--   ALTER TABLE invoice                ADD COLUMN IF NOT EXISTS exchange_rate NUMERIC(12,6) DEFAULT 1;
--   ALTER TABLE invoice_application    ADD COLUMN IF NOT EXISTS exchange_rate NUMERIC(12,6) DEFAULT 1;
--   ALTER TABLE invoice_payment_record ADD COLUMN IF NOT EXISTS exchange_rate DECIMAL(10,6);
-- 并同步恢复 Invoice / InvoiceApplication / PaymentRecord 实体字段与三处复制赋值。
--
-- 幂等：DROP COLUMN IF EXISTS，重复执行无副作用。
-- ============================================================

-- ① 体检：报告三列当前是否存在（NOTICE，不中断）
DO $$
DECLARE
    inv_exists  INTEGER;
    app_exists  INTEGER;
    pay_exists  INTEGER;
    cnt         BIGINT;
BEGIN
    SELECT COUNT(*) INTO inv_exists
      FROM information_schema.columns
     WHERE table_name = 'invoice' AND column_name = 'exchange_rate';
    SELECT COUNT(*) INTO app_exists
      FROM information_schema.columns
     WHERE table_name = 'invoice_application' AND column_name = 'exchange_rate';
    SELECT COUNT(*) INTO pay_exists
      FROM information_schema.columns
     WHERE table_name = 'invoice_payment_record' AND column_name = 'exchange_rate';

    RAISE NOTICE '体检：invoice.exchange_rate 存在=%（1 是 / 0 否）', inv_exists;
    RAISE NOTICE '体检：invoice_application.exchange_rate 存在=%', app_exists;
    RAISE NOTICE '体检：invoice_payment_record.exchange_rate 存在=%', pay_exists;

    IF pay_exists > 0 AND to_regclass('invoice_payment_record') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM invoice_payment_record WHERE exchange_rate IS NOT NULL' INTO cnt;
        RAISE NOTICE '体检：invoice_payment_record.exchange_rate 非空行数=%（预期 0：从未被赋值）', cnt;
    END IF;
END $$;

-- ② 改：删除三处死列
-- ⚠️ 同 V11.591.0 的教训：`ALTER TABLE IF EXISTS` 保护的是**表**不存在，
--    `DROP COLUMN IF EXISTS` 只保护列 —— 两处都写才跨环境安全。
ALTER TABLE IF EXISTS invoice                DROP COLUMN IF EXISTS exchange_rate;
ALTER TABLE IF EXISTS invoice_application    DROP COLUMN IF EXISTS exchange_rate;
ALTER TABLE IF EXISTS invoice_payment_record DROP COLUMN IF EXISTS exchange_rate;

-- ③ 自检：断言三列已不存在（只查 information_schema，不做行数快照）
DO $$
DECLARE
    remaining INTEGER;
BEGIN
    SELECT COUNT(*) INTO remaining
      FROM information_schema.columns
     WHERE column_name = 'exchange_rate'
       AND table_name IN ('invoice', 'invoice_application', 'invoice_payment_record');
    IF remaining > 0 THEN
        RAISE EXCEPTION 'exchange_rate 死列清理失败：invoice / invoice_application / invoice_payment_record 上仍有 % 列', remaining;
    END IF;

    RAISE NOTICE 'exchange_rate 死列清理自检通过';
END $$;
