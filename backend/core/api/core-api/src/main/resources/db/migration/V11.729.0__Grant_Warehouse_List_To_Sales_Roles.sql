-- 销售岗补授 ERP 仓库只读列表（移动端开单需要选发货仓库）
--
-- 【背景】移动业务端「新建销售订单」要用 GET /api/erp/warehouse/list
--   （WarehouseController:58，守卫 wms:list）选 erp_warehouse.id 作为 warehouse_id。
--   V11.528.0 给 SALES_REP / SALES_MANAGER 的授权谓词只有 sale:%（销售主管另加 crm:%），
--   不含 wms:list，导致销售岗在手机端（以及 PC 销售订单表单）仓库下拉为空。
--
-- 【口径】只补 wms:list 这一条只读列表权限；
--   不授予 wms:create/update/delete，也不改仓库维度数据权限（仍按既有 warehouse 数据范围收敛）。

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
      ON p.permission_code = 'wms:list'
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code IN ('SALES_REP', 'SALES_MANAGER')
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
          AND p.permission_code = 'wms:list'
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
       AND r.role_code IN ('SALES_REP', 'SALES_MANAGER')
       AND NOT EXISTS (
           SELECT 1
             FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p.deleted = 0
              AND p.permission_code = 'wms:list'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个销售角色没有 wms:list', n;
    END IF;
END $$;
