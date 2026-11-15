-- ============================================================
-- V11.684.0: JPA 模块（expense / budget / fixed-asset）接入 @TenantId 前的数据收口
--
-- 背景：这三个模块走 Hibernate，历史查询不带租户条件（findById / findAll 可跨租户）。
-- 实体已加 @TenantId，Hibernate 会对每条查询追加 `tenant_id = ?`、写入自动盖章。
-- 若存量行 tenant_id 为 NULL/空串，加注解后它们会对所有租户**不可见**（等于丢数据），
-- 因此先把空值回填到具体租户，再交给自动隔离。
--
-- 回填口径（按可信度从高到低）：
--   ① created_by 能对上 sys_user.username ⇒ 继承该用户的 tenant_id；
--   ② 关联父单据（明细 → 主表）⇒ 继承主表租户；
--   ③ 仍无法判定 ⇒ 系统租户 1（与 V11.524.0 的孤儿行口径一致）。
--
-- 幂等：只更新 NULL/空串；重复执行是 no-op。
-- ============================================================

-- ① 主表：从创建人继承租户
UPDATE expense_application d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE annual_budget d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE budget_template d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE fixed_asset_category d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);

-- 空串同样视为脏值
UPDATE expense_application  SET tenant_id = NULL WHERE tenant_id = '';
UPDATE annual_budget        SET tenant_id = NULL WHERE tenant_id = '';
UPDATE budget_template      SET tenant_id = NULL WHERE tenant_id = '';
UPDATE fixed_asset_category SET tenant_id = NULL WHERE tenant_id = '';

-- ② 明细/过程表从父表继承租户
UPDATE expense_approval      d SET tenant_id = p.tenant_id FROM expense_application p WHERE d.tenant_id IS NULL AND d.application_id = p.id::text;
UPDATE expense_attachment    d SET tenant_id = p.tenant_id FROM expense_application p WHERE d.tenant_id IS NULL AND d.application_id = p.id::text;
UPDATE expense_item          d SET tenant_id = p.tenant_id FROM expense_application p WHERE d.tenant_id IS NULL AND d.expense_application_id = p.id;
-- ⚠️ 这两张表的 application_id 是 bigint（与 expense_approval/attachment 的 varchar 不同），
--    不能再写 p.id::text —— PostgreSQL 没有 bigint = text 操作符。
UPDATE expense_payment       d SET tenant_id = p.tenant_id FROM expense_application p WHERE d.tenant_id IS NULL AND d.application_id = p.id;
UPDATE expense_reimbursement d SET tenant_id = p.tenant_id FROM expense_application p WHERE d.tenant_id IS NULL AND d.application_id = p.id;

UPDATE budget_item           d SET tenant_id = p.tenant_id FROM annual_budget p WHERE d.tenant_id IS NULL AND d.budget_id = p.id;
UPDATE budget_adjustment     d SET tenant_id = p.tenant_id FROM annual_budget p WHERE d.tenant_id IS NULL AND d.budget_id = p.id;
UPDATE budget_execution_log  d SET tenant_id = p.tenant_id FROM annual_budget p WHERE d.tenant_id IS NULL AND d.budget_id = p.id;
UPDATE budget_template_item  d SET tenant_id = p.tenant_id FROM budget_template p WHERE d.tenant_id IS NULL AND d.template_id = p.id;

UPDATE fixed_asset d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE fixed_asset              d SET tenant_id = p.tenant_id FROM fixed_asset_category p WHERE d.tenant_id IS NULL AND d.category_id = p.id;
UPDATE fixed_asset_depreciation d SET tenant_id = p.tenant_id FROM fixed_asset p WHERE d.tenant_id IS NULL AND d.asset_id = p.id;
UPDATE fixed_asset_disposal     d SET tenant_id = p.tenant_id FROM fixed_asset p WHERE d.tenant_id IS NULL AND d.asset_id = p.id;
UPDATE fixed_asset_inventory d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE fixed_asset_purchase d SET tenant_id = (
    SELECT u.tenant_id::text FROM sys_user u WHERE u.username = d.created_by ORDER BY u.id LIMIT 1)
 WHERE d.tenant_id IS NULL
   AND EXISTS (SELECT 1 FROM sys_user u WHERE u.username = d.created_by);
UPDATE fixed_asset_transfer     d SET tenant_id = p.tenant_id FROM fixed_asset p WHERE d.tenant_id IS NULL AND d.asset_id = p.id;

