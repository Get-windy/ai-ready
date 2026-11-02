-- ══════════════════════════════════════════════════════════════════════════════
-- 预置角色：接单员（ORDER_TAKER）
--
-- 用途：AI 客服接单与人工接单共用的业务岗位角色。
--   · 客户 / 商品 / 库存 / 价格：只读查询
--   · 销售订单：创建草稿、详情、列表、状态/增量查询
--   · 到货/入库：入库单列表、详情、明细
--   · doc:view-others：到货单通常由采购员创建，接单岗需要看到（仅非草稿；不含他人草稿）
--
-- 不授予：审批、收付款、删除、商品/客户写操作。
--
-- 注：这是业务岗位角色，不是 AI 专用系统；人类接单员同样可以分配。
--     预置角色（is_system=1）受保护，租户管理员可在其之上另建角色。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 为所有现存租户创建“接单员”角色 ─────────────────────────────────────
-- 系统租户（tenant_id=1）的这套行同时作为新租户开通时的复制模板，
-- 由 TenantRoleInitializer 按 scope='TENANT' + is_system=1 自动复制。
INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role) + ROW_NUMBER() OVER (ORDER BY t.id),
       t.id,
       'ORDER_TAKER',
       '接单员',
       NULL,
       'TENANT',
       0,
       0,
       0,
       1,
       now(),
       now(),
       35,
       '接单岗：客户/商品/库存/价格查询 + 销售订单草稿 + 到货查询；不含审批、收付款、删除'
FROM sys_tenant t
WHERE t.deleted = 0
  AND NOT EXISTS (
      SELECT 1 FROM sys_role r
       WHERE r.tenant_id = t.id
         AND r.role_code = 'ORDER_TAKER'
         AND r.deleted = 0
  );

-- ── ② 授权：按权限码解析 id，逐租户补齐（幂等）────────────────────────────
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
        'erp:product:list',
        'erp:product:view',
        'stock:detail',
        'pricing:price:view',
        'md:customer:list',
        'md:customer:detail',
        'sale:order:create',
        'sale:order:detail',
        'sale:order:list',
        'purchase:inbound:list',
        'purchase:inbound:detail',
        'wms:warehouse:view',
        'doc:view-others'
  )
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission x
       WHERE x.role_id = r.id
         AND x.permission_id = p.id
  );

-- ── ③ 单据类型授权：与现有租户级预置角色同口径（5 个值域）────────────────
-- 前端路由对 meta.billType 是 fail-closed，缺了会直接跳 403（见 V11.536.0）。
SELECT setval('sys_role_bill_type_id_seq',
              GREATEST((SELECT COALESCE(MAX(id), 0) FROM sys_role_bill_type), 1));

INSERT INTO sys_role_bill_type
    (role_id, bill_type, permission_level, tenant_id, created_by, create_time, update_time)
SELECT r.id, v.bt, 3, r.tenant_id, NULL, now(), now()
FROM sys_role r
CROSS JOIN (VALUES ('504'), ('601'), ('604'), ('801'), ('802')) AS v(bt)
WHERE r.deleted = 0
  AND r.role_code = 'ORDER_TAKER'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_bill_type x
       WHERE x.role_id = r.id
         AND x.bill_type = v.bt
  );

-- ── ④ 自检（任一不通过则整个迁移回滚）────────────────────────────────────
DO $$
DECLARE
    missing_role text;
    missing_perm text;
    missing_bt   text;
    perm_count   integer;
BEGIN
    -- 4.1 每个未删除租户都必须有接单员
    SELECT string_agg(t.id::text, ', ')
      INTO missing_role
      FROM sys_tenant t
     WHERE t.deleted = 0
       AND NOT EXISTS (
           SELECT 1 FROM sys_role r
            WHERE r.tenant_id = t.id
              AND r.role_code = 'ORDER_TAKER'
              AND r.deleted = 0
       );
    IF missing_role IS NOT NULL THEN
        RAISE EXCEPTION '以下租户缺少接单员角色: %', missing_role;
    END IF;

    -- 4.2 每个接单员都必须持有全部 13 个权限码
    SELECT string_agg(r.tenant_id::text || ':' || v.code, ', ')
      INTO missing_perm
      FROM sys_role r
      CROSS JOIN (VALUES
          ('erp:product:list'), ('erp:product:view'), ('stock:detail'),
          ('pricing:price:view'), ('md:customer:list'), ('md:customer:detail'),
          ('sale:order:create'), ('sale:order:detail'), ('sale:order:list'),
          ('purchase:inbound:list'), ('purchase:inbound:detail'),
          ('wms:warehouse:view'), ('doc:view-others')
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
    IF missing_perm IS NOT NULL THEN
        RAISE EXCEPTION '接单员角色缺少权限码: %', missing_perm;
    END IF;

    -- 4.3 每个接单员都必须持有 5 个单据类型
    SELECT string_agg(r.tenant_id::text || ':' || v.bt, ', ')
      INTO missing_bt
      FROM sys_role r
      CROSS JOIN (VALUES ('504'), ('601'), ('604'), ('801'), ('802')) AS v(bt)
     WHERE r.deleted = 0
       AND r.role_code = 'ORDER_TAKER'
       AND NOT EXISTS (
           SELECT 1 FROM sys_role_bill_type x
            WHERE x.role_id = r.id
              AND x.bill_type = v.bt
       );
    IF missing_bt IS NOT NULL THEN
        RAISE EXCEPTION '接单员角色缺少单据类型: %', missing_bt;
    END IF;

    SELECT count(*) INTO perm_count
      FROM sys_role_permission rp
      JOIN sys_role r ON r.id = rp.role_id
     WHERE r.deleted = 0 AND r.role_code = 'ORDER_TAKER';

    RAISE NOTICE '接单员角色就绪：角色数=%，权限授权行=%',
        (SELECT count(*) FROM sys_role WHERE deleted = 0 AND role_code = 'ORDER_TAKER'),
        perm_count;
END $$;
