-- 销售员补授 ERP 客户档案只读权限（2026-11-20）
--
-- 【背景】外链同步平台（ql361）把客户主数据同步进 biz_party，而不是 crm_customer。
--   移动管理端/移动业务端的客户列表与详情已改接：
--     GET /api/erp/md/customer/page   → md:customer:list
--     GET /api/erp/md/customer/{id}   → md:customer:detail
--     GET /api/erp/md/customer/search → md:customer:view
--   V11.528.0 给 SALES_REP 的谓词只有 sale:%（本轮另补了 crm:%），不含 md:%，
--   销售员打开客户页会 403。
--
-- 【口径】只补这三个只读权限；不给新增/编辑/删除/导出。
--   数据范围仍由 md:customer 的既有数据权限（SALES_REP = 本人）决定，不在本迁移放宽。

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
      ON p.permission_code IN ('md:customer:list', 'md:customer:detail', 'md:customer:view')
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

-- PRESET_SALES 模板同步（权限 id 的 JSON 数组）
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
          AND p.permission_code IN ('md:customer:list', 'md:customer:detail', 'md:customer:view')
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
              AND p.permission_code = 'md:customer:list'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 SALES_REP 角色没有 md:customer:list', n;
    END IF;

    -- 只读口径：不得混入写/删除权限
    SELECT count(*) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code = 'SALES_REP'
       AND p.permission_code LIKE 'md:customer:%'
       AND p.permission_code !~ ':(list|detail|view)$';
    IF n > 0 THEN
        RAISE EXCEPTION 'SALES_REP 被授予了 % 条 md:customer 写权限', n;
    END IF;
END $$;
