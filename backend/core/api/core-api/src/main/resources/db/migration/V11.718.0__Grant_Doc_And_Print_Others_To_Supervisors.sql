-- 主管类角色：查看/修改他人单据 + 打印他人单据
--
-- 背景：默认口径是「只能动自己经手的单据」。销售主管、客服主管（当前对应 CRM_AGENT
-- 客服专员角色）日常需要处理组员的订单，因此显式放开归属限制。
--
-- 只放开「归属」维度，不放开功能维度之外的能力：
--   · 打印：print:format:view（基础）+ print:draft（草稿）+ print:others（他人）
--   · 查看：doc:view-others（非草稿）+ doc:draft:view-others（草稿）
--   · 修改：doc:draft:edit-others（他人草稿）；非草稿修改仍由 sale:order:update + 状态机控制
--   · 客服角色补 sale:order:view/update（此前没有，无法处理订单）
-- =============================================================

WITH grants(role_code, permission_code) AS (
    VALUES
        ('TENANT_ADMIN',   'print:others'),
        ('TENANT_ADMIN',   'doc:view-others'),
        ('TENANT_ADMIN',   'doc:draft:view-others'),
        ('TENANT_ADMIN',   'doc:draft:edit-others'),
        ('TENANT_MANAGER', 'print:others'),
        ('TENANT_MANAGER', 'doc:view-others'),
        ('TENANT_MANAGER', 'doc:draft:view-others'),
        ('TENANT_MANAGER', 'doc:draft:edit-others'),
        ('SALES_MANAGER',  'print:others'),
        ('SALES_MANAGER',  'doc:view-others'),
        ('SALES_MANAGER',  'doc:draft:view-others'),
        ('SALES_MANAGER',  'doc:draft:edit-others'),
        ('CRM_AGENT',      'print:others'),
        ('CRM_AGENT',      'doc:view-others'),
        ('CRM_AGENT',      'doc:draft:view-others'),
        ('CRM_AGENT',      'doc:draft:edit-others'),
        ('CRM_AGENT',      'sale:order:view'),
        ('CRM_AGENT',      'sale:order:update')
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
    JOIN grants g ON g.role_code = r.role_code
    JOIN sys_permission p ON p.permission_code = g.permission_code
                         AND p.deleted = 0 AND p.status = 0
    WHERE r.deleted = 0
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 自检：上述角色在每个租户下都必须拿到 print:others（没有该角色的租户不受影响）
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n
      FROM sys_role r
     WHERE r.deleted = 0
       AND r.role_code IN ('TENANT_ADMIN', 'TENANT_MANAGER', 'SALES_MANAGER', 'CRM_AGENT')
       AND NOT EXISTS (
           SELECT 1
             FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p.permission_code = 'print:others'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个主管类角色没有 print:others', n;
    END IF;
END $$;
