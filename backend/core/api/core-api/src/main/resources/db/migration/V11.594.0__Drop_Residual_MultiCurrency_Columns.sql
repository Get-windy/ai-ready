-- ============================================================
-- 多币种残留清零（第三批整改指令 T7 / 拍板 D1）
--
-- ## 一、为什么删
--
-- 拍板 D1：多币种**不立项**（真做是横切改造：汇率主数据 + 原币/本位币双金额 +
-- 期末调汇 + 报表折算，与"中小商贸、以内贸为主"的定位不匹配），
-- 因此系统**不再假装支持多币种** —— 所有"币种/汇率"字段与前端展示一并清除。
-- 将来若出现外币结算客户/出口业务，按"汇率表 + 双金额 + 期末调汇 + 报表折算"
-- 四件套一次做，不逐字段补。
--
-- ## 二、被删列的证据（2026-10-02 逐条实测）
--
--   A. `invoice.currency_code` / `invoice_application.currency_code` /
--      `invoice_payment_record.currency_code`
--      三表**全为 0 行**；全仓 0 处换汇（无乘/除汇率），只有整段属性复制。
--      V11.592.0 已删同域的 `exchange_rate`，本迁移删掉残留的 `currency_code`。
--
--   B. `invoice_payment_record.original_amount` / `original_currency`
--      （"实际付款金额（原币）/实际付款货币"）—— 与 A 同一语义簇，同表 0 行，
--      全仓 `originalAmount/originalCurrency` 在 invoice 域**零写入、零消费**
--      （grep 命中的 `erp_sale_order.original_amount`="原单金额"，是换货/退货语义，
--       与多币种无关，**不在本次范围**）。
--
--   C. `crm_contract.exchange_rate` / `crm_quotation.exchange_rate`
--      实体 `Contract` / `Quotation` 各有一个 `exchangeRate` 字段，全仓**零读写**
--      （唯一出现是 UnifiedDocConverter 对另一套 DTO 置 null）。
--      ⚠️ 同表的 `currency`（币种）列**被前端在用**（报价单/合同表单的币种下拉、
--         默认 CNY），**保留不动** —— 删的是汇率，不是币种展示。
--
--   D. `erp_purchase_order.exchange_rate`
--      只有 DB 列，**没有任何实体字段**（全仓无 `getExchangeRate` 命中），
--      21 行取值全为默认 1。属纯死列。
--      同表 `currency_id`（0 非空）与 `currency`（0 非空）不在本次范围，保留。
--
-- ## 三、同步改动（防"删了又被建回来"）
--
--   · `DatabaseInitializer`：erp_purchase_order 建表语句去掉 `exchange_rate`
--     （否则全新库/兜底建表时该列会被重新创建）。
--   · `schema.sql`（application-local 走 sql.init 时的建表来源）：crm_quotation 去掉
--     `exchange_rate`。
--   · 实体：Invoice / InvoiceApplication / PaymentRecord 去 `currencyCode`；
--     Contract / Quotation 去 `exchangeRate`；PaymentRecordRepository 的
--     `findAvailableForAutoMatching` 去掉币种条件；InvoiceServiceImpl /
--     InvoiceApplicationServiceImpl / InvoiceMatchingServiceImpl 的复制点同步删。
--   · 前端：finance/invoice 表单去「币种」下拉、列表去币种列与详情项。
--
-- ## 四、回滚方式（只补结构，数据不可恢复 —— 但这些列本就没有业务数据）
--
--   ALTER TABLE invoice                ADD COLUMN IF NOT EXISTS currency_code VARCHAR(3) NOT NULL DEFAULT 'CNY';
--   ALTER TABLE invoice_application    ADD COLUMN IF NOT EXISTS currency_code VARCHAR(3) NOT NULL DEFAULT 'CNY';
--   ALTER TABLE invoice_payment_record ADD COLUMN IF NOT EXISTS currency_code VARCHAR(3) NOT NULL DEFAULT 'CNY';
--   ALTER TABLE invoice_payment_record ADD COLUMN IF NOT EXISTS original_amount NUMERIC(15,2);
--   ALTER TABLE invoice_payment_record ADD COLUMN IF NOT EXISTS original_currency VARCHAR(3);
--   ALTER TABLE crm_contract           ADD COLUMN IF NOT EXISTS exchange_rate NUMERIC(10,6) DEFAULT 1;
--   ALTER TABLE crm_quotation          ADD COLUMN IF NOT EXISTS exchange_rate NUMERIC(10,6) DEFAULT 1;
--   ALTER TABLE erp_purchase_order     ADD COLUMN IF NOT EXISTS exchange_rate NUMERIC(18,6) DEFAULT 1;
--   并同步恢复对应实体字段/复制逻辑（见 git 提交记录）。
--
-- 幂等：`ALTER TABLE IF EXISTS` + `DROP COLUMN IF EXISTS`，重复执行无副作用。
-- ============================================================

