-- =====================================================================
-- V11.641.0  外链同步补三块：
--   ① 508 采购费用分摊单 → 落 `erp_cost_sharing`（表**已存在**，只补外链同步关联列）
--   ② 821/822 期初应付/应收单 → 复用既有 `finance_receivable` / `finance_payable` 台账
--   ③ 明细表 `erp_cost_sharing_expense_item` 也补上关联列
--
-- 背景（2026-10-15 排查）：
--   · 508 采购费用分摊单（单号 CGFYD-）源侧 10 条，`BILL_TYPE_TABLE_MAPPING` 里没有。
--     `erp_cost_sharing` 表其实早就建好了（26 列：sharing_no/supplier_name/
--     account_time/department_name…），缺的只是"外链同步怎么认它"的那几列。
--   · 821/822 **不是核销记录**，是**期初应付/应收单**（实测 billname='期初应付单'，
--     单号前缀 QCYFKD-/QCYSKD-）。它们没有独立单据接口（billbllmanager 直接报
--     "对不起，您没有此操作的权限"），只能走报表口径取数；字段与往来台账同构
--     （billmoney=总额、jremain=未结、cfullname=往来单位）⇒ 直接进台账表。
--
-- ⚠️ 全部写成 IF NOT EXISTS / 先查后改，可重复执行（本仓迁移允许 out-of-order）。
-- =====================================================================

-- ── ① 508 主表：补外链同步关联列 ──────────────────────────────────────
-- 表已存在时这段是"补列"；若在全新库上跑（表不存在）则先建表再补列，
-- 两种情形都收敛到同一个结构。
CREATE TABLE IF NOT EXISTS erp_cost_sharing (
    id          BIGINT PRIMARY KEY,
    tenant_id   BIGINT NOT NULL,
    sharing_no  VARCHAR(64) NOT NULL,
    sharing_date DATE,
    total_amount NUMERIC(18,4) DEFAULT 0,
    status      INTEGER DEFAULT 0,
    deleted     INTEGER NOT NULL DEFAULT 0,
    create_time TIMESTAMP DEFAULT NOW(),
    update_time TIMESTAMP DEFAULT NOW()
);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
                WHERE table_name = 'erp_cost_sharing' AND table_schema = current_schema()) THEN
        -- 外链同步关联（与其它业务表统一，见 V11.640.0）
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS source_id BIGINT;
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS source_red SMALLINT;
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS is_reversed SMALLINT NOT NULL DEFAULT 0;
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS reversed_by_id BIGINT;
        -- 源侧 ifred 的留痕列（有的表叫 red_flag）
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS red_flag INTEGER DEFAULT 0;
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS print_count INTEGER DEFAULT 0;
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS version_no INTEGER DEFAULT 0;
        -- 往来单位：源侧给的是 cid/cfullname，表里对应列叫 supplier_*
        ALTER TABLE erp_cost_sharing ADD COLUMN IF NOT EXISTS supplier_code VARCHAR(64);
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_cost_sharing_no_tenant_src
    ON erp_cost_sharing (tenant_id, sharing_no, source_id)
    WHERE deleted = 0;

CREATE INDEX IF NOT EXISTS idx_erp_cost_sharing_tenant
    ON erp_cost_sharing (tenant_id, sharing_date);

-- ── ③ 508 明细表补关联列 ──────────────────────────────────────────────
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
                WHERE table_name = 'erp_cost_sharing_expense_item'
                  AND table_schema = current_schema()) THEN
        ALTER TABLE erp_cost_sharing_expense_item ADD COLUMN IF NOT EXISTS source_id BIGINT;
        ALTER TABLE erp_cost_sharing_expense_item ADD COLUMN IF NOT EXISTS source_red SMALLINT;
        ALTER TABLE erp_cost_sharing_expense_item ADD COLUMN IF NOT EXISTS is_reversed SMALLINT NOT NULL DEFAULT 0;
        ALTER TABLE erp_cost_sharing_expense_item ADD COLUMN IF NOT EXISTS reversed_by_id BIGINT;
    END IF;
END $$;

-- ── ② 821/822 期初往来：台账表补"源单据类型"列 ────────────────────────
-- 803/804（往来调整）与 821/822（期初单）都落同一本台账，报表与对账时
-- 需要能分辨这批行是从哪个源类型来的，否则口径会混。
DO $$
DECLARE
    t text;
    tables text[] := ARRAY['finance_receivable', 'finance_payable'];
BEGIN
    FOREACH t IN ARRAY tables LOOP
        IF EXISTS (SELECT 1 FROM information_schema.tables
                    WHERE table_name = t AND table_schema = current_schema()) THEN
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS source_bill_type VARCHAR(16)', t);
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS source_red SMALLINT', t);
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS is_reversed SMALLINT NOT NULL DEFAULT 0', t);
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS reversed_by_id BIGINT', t);
        END IF;
    END LOOP;
END $$;
