-- =====================================================================
-- V11.640.0  外链同步：红冲单与「原单」的关联落库
--
-- 问题（2026-10-15 实测）：
--   ql361 的**红冲单与原单共用单据号**，而我们业务表按「单据号」做幂等键
--   （`MAIN_UNIQUE_KEYS`）⇒ 后写的那张覆盖先写的，业务表只剩一行。
--   实测 XSTHD-20230130-001：
--       原单   ifred=1  total=+12.0  qty=+10.0
--       红冲单 ifred=2  total=-12.0  qty=-10.0
--   业务表里留的是**原单**（10 件 / 12 元）⇒ 一笔已被冲销的退货仍然计入了
--   金额与数量，**数据虚高且无任何提示**。602 销售退货单这类共 682 组，
--   501 有 183、801 有 145、702 有 113（合计约 1129 张红冲单没落业务表）。
--
-- 落法（业界标准，不是我们自创）：
--   · SAP：冲销凭证与原凭证用 `BKPF-STBLG` + `STJAH` 表头字段**互相链接**；
--   · ERPNext：冲销一律**追加新记录、绝不删除/覆盖**原记录（审计轨迹）；
--   · 通用实践：原单带 `is_reversed` / `reversed_by`，冲销单带 `original_id`；
--     金额不重算（取原单金额取负）。
--   即 **两张单都留、双向关联**，而不是合并成一行。
--
-- 本迁移只做「加列 + 调唯一约束」，不改数据；写入侧的逻辑在引擎
-- （`adapters/targets/ai_ready/adapter.py` 的幂等键与关联回写）里。
-- 当前处于代码开发阶段，历史数据可直接清库重跑，故不做数据回填。
-- =====================================================================

-- ── 1) 给所有业务主表加关联列 ──────────────────────────────────────────
-- 表清单 = 引擎 `BILL_TYPE_TABLE_MAPPING` 里登记过的全部主表（已去重）。
-- 用 DO 块循环，免得写 28 遍（且漏一张就是一个静默的坑）。
DO $$
DECLARE
    t text;
    tables text[] := ARRAY[
        'erp_purchase_inbound', 'erp_purchase_return', 'erp_purchase_order',
        'erp_sale_outbound', 'erp_sale_return_doc', 'erp_sale_exchange',
        'erp_sale_order', 'erp_sale_return', 'erp_retail_order', 'erp_sale_pre_order',
        'erp_stock_transfer', 'erp_stock_damage', 'erp_stock_overflow',
        'erp_stock_cost_adjust', 'erp_stock_take', 'erp_stock_out',
        'wms_borrow_order', 'erp_stock_assemble',
        'erp_receipt', 'erp_payment',
        'finance_receivable', 'finance_payable',
        'erp_pre_receipt', 'erp_pre_payment',
        'erp_cash_transfer', 'erp_expense_doc', 'fin_other_income_doc',
        'finance_voucher'
    ];
BEGIN
    FOREACH t IN ARRAY tables LOOP
        IF EXISTS (SELECT 1 FROM information_schema.tables
                    WHERE table_name = t AND table_schema = current_schema()) THEN
            -- 源侧 billid：区分「同号两张单」的钥匙，也是跨批次幂等的依据
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS source_id BIGINT', t);
            -- 源侧 ifred：1=原单 / 2=红冲单（ql361 的原始标记，原样留痕）
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS source_red SMALLINT', t);
            -- 本行是否已被红冲（原单上的标志）
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS is_reversed SMALLINT NOT NULL DEFAULT 0', t);
            -- 被哪张红冲单冲销（指向冲销行的 id，实现双向关联）
            EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS reversed_by_id BIGINT', t);
        END IF;
    END LOOP;
END $$;

COMMENT ON COLUMN erp_sale_order.source_id      IS '外链同步：源系统单据主键（billid），同号红冲单/原单的区分依据';
COMMENT ON COLUMN erp_sale_order.source_red     IS '外链同步：源系统红冲标记 ifred（1=原单 2=红冲单）';
COMMENT ON COLUMN erp_sale_order.is_reversed    IS '外链同步：本行是否已被红冲单冲销';
COMMENT ON COLUMN erp_sale_order.reversed_by_id IS '外链同步：冲销本行的红冲单行 id（双向关联）';

-- ── 2) 两张带唯一索引的主表：唯一键要带上 source_id ────────────────────
-- 否则「同号两张单」在第 2 次写入时直接撞唯一约束。
-- 注意 `uk_erp_stock_transfer_no` **原先没有 tenant_id** —— 两个租户的单号
-- 撞上就会互相冲突，属于既有缺陷，这里一并修掉。

DROP INDEX IF EXISTS uk_erp_purchase_inbound_no_tenant;
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_purchase_inbound_no_tenant_src
    ON erp_purchase_inbound (tenant_id, inbound_no, source_id)
    WHERE deleted = 0;

DROP INDEX IF EXISTS uk_erp_stock_transfer_no;
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_stock_transfer_no_tenant_src
    ON erp_stock_transfer (tenant_id, transfer_no, source_id)
    WHERE deleted = 0;
