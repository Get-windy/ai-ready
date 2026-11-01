-- 发票权限补授：财务岗按职责分离补全，销售/客服只给查看（2026-11-01）
--
-- 【问题】V11.444.0 种下了 14 个 invoice:* 码，但只授予了平台超管角色（role_id=1）；
--   V11.528.0 的预置角色谓词与 V11.630.0 的岗位模板谓词只覆盖
--   finance: / receipt: / payment: / budget: 四个前缀，**漏了 invoice:**。
--   后果：租户里的财务主管/会计/出纳/预算管理员一条发票权限都没有，
--   只有 TENANT_ADMIN / DATA_VIEWER 能看到发票；AI 操作员（销售/客服岗）调用
--   GET /finance/invoices 必然 403（无此权限：invoice:view）。
--
-- 【口径】（所有者 2026-11-01 拍板）
--   · 财务四岗：补齐 invoice:*，沿用 V11.528.0 已校准的职责分离（SoD）谓词：
--       - 四个岗位都给只读：view / list / detail / export
--       - 财务主管：审批类（approve / audit / post / reverse / ...）
--       - 会计：制单类（create / update / submit / delete / edit）—— 开票权在会计岗
--       - 出纳、预算管理员：invoice 域无对应动作，只读
--   · 销售岗（SALES_MANAGER / SALES_REP）与客服岗（CRM_AGENT）：
--       只给 invoice:view + invoice:detail（能看列表与详情）；**不给**开票/编辑/作废/发送。
--   · 岗位模板同步同样的口径，保证以后「套模板新建角色」也带发票权限。
--   · 预置角色在系统租户(1)里同时是模板来源（TenantRoleInitializer 复制其授权），
--     所以本迁移按 role_code 回填**所有租户**的角色，新租户开通时也会继承。
--
-- 【幂等】角色授权按 NOT EXISTS 判重；模板用 jsonb 展开后去重追加。
-- =============================================================

-- ── ① 回填现有角色（所有租户）─────────────────────────────────────────────
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id  AS role_id,
           r.tenant_id AS tenant_id,
           p.id  AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN sys_permission p
      ON p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND (
            -- 财务四岗：按 SoD 谓词补 invoice:*
            (r.role_code IN ('FINANCE_MANAGER', 'FINANCE_ACCOUNTANT', 'FINANCE_CASHIER', 'BUDGET_ADMIN')
             AND p.permission_code LIKE 'invoice:%'
             AND (
                   -- 通用只读类：四个岗位都给
                   p.permission_code ~ ':(view|list|detail|export)$'
                   -- 财务主管：审批 / 过账 / 反冲 / 对账 / 结账
                   OR (r.role_code = 'FINANCE_MANAGER'
                       AND p.permission_code ~ ':(approve|audit|post|reverse|reconcile|close|execute|check|handleDifference)$')
                   -- 会计：制单 / 修改 / 提交 / 删除（含开票 invoice:create）
                   OR (r.role_code = 'FINANCE_ACCOUNTANT'
                       AND p.permission_code ~ ':(create|update|submit|delete|edit)$')
                 ))
            -- 销售 / 客服：只读查看，不含任何开票类动作
            OR (r.role_code IN ('SALES_MANAGER', 'SALES_REP', 'CRM_AGENT')
                AND p.permission_code IN ('invoice:view', 'invoice:detail'))
          )
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- ── ② 岗位模板：财务 / 销售 / 客服 ────────────────────────────────────────
-- 财务模板（会计口径）：13 个码 = 除 invoice:application:approve(105000) 外的全部
UPDATE sys_permission_template t
SET permission_config = (
    SELECT jsonb_agg(DISTINCT x)::text
    FROM (
        SELECT jsonb_array_elements_text(t.permission_config::jsonb) AS x
        UNION ALL SELECT unnest(ARRAY[
            '105001', '105002', '105003', '105004', '105005', '105006',
            '105007', '105008', '105009', '105010', '105011', '105012', '105013'
        ])
    ) merged
)
WHERE t.deleted = 0
  AND t.template_code = 'PRESET_FINANCE'
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';

-- 销售 / 客服模板：只加查看 + 详情
UPDATE sys_permission_template t
SET permission_config = (
    SELECT jsonb_agg(DISTINCT x)::text
    FROM (
        SELECT jsonb_array_elements_text(t.permission_config::jsonb) AS x
        UNION ALL SELECT unnest(ARRAY['105013', '105009'])
    ) merged
)
WHERE t.deleted = 0
  AND t.template_code IN ('PRESET_SALES', 'PRESET_SERVICE')
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';

-- ── ③ 自检（任一不通过则整个迁移回滚）────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    -- 3.1 会计岗必须拿到开票权（invoice:create），否则「开票属于财务」落空
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'FINANCE_ACCOUNTANT'
       AND p.permission_code = 'invoice:create';
    IF n = 0 THEN
        RAISE EXCEPTION '财务会计岗未获得 invoice:create（开票权）';
    END IF;

    -- 3.2 财务主管必须拿到发票审批，且不得持有制单类码（SoD）
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'FINANCE_MANAGER'
       AND p.permission_code = 'invoice:application:approve';
    IF n = 0 THEN
        RAISE EXCEPTION '财务主管岗未获得 invoice:application:approve';
    END IF;

    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'FINANCE_MANAGER'
       AND p.permission_code IN ('invoice:create', 'invoice:update');
    IF n > 0 THEN
        RAISE EXCEPTION '职责分离被破坏：FINANCE_MANAGER 持有 % 条发票制单类权限', n;
    END IF;

    -- 3.3 会计不得持有发票审批码（SoD）
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'FINANCE_ACCOUNTANT'
       AND p.permission_code = 'invoice:application:approve';
    IF n > 0 THEN
        RAISE EXCEPTION '职责分离被破坏：FINANCE_ACCOUNTANT 持有发票审批权限';
    END IF;

    -- 3.4 销售 / 客服必须有查看权，且不得有开票/编辑/作废
    SELECT count(DISTINCT r.id) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code IN ('SALES_MANAGER', 'SALES_REP', 'CRM_AGENT')
       AND p.permission_code = 'invoice:view';
    IF n = 0 THEN
        RAISE EXCEPTION '销售/客服岗未获得 invoice:view';
    END IF;

    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code IN ('SALES_MANAGER', 'SALES_REP', 'CRM_AGENT')
       AND p.permission_code IN ('invoice:create', 'invoice:update',
                                 'invoice:application:create', 'invoice:application:approve');
    IF n > 0 THEN
        RAISE EXCEPTION '销售/客服岗被授予了 % 条开票类权限（应只读）', n;
    END IF;

    -- 3.5 三个岗位模板都已写入对应 invoice 码
    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
     WHERE t.deleted = 0
       AND t.template_code = 'PRESET_FINANCE'
       AND e.pid IN ('105001','105002','105003','105004','105005','105006','105007',
                     '105008','105009','105010','105011','105012','105013');
    IF n < 13 THEN
        RAISE EXCEPTION 'PRESET_FINANCE 模板发票码不全：期望 13，实际 %', n;
    END IF;

    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
     WHERE t.deleted = 0
       AND t.template_code IN ('PRESET_SALES', 'PRESET_SERVICE')
       AND e.pid IN ('105013', '105009');
    IF n < 4 THEN
        RAISE EXCEPTION 'PRESET_SALES / PRESET_SERVICE 模板缺少查看码：期望 4，实际 %', n;
    END IF;
END $$;
