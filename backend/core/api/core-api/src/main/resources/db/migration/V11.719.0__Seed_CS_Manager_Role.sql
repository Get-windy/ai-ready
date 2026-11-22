-- 新增「客服主管」角色，并把 718 误授给「客服专员（CRM_AGENT）」的他人单据权限收回
--
-- 口径（用户 2026-11-21 明确）：
--   · 客服主管 = 独立角色 CS_MANAGER，不与客服专员共用；
--   · 客服专员（CRM_AGENT）不再持有 print:others / doc:* / sale:order:* 这几项扩张权限。
--
-- 新角色的权限 = 同租户 CRM_AGENT 的现有权限 + 以下几项主管能力：
--   print:format:view / print:draft / print:others
--   doc:view-others / doc:draft:view-others / doc:draft:edit-others
--   sale:order:view / sale:order:update
-- =============================================================

-- 1) 收回 718 给 CRM_AGENT 加的扩张权限
DELETE FROM sys_role_permission rp
USING sys_role r, sys_permission p
WHERE rp.role_id = r.id
  AND rp.permission_id = p.id
  AND r.role_code = 'CRM_AGENT'
  AND r.deleted = 0
  AND p.permission_code IN (
      'print:others',
      'doc:view-others',
      'doc:draft:view-others',
      'doc:draft:edit-others',
      'sale:order:view',
      'sale:order:update'
  );

-- 2) 为已有客服专员的租户创建「客服主管」角色
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role
),
tenants AS (
    SELECT DISTINCT r.tenant_id,
           row_number() OVER (ORDER BY r.tenant_id) AS rn
    FROM sys_role r
    WHERE r.deleted = 0
      AND r.role_code = 'CRM_AGENT'
      AND NOT EXISTS (
          SELECT 1 FROM sys_role s
          WHERE s.tenant_id = r.tenant_id
            AND s.role_code = 'CS_MANAGER'
            AND s.deleted = 0
      )
)
INSERT INTO sys_role (id, tenant_id, deleted, create_time, update_time,
                      role_code, role_name, role_type, scope, data_scope,
                      parent_id, sort, status, remark, is_system)
SELECT base.max_id + t.rn, t.tenant_id, 0, now(), now(),
       'CS_MANAGER', '客服主管', NULL, 'TENANT', 0,
       NULL, 37, 0,
       '客服主管：处理组员订单（查看/修改他人单据、打印他人单据）与日常客服管理', 1
FROM tenants t CROSS JOIN base;

-- 3) 复制同租户 CRM_AGENT 的现有权限
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT mgr.id AS role_id,
           mgr.tenant_id AS tenant_id,
           rp.permission_id AS permission_id,
           row_number() OVER (ORDER BY mgr.id, rp.permission_id) AS rn
    FROM sys_role mgr
    JOIN sys_role agent
      ON agent.tenant_id = mgr.tenant_id
     AND agent.role_code = 'CRM_AGENT'
     AND agent.deleted = 0
    JOIN sys_role_permission rp ON rp.role_id = agent.id
    WHERE mgr.deleted = 0
      AND mgr.role_code = 'CS_MANAGER'
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission x
          WHERE x.role_id = mgr.id AND x.permission_id = rp.permission_id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 4) 追加主管能力
WITH grants(permission_code) AS (
    VALUES
        ('print:format:view'),
        ('print:draft'),
        ('print:others'),
        ('doc:view-others'),
        ('doc:draft:view-others'),
        ('doc:draft:edit-others'),
        ('sale:order:view'),
        ('sale:order:update')
),
base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN grants g ON TRUE
    JOIN sys_permission p ON p.permission_code = g.permission_code
                         AND p.deleted = 0 AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code = 'CS_MANAGER'
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 5) 自检
DO $$
DECLARE
    n int;
BEGIN
    -- 每个客服主管角色都必须有 print:others
    SELECT count(*) INTO n
      FROM sys_role r
     WHERE r.deleted = 0 AND r.role_code = 'CS_MANAGER'
       AND NOT EXISTS (
           SELECT 1 FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id AND p.permission_code = 'print:others'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 CS_MANAGER 缺少 print:others', n;
    END IF;

    -- 客服专员不得再持有这些扩张权限
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'CRM_AGENT'
       AND p.permission_code IN ('print:others', 'doc:view-others',
                                 'doc:draft:view-others', 'doc:draft:edit-others');
    IF n > 0 THEN
        RAISE EXCEPTION 'CRM_AGENT 仍持有 % 条他人单据权限', n;
    END IF;
END $$;
