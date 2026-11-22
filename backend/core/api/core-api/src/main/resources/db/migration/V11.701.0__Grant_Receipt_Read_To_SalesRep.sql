-- 销售员（SALES_REP）补授收款单只读权限（2026-11-20）
--
-- 【背景】移动业务端「回款/收款」页面调用：
--     GET /api/erp/receipt/page            → finance:receipt:list
--     GET /api/erp/receipt/{id}            → finance:receipt:detail
--     GET /api/erp/receipt/order/{orderId} → finance:receipt:detail
--   V11.528.0 给 SALES_REP 的授权谓词只有 `sale:%`（销售主管才是 `sale:% OR crm:%`），
--   不含 finance:*，销售员打开回款页会 403。
--
-- 【口径】只补这两个只读码；不补 create/update/submit/approve/delete/cancel/complete，
--   权限层不放开任何写操作。数据范围不靠权限码，而由
--   ReceiptServiceImpl#applyDocOwnershipScope 保证：
--     销售员只返回 create_by = 本人 或 sales_person_id = 本人（以及 create_by 为空的历史单据）；
--     管理员（超管/租户超管）持有 doc:view-others + doc:draft:view-others，
--     列表不追加任何条件，仍可看全租户，不受本迁移影响。
--
-- 【同步】PRESET_SALES 权限模板一并补齐，保证以后按模板新建的销售员角色也带这两个码。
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
      ON p.permission_code IN ('finance:receipt:list', 'finance:receipt:detail')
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
          AND p.permission_code IN ('finance:receipt:list', 'finance:receipt:detail')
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
    -- 1. 每个 SALES_REP 角色都必须拿到列表权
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
              AND p.permission_code = 'finance:receipt:list'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 SALES_REP 角色没有 finance:receipt:list', n;
    END IF;

    -- 2. 每个 SALES_REP 角色都必须拿到详情权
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
              AND p.permission_code = 'finance:receipt:detail'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 SALES_REP 角色没有 finance:receipt:detail', n;
    END IF;

    -- 3. PRESET_SALES 模板必须包含两个只读码
    SELECT count(*) INTO n
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id::text = e.pid
     WHERE t.deleted = 0
       AND t.template_code = 'PRESET_SALES'
       AND p.permission_code IN ('finance:receipt:list', 'finance:receipt:detail');
    IF n < 2 THEN
        RAISE EXCEPTION 'PRESET_SALES 模板缺少收款单只读权限：期望 2，实际 %', n;
    END IF;
END $$;
