-- 销售员（SALES_REP）补授 CRM 域权限（2026-11-20）
--
-- 【背景】移动业务端（frontend/apps/mobile-sales）给销售/业务人员提供客户、跟进、
--   商机、报价、合同、拜访等能力。这些端点的守卫权限都在 crm: 前缀下，而 V11.528.0
--   给 SALES_REP 的授权谓词只有 `sale:%`（销售主管才是 `sale:% OR crm:%`），
--   导致销售员登录移动业务端后打开客户/跟进/商机/报价/拜访全部 403。
--
-- 【口径】按岗位补最小可用集，与 CRM_AGENT 的既有口径保持一致：
--   crm:% 中排除审批/过账/冲销/删除类（approve|audit|post|reverse|delete）。
--   不补 finance:*（收款单无业务员归属过滤，放开会暴露全租户收款数据）。
--   移动端本身不提供删除入口，排除 delete 不影响业务。
--
-- 【同步】PRESET_SALES 权限模板一并补齐，保证以后按模板新建的销售员角色也带 CRM 权。

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN sys_permission p
      ON p.permission_code LIKE 'crm:%'
     AND p.permission_code !~ ':(approve|audit|post|reverse|delete)$'
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code = 'SALES_REP'
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 岗位模板同步（permission_config 为权限 id 的 JSON 数组）
UPDATE sys_permission_template t
SET permission_config = (
    SELECT jsonb_agg(DISTINCT x)::text
    FROM (
        SELECT jsonb_array_elements_text(t.permission_config::jsonb) AS x
        UNION ALL
        SELECT p.id::text
        FROM sys_permission p
        WHERE p.deleted = 0
          AND p.status = 0
          AND p.permission_code LIKE 'crm:%'
          AND p.permission_code !~ ':(approve|audit|post|reverse|delete)$'
    ) merged
)
WHERE t.deleted = 0
  AND t.template_code = 'PRESET_SALES'
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';

DO $$
DECLARE
    n int;
BEGIN
    -- 1. 每个 SALES_REP 角色都必须拿到至少一条 CRM 查看权
    SELECT count(*) INTO n
      FROM sys_role r
     WHERE r.deleted = 0
       AND r.role_code = 'SALES_REP'
       AND NOT EXISTS (
           SELECT 1
             FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p.deleted = 0
              AND p.permission_code LIKE 'crm:%'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 SALES_REP 角色没有任何 CRM 权限', n;
    END IF;

    -- 2. 不得混入审批/删除类（职责分离）
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'SALES_REP'
       AND p.permission_code LIKE 'crm:%'
       AND p.permission_code ~ ':(approve|audit|post|reverse|delete)$';
    IF n > 0 THEN
        RAISE EXCEPTION 'SALES_REP 被授予了 % 条 CRM 审批/删除类权限', n;
    END IF;

    -- 3. PRESET_SALES 模板必须包含 crm:customer:list
    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id::text = e.pid
     WHERE t.deleted = 0
       AND t.template_code = 'PRESET_SALES'
       AND p.permission_code = 'crm:customer:list';
    IF n = 0 THEN
        RAISE EXCEPTION 'PRESET_SALES 模板缺少 crm:customer:list';
    END IF;
END $$;