-- ① 体检：报告被删列的存在性 / 行数 / 非空值（NOTICE，不中断）
DO $$
DECLARE
    r RECORD;
    cnt BIGINT;
    nonnull BIGINT;
BEGIN
    FOR r IN
        SELECT * FROM (VALUES
            ('invoice',                'currency_code'),
            ('invoice_application',    'currency_code'),
            ('invoice_payment_record', 'currency_code'),
            ('invoice_payment_record', 'original_amount'),
            ('invoice_payment_record', 'original_currency'),
            ('crm_contract',           'exchange_rate'),
            ('crm_quotation',          'exchange_rate'),
            ('erp_purchase_order',     'exchange_rate')
        ) AS t(tbl, col)
    LOOP
        IF to_regclass(r.tbl) IS NULL THEN
            RAISE NOTICE '体检：表 % 不存在，跳过', r.tbl;
            CONTINUE;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                        WHERE table_name = r.tbl AND column_name = r.col) THEN
            RAISE NOTICE '体检：%.% 不存在（可能已删），幂等跳过', r.tbl, r.col;
            CONTINUE;
        END IF;
        EXECUTE format('SELECT COUNT(*), COUNT(%I) FROM %I', r.col, r.tbl) INTO cnt, nonnull;
        RAISE NOTICE '体检：%.% 存在，行数=%，非空= %（预期 0 非空：从未被赋值）',
            r.tbl, r.col, cnt, nonnull;
    END LOOP;
END $$;

-- ② 改：删除残留列（表名 + 列名双重 IF EXISTS）
ALTER TABLE IF EXISTS invoice                DROP COLUMN IF EXISTS currency_code;
ALTER TABLE IF EXISTS invoice_application    DROP COLUMN IF EXISTS currency_code;
ALTER TABLE IF EXISTS invoice_payment_record DROP COLUMN IF EXISTS currency_code;
ALTER TABLE IF EXISTS invoice_payment_record DROP COLUMN IF EXISTS original_amount;
ALTER TABLE IF EXISTS invoice_payment_record DROP COLUMN IF EXISTS original_currency;
ALTER TABLE IF EXISTS crm_contract           DROP COLUMN IF EXISTS exchange_rate;
ALTER TABLE IF EXISTS crm_quotation          DROP COLUMN IF EXISTS exchange_rate;
ALTER TABLE IF EXISTS erp_purchase_order     DROP COLUMN IF EXISTS exchange_rate;

-- ③ 删除清单落 biz_migration_log（本批共 8 列 / 5 张表）
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '多币种残留列（T7/D1）',
       '(DROP COLUMN × 8)',
       8,
       'SUCCESS',
       '删除 invoice/invoice_application/invoice_payment_record 的 currency_code、'
       'invoice_payment_record 的 original_amount/original_currency、'
       'crm_contract/crm_quotation/erp_purchase_order 的 exchange_rate；'
       '判据=多币种未立项（D1），且这些列全仓零换汇、零读写（invoice 域三表 0 行）；'
       'CRM 在用的 currency 列保留',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = '多币种残留列（T7/D1）'
       AND target_table = '(DROP COLUMN × 8)'
);

-- ④ 自检：只断言不变量（列已消失），不做行数快照
DO $$
DECLARE
    v_left INTEGER;
    v_cc   INTEGER;
BEGIN
    -- 不变量 1：8 个目标列全部消失
    SELECT COUNT(*) INTO v_left
      FROM information_schema.columns
     WHERE (table_name, column_name) IN (
            ('invoice',                'currency_code'),
            ('invoice_application',    'currency_code'),
            ('invoice_payment_record', 'currency_code'),
            ('invoice_payment_record', 'original_amount'),
            ('invoice_payment_record', 'original_currency'),
            ('crm_contract',           'exchange_rate'),
            ('crm_quotation',          'exchange_rate'),
            ('erp_purchase_order',     'exchange_rate'));
    IF v_left > 0 THEN
        RAISE EXCEPTION '多币种残留清理失败：仍有 % 个目标列存在', v_left;
    END IF;

    -- 不变量 2：全库不再有 currency_code 列（多币种残留按 D1 清零）
    SELECT COUNT(*) INTO v_cc
      FROM information_schema.columns
     WHERE table_schema = 'public' AND column_name = 'currency_code';
    IF v_cc > 0 THEN
        RAISE EXCEPTION '多币种残留清理失败：全库仍有 % 个 currency_code 列', v_cc;
    END IF;

    RAISE NOTICE 'V11.594.0 自检通过：8 个多币种残留列已删除，全库 currency_code = 0';
END $$;
