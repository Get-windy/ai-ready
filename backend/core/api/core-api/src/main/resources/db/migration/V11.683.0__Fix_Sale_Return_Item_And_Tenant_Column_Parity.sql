-- ============================================================
-- V11.683.0: 补两类别迁移链缺口（2026-11-14 全量审计）
--
-- ① 实体/表漂移：`SaleReturnItem` 声明了 member_generated_points / member_used_points，
--    但 erp_sale_return_item 没有这两列 ⇒ MyBatis-Plus 按实体全字段生成 SELECT/INSERT，
--    相关接口直接 500（tools/audit-entity-table-drift.py 的新增漂移项）。
--
-- ② 迁移链与真库不一致：crm_customer / serial_number / batch_number 在真库**已有**
--    tenant_id 列（历史上由手工修复/运行时补齐），但迁移链里从未创建它。
--    ⇒ 全新库按 Flyway 重放后，这三张表缺列；而租户拦截器会给它们注入
--    `tenant_id = ?`（SELECT 报 42703）或自动补列（INSERT 同报错并回滚整个事务），
--    CRM 客户、批次/序列号相关功能在全新环境不可用，且只有超管不报错（能长期隐蔽）。
--
-- 幂等：全部 ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS，
--       对已存在该列的真库是 no-op。
-- ============================================================

-- ------------------------------------------------------------
-- ① 销售退货明细：补齐实体声明的积分字段
-- ------------------------------------------------------------
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS member_generated_points DECIMAL(18,2) DEFAULT 0;
ALTER TABLE erp_sale_return_item ADD COLUMN IF NOT EXISTS member_used_points     DECIMAL(18,2) DEFAULT 0;
COMMENT ON COLUMN erp_sale_return_item.member_generated_points IS '产生积分（ql361 score）';
COMMENT ON COLUMN erp_sale_return_item.member_used_points      IS '使用积分（ql361 usedscore）';

-- ------------------------------------------------------------
-- ② 全新库补齐租户列（真库已存在 ⇒ no-op）
--    回填口径与 V11.524.0 一致：关联不到父表的孤儿行置 1（系统平台租户）
-- ------------------------------------------------------------
ALTER TABLE crm_customer  ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE serial_number ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE batch_number  ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;

-- 销售订单 5 张规范化子表：V9.50.1 建表时没有 tenant_id，但实体走 MyBatis-Plus
-- 且不在忽略清单 ⇒ 租户拦截器会给它们注入 tenant_id（全新库必报 42703）。
ALTER TABLE erp_sale_order_delivery_address ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_settlement       ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_deposit          ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_audit_trail      ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_ext_info         ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_partner_snapshot ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_order_points_journal   ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_exchange_item          ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
ALTER TABLE erp_sale_exchange_approval_record ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;

UPDATE crm_customer  SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE serial_number SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE batch_number  SET tenant_id = 1 WHERE tenant_id IS NULL;

-- 子表优先从父表继承租户，关联不到再兜底 1
UPDATE erp_sale_order_delivery_address i SET tenant_id = p.tenant_id
  FROM erp_sale_order p WHERE i.order_id = p.id AND i.tenant_id IS NULL;
UPDATE erp_sale_order_settlement i SET tenant_id = p.tenant_id
  FROM erp_sale_order p WHERE i.order_id = p.id AND i.tenant_id IS NULL;
UPDATE erp_sale_order_deposit i SET tenant_id = p.tenant_id
  FROM erp_sale_order p WHERE i.order_id = p.id AND i.tenant_id IS NULL;
UPDATE erp_sale_order_audit_trail i SET tenant_id = p.tenant_id
  FROM erp_sale_order p WHERE i.order_id = p.id AND i.tenant_id IS NULL;
UPDATE erp_sale_order_ext_info i SET tenant_id = p.tenant_id
  FROM erp_sale_order p WHERE i.order_id = p.id AND i.tenant_id IS NULL;

