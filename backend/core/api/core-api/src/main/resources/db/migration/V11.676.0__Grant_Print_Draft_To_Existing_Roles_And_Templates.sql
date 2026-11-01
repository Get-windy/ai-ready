-- 草稿单打印默认开启（2026-10-31）
--
-- print:draft（id 91575）与基础打印权一样，属于既有能力，不应因新增限制而默认关闭：
--   · 现有全部角色补授；
--   · 现有有效权限模板补进 permission_config，保证以后通过模板建角色也默认有。
-- 他人单据的 print:others / doc:export-others 仍不默认授予。

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id) AS rn
    FROM sys_role r
    JOIN sys_permission p ON p.permission_code = 'print:draft'
    WHERE r.deleted = 0
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

UPDATE sys_permission_template t
SET permission_config = (
    SELECT jsonb_agg(DISTINCT x)::text
    FROM (
        SELECT jsonb_array_elements_text(t.permission_config::jsonb) AS x
        UNION ALL SELECT '91575'
    ) merged
)
WHERE t.deleted = 0
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';