-- ③ 仍无法判定的孤儿行：落到系统租户（不是“所有租户可见”，@TenantId 下只对租户 1 可见）
UPDATE expense_application      SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE expense_approval         SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE expense_attachment       SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE expense_item             SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE expense_payment          SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE expense_reimbursement    SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE annual_budget            SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE budget_adjustment        SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE budget_execution_log     SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE budget_item              SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE budget_template          SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE budget_template_item     SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset              SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_category     SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_depreciation SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_disposal     SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_inventory    SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_purchase     SET tenant_id = '1' WHERE tenant_id IS NULL;
UPDATE fixed_asset_transfer     SET tenant_id = '1' WHERE tenant_id IS NULL;

-- 新行兜底：JPA 会自动盖章；原生 INSERT（如运维脚本）也不至于写 NULL
ALTER TABLE expense_application      ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE expense_approval         ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE expense_attachment       ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE expense_item             ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE expense_payment          ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE expense_reimbursement    ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE annual_budget            ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE budget_adjustment        ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE budget_execution_log     ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE budget_item              ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE budget_template          ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE budget_template_item     ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset              ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_category     ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_depreciation ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_disposal     ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_inventory    ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_purchase     ALTER COLUMN tenant_id SET DEFAULT '1';
ALTER TABLE fixed_asset_transfer     ALTER COLUMN tenant_id SET DEFAULT '1';

-- 租户过滤索引（原表只有个别业务索引）
CREATE INDEX IF NOT EXISTS idx_expense_application_tenant      ON expense_application(tenant_id);
CREATE INDEX IF NOT EXISTS idx_expense_approval_tenant         ON expense_approval(tenant_id);
CREATE INDEX IF NOT EXISTS idx_expense_attachment_tenant       ON expense_attachment(tenant_id);
CREATE INDEX IF NOT EXISTS idx_expense_item_tenant             ON expense_item(tenant_id);
CREATE INDEX IF NOT EXISTS idx_expense_payment_tenant          ON expense_payment(tenant_id);
CREATE INDEX IF NOT EXISTS idx_expense_reimbursement_tenant    ON expense_reimbursement(tenant_id);
CREATE INDEX IF NOT EXISTS idx_annual_budget_tenant            ON annual_budget(tenant_id);
CREATE INDEX IF NOT EXISTS idx_budget_adjustment_tenant        ON budget_adjustment(tenant_id);
CREATE INDEX IF NOT EXISTS idx_budget_execution_log_tenant     ON budget_execution_log(tenant_id);
CREATE INDEX IF NOT EXISTS idx_budget_item_tenant              ON budget_item(tenant_id);
CREATE INDEX IF NOT EXISTS idx_budget_template_tenant          ON budget_template(tenant_id);
CREATE INDEX IF NOT EXISTS idx_budget_template_item_tenant     ON budget_template_item(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_tenant              ON fixed_asset(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_category_tenant     ON fixed_asset_category(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_depreciation_tenant ON fixed_asset_depreciation(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_disposal_tenant     ON fixed_asset_disposal(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_inventory_tenant    ON fixed_asset_inventory(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_purchase_tenant     ON fixed_asset_purchase(tenant_id);
CREATE INDEX IF NOT EXISTS idx_fixed_asset_transfer_tenant     ON fixed_asset_transfer(tenant_id);

-- 自检：19 张表都不允许再留 NULL/空串
DO $$
DECLARE bad INT;
BEGIN
    SELECT count(*) INTO bad FROM (
        SELECT tenant_id FROM expense_application UNION ALL SELECT tenant_id FROM expense_approval
        UNION ALL SELECT tenant_id FROM expense_attachment UNION ALL SELECT tenant_id FROM expense_item
        UNION ALL SELECT tenant_id FROM expense_payment UNION ALL SELECT tenant_id FROM expense_reimbursement
        UNION ALL SELECT tenant_id FROM annual_budget UNION ALL SELECT tenant_id FROM budget_adjustment
        UNION ALL SELECT tenant_id FROM budget_execution_log UNION ALL SELECT tenant_id FROM budget_item
        UNION ALL SELECT tenant_id FROM budget_template UNION ALL SELECT tenant_id FROM budget_template_item
        UNION ALL SELECT tenant_id FROM fixed_asset UNION ALL SELECT tenant_id FROM fixed_asset_category
        UNION ALL SELECT tenant_id FROM fixed_asset_depreciation UNION ALL SELECT tenant_id FROM fixed_asset_disposal
        UNION ALL SELECT tenant_id FROM fixed_asset_inventory UNION ALL SELECT tenant_id FROM fixed_asset_purchase
        UNION ALL SELECT tenant_id FROM fixed_asset_transfer
    ) t WHERE tenant_id IS NULL OR tenant_id = '';
    IF bad > 0 THEN
        RAISE EXCEPTION 'V11.684.0 自检失败：仍有 % 行 tenant_id 为空', bad;
    END IF;
END $$;
