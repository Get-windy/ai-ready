-- ══════════════════════════════════════════════════════════════════════════════
-- 接单员（ORDER_TAKER）补充只读能力
--
-- 背景：接单闭环除了商品/库存/客户/订单/到货，还需要选择供应商与物流公司、
--       查看配送任务与轨迹。这些是租户级只读能力，补进同一岗位角色。
--
-- 不补 system:feedback:*：该权限族归属 system 模块（平台专属），
-- 租户级预置角色不得持有（V11.528.0 硬规则①）。人工接管创建走
-- POST /api/feedback/submit（登录即可），不依赖这两个码。
-- ══════════════════════════════════════════════════════════════════════════════

INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time, create_by)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id,
       p.id,
       r.tenant_id,
       now(),
       1
FROM sys_role r
JOIN sys_permission p
  ON p.deleted = 0
 AND p.status = 0
WHERE r.deleted = 0
  AND r.role_code = 'ORDER_TAKER'
  AND p.permission_code IN (
        'supplier:list',
        'party:view',
        'dms:task:list',
        'dms:task:detail',
        'dms:tracking:detail'
  )
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission x
       WHERE x.role_id = r.id
         AND x.permission_id = p.id
  );

-- 自检：每个接单员都必须持有上述 5 个只读权限码
DO $$
DECLARE
    missing text;
BEGIN
    SELECT string_agg(r.tenant_id::text || ':' || v.code, ', ')
      INTO missing
      FROM sys_role r
      CROSS JOIN (VALUES
          ('supplier:list'),
          ('party:view'),
          ('dms:task:list'),
          ('dms:task:detail'),
          ('dms:tracking:detail')
      ) AS v(code)
     WHERE r.deleted = 0
       AND r.role_code = 'ORDER_TAKER'
       AND NOT EXISTS (
           SELECT 1
             FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p.deleted = 0
              AND p.permission_code = v.code
       );
    IF missing IS NOT NULL THEN
        RAISE EXCEPTION '接单员角色缺少只读扩展权限: %', missing;
    END IF;
    RAISE NOTICE '接单员只读扩展权限补齐完成';
END $$;
