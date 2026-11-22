-- CRM 客户与 ERP 交易客户桥接（2026-11-20）
--
-- 【业务关系】
--   · CRM 客户（crm_customer）= 销售过程主档：公海/线索/未成交/成交客户，
--     拜访、跟进、商机、报价、合同都挂它；
--   · ERP 客户（biz_party）= 交易主档：订单、收款、对账、欠款都挂它。
--   同一客户在两边通过 crm_customer.md_partner_id = biz_party.id 关联。
--
-- 【本迁移】
--   1. 为已有同编码的 CRM 客户补 md_partner_id；
--   2. 把 ERP 已成交客户（party_type=1）导入 CRM，作为「已成交客户」；
--      公海/未成交客户仍由销售在 CRM 新建，不会出现在 biz_party。
--   3. 建唯一索引，供同步引擎按 md_partner_id 幂等 upsert。
--
-- 不硬编码租户；所有租户的 ERP 客户都会进入各自租户的 CRM。

-- 1) 先关联已有同编码记录（保留 CRM 自己的客户等级/备注等过程字段）
UPDATE crm_customer c
SET md_partner_id = p.id,
    update_time = now()
FROM biz_party p
WHERE p.deleted = 0
  AND p.party_type = 1
  AND c.deleted = 0
  AND c.tenant_id = p.tenant_id
  AND c.md_partner_id IS NULL
  AND c.customer_code = p.party_code;

-- 2) 导入缺失的 ERP 客户（编码或 md_partner_id 已存在的跳过）
INSERT INTO crm_customer (
    tenant_id, customer_code, customer_name, phone, address,
    province, city, district, status, status_desc,
    sales_person_id, sales_person_name, current_debt, last_trade_date,
    md_partner_id, created_by, created_at, deleted
)
-- biz_party.party_code 没有唯一约束（源库存在同码多条），CRM 的编码唯一；
-- 同码只导入 id 最小的一条，其余视为重复主数据，不硬塞。
SELECT DISTINCT ON (p.tenant_id, p.party_code)
    p.tenant_id, p.party_code, p.party_name, p.phone, p.address,
    p.province, p.city, p.district, 1, '正常',
    -- biz_party.default_handler_id 指向 hr_employee.id；CRM 归属要的是 sys_user.id。
    -- 员工未绑定系统账号时留空 = 公海客户，由销售领取/分配。
    e.user_id, COALESCE(e.employee_name, p.default_handler_name), p.current_debt,
    p.last_trade_time::date,
    p.id, COALESCE(p.create_by, 0), now(), 0
FROM biz_party p
LEFT JOIN hr_employee e
       ON e.id = p.default_handler_id
      AND e.tenant_id = p.tenant_id
      AND e.deleted = 0
WHERE p.deleted = 0
  AND p.party_type = 1
  AND NOT EXISTS (
      SELECT 1 FROM crm_customer c
       WHERE c.deleted = 0
         AND c.tenant_id = p.tenant_id
         AND c.md_partner_id = p.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM crm_customer c2
       WHERE c2.deleted = 0
         AND c2.tenant_id = p.tenant_id
         AND c2.customer_code = p.party_code
  )
ORDER BY p.tenant_id, p.party_code, p.id;

-- 3) 一租户一 ERP 客户只能有一条未删除的 CRM 映射
CREATE UNIQUE INDEX IF NOT EXISTS uk_crm_customer_md_partner
    ON crm_customer (tenant_id, md_partner_id)
    WHERE deleted = 0 AND md_partner_id IS NOT NULL;

DO $$
DECLARE
    erp_customers BIGINT;
    crm_customers BIGINT;
    linked BIGINT;
BEGIN
    SELECT count(*) INTO erp_customers FROM biz_party WHERE deleted = 0 AND party_type = 1;
    SELECT count(*) INTO crm_customers FROM crm_customer WHERE deleted = 0;
    SELECT count(*) INTO linked FROM crm_customer WHERE deleted = 0 AND md_partner_id IS NOT NULL;
    RAISE NOTICE 'V11.703.0: ERP 客户 %，CRM 客户 %，已关联 %', erp_customers, crm_customers, linked;
END $$;
