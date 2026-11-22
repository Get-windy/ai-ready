-- 销售员（SALES_REP）补授客户跟进所需权限（2026-11-20）
--
-- 【背景】移动业务端在客户详情提交跟进：
--     POST /api/erp/md/customer/{id}/follow → md:customer:create
--   V11.694.0 给 SALES_REP 补了 md:customer 的只读三件套
--   （list / detail / view），但跟进写入口共用 md:customer:create，
--   销售员提交跟进会 403。
--
-- 【口径】只补 md:customer:create 这一个码（客户建档与跟进同码）；
--   不补 update / delete / import / export，权限层仍不允许改删客户。
--   数据范围仍由 md:customer 的既有数据权限（SALES_REP = 本人）决定，不在此放宽。
--
-- 【同步】PRESET_SALES 权限模板一并补齐。
-- =============================================================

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
      ON p.permission_code = 'md:customer:create'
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
          AND p.permission_code = 'md:customer:create'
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
    -- 1. 每个 SALES_REP 角色都必须拿到 md:customer:create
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
              AND p.permission_code = 'md:customer:create'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 SALES_REP 角色没有 md:customer:create', n;
    END IF;

    -- 2. PRESET_SALES 模板必须包含 md:customer:create
    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id::text = e.pid
     WHERE t.deleted = 0
       AND t.template_code = 'PRESET_SALES'
       AND p.permission_code = 'md:customer:create';
    IF n = 0 THEN
        RAISE EXCEPTION 'PRESET_SALES 模板缺少 md:customer:create';
    END IF;
END $$;