-- 换货明细/审批记录从换货单头继承租户
UPDATE erp_sale_exchange_item i SET tenant_id = p.tenant_id
  FROM erp_sale_exchange p WHERE i.exchange_id = p.id AND i.tenant_id IS NULL;
UPDATE erp_sale_exchange_approval_record i SET tenant_id = p.tenant_id
  FROM erp_sale_exchange p WHERE i.exchange_id = p.id AND i.tenant_id IS NULL;

UPDATE erp_sale_order_delivery_address SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_settlement       SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_deposit          SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_audit_trail      SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_ext_info         SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_partner_snapshot SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_order_points_journal   SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_exchange_item          SET tenant_id = 1 WHERE tenant_id IS NULL;
UPDATE erp_sale_exchange_approval_record SET tenant_id = 1 WHERE tenant_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_crm_customer_tenant  ON crm_customer (tenant_id);
CREATE INDEX IF NOT EXISTS idx_serial_number_tenant ON serial_number (tenant_id);
CREATE INDEX IF NOT EXISTS idx_batch_number_tenant  ON batch_number (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_delivery_addr_tenant ON erp_sale_order_delivery_address (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_settlement_tenant    ON erp_sale_order_settlement (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_deposit_tenant       ON erp_sale_order_deposit (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_audit_trail_tenant   ON erp_sale_order_audit_trail (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_ext_info_tenant      ON erp_sale_order_ext_info (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_partner_snapshot_tenant ON erp_sale_order_partner_snapshot (tenant_id);
CREATE INDEX IF NOT EXISTS idx_so_points_journal_tenant   ON erp_sale_order_points_journal (tenant_id);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_item_tenant  ON erp_sale_exchange_item (tenant_id);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_approval_tenant ON erp_sale_exchange_approval_record (tenant_id);

-- ------------------------------------------------------------
-- ③ 销售换货单号唯一性：采购侧已有 (tenant_id, exchange_no) 唯一索引（V11.495.0），
--    销售侧只有普通索引 ⇒ 并发/重试会静默产生重复单号。
--    先探测重复：有重复时只 WARN 不阻断迁移（避免把线上发布卡死），留待人工清理后再建。
-- ------------------------------------------------------------
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = 'public'
                     AND indexname = 'uk_erp_sale_exchange_tenant_no') THEN
        IF EXISTS (
            SELECT 1 FROM erp_sale_exchange
             WHERE deleted = 0
             GROUP BY tenant_id, exchange_no
            HAVING count(*) > 1
        ) THEN
            RAISE WARNING 'V11.683.0: erp_sale_exchange 存在重复 (tenant_id, exchange_no)，跳过唯一索引创建，请先清理重复单号';
        ELSE
            CREATE UNIQUE INDEX uk_erp_sale_exchange_tenant_no
                ON erp_sale_exchange (tenant_id, exchange_no)
                WHERE deleted = 0;
        END IF;
    END IF;
END $$;

-- ------------------------------------------------------------
-- 自检：列必须存在（不校验行数快照，只校验不变量）
-- ------------------------------------------------------------
DO $$
DECLARE missing INT;
BEGIN
    SELECT count(*) INTO missing
      FROM information_schema.columns
     WHERE table_schema = 'public'
       AND column_name = 'tenant_id'
       AND table_name IN (
           'crm_customer', 'serial_number', 'batch_number',
           'erp_sale_order_delivery_address', 'erp_sale_order_settlement',
           'erp_sale_order_deposit', 'erp_sale_order_audit_trail', 'erp_sale_order_ext_info',
           'erp_sale_order_partner_snapshot', 'erp_sale_order_points_journal',
           'erp_sale_exchange_item', 'erp_sale_exchange_approval_record'
       );
    IF missing <> 12 THEN
        RAISE EXCEPTION 'V11.683.0 自检失败：应有 12 张表含 tenant_id，实际 % 张', missing;
    END IF;
END $$;
