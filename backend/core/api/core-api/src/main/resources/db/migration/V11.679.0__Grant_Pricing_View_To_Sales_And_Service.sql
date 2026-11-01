-- 标准取价接口权限补授（2026-11-01）
--
-- 【背景】AI 与人类改为共用标准接口后，取价走 GET /api/erp/pricing/resolve，
--   守卫权限是 pricing:price:view（id 117007）。V11.528.0 的业务员/客服谓词只覆盖
--   sale:/crm: 前缀，没有把这个只读取价码带进来 ⇒ 业务员/客服调用标准取价接口会 403。
--   人类报价同样需要看价，因此按岗位补授，而不是给 AI 单独开口子。
--
-- 【口径】销售主管 / 业务员 / 客服专员：只补只读的 pricing:price:view；
--   不补改价、配置类权限。岗位模板同步，保证以后套模板建角色也带取价权。

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id) AS rn
    FROM sys_role r
    JOIN sys_permission p ON p.permission_code = 'pricing:price:view' AND p.deleted = 0 AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code IN ('SALES_MANAGER', 'SALES_REP', 'CRM_AGENT')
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
        UNION ALL SELECT '117007'
    ) merged
)
WHERE t.deleted = 0
  AND t.template_code IN ('PRESET_SALES', 'PRESET_SERVICE')
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(DISTINCT r.id) INTO n
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.deleted = 0
       AND r.role_code IN ('SALES_MANAGER', 'SALES_REP', 'CRM_AGENT')
       AND p.permission_code = 'pricing:price:view';
    IF n = 0 THEN
        RAISE EXCEPTION '销售/客服岗未获得 pricing:price:view';
    END IF;

    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
     WHERE t.deleted = 0
       AND t.template_code IN ('PRESET_SALES', 'PRESET_SERVICE')
       AND e.pid = '117007';
    IF n < 2 THEN
        RAISE EXCEPTION 'PRESET_SALES/PRESET_SERVICE 模板缺少 pricing:price:view，实际 %', n;
    END IF;
END $$;
