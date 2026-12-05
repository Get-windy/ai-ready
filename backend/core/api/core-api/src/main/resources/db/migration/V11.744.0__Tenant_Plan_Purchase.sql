-- ══════════════════════════════════════════════════════════════════════════════
-- 租户档位购买/换挡（基础版 / 专业版 / 企业版）
--
-- 2026-12-05 用户口径：PC 首页顶栏显示当前租户档位，下拉进入「购买/换挡」页；
-- 页面展示当前档位用量、剩余时间、各档位介绍与购买入口。
--
-- 本迁移：
--   ① 建 tenant_plan_order（线下确认 / 在线支付共用）；
--   ② 新增「设置 → 系统配置 → 套餐与续费」菜单（80629）；
--   ③ 新增权限码 set:tenant-plan:view/purchase/confirm/refund；
--   ④ 授予超管全部、租户管理员查看/购买。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS tenant_plan_order (
    id                 BIGINT PRIMARY KEY,
    tenant_id          BIGINT       NOT NULL,
    deleted            INTEGER      NOT NULL DEFAULT 0,
    order_no           VARCHAR(64)  NOT NULL,
    from_level         VARCHAR(50),
    to_level           VARCHAR(50)  NOT NULL,
    price              BIGINT       NOT NULL DEFAULT 0,   -- 分
    years              INTEGER      NOT NULL DEFAULT 1,
    pay_mode           VARCHAR(20)  NOT NULL DEFAULT 'OFFLINE',
    channel            VARCHAR(20),
    payment_request_id BIGINT,
    status             INTEGER      NOT NULL DEFAULT 0,   -- 0待支付 1已支付 2已取消 3已拒绝 4退款中 5已退款
    requested_by       BIGINT,
    confirmed_by       BIGINT,
    confirmed_time     TIMESTAMP,
    remark             VARCHAR(500),
    create_time        TIMESTAMP    DEFAULT now(),
    update_time        TIMESTAMP    DEFAULT now(),
    create_by          BIGINT,
    update_by          BIGINT,
    version            INTEGER      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_plan_order_no
    ON tenant_plan_order (order_no) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_tenant_plan_order_tenant
    ON tenant_plan_order (tenant_id, status) WHERE deleted = 0;
COMMENT ON TABLE tenant_plan_order IS '租户档位购买/换挡订单';

-- ── 菜单：设置 → 系统配置 → 套餐与续费 ───────────────────────────────────────
INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type,
                      remark, biz_flow_tag, display_group, display_mode, menu_level, module_code)
VALUES
    (80629, 0, 61201, 0, now(), now(),
     '套餐与续费', 'set:tenant-plan', 1, 'set/tenant-plan', 'views/set/tenant-plan/index.vue',
     'SetTenantPlan', '', 'CrownOutlined', 9, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 0, 'settings')
ON CONFLICT (id) DO NOTHING;

-- ── 权限码 ───────────────────────────────────────────────────────────────────
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status, module_code)
SELECT v.id, 1, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'settings'
FROM (VALUES
    (921006::BIGINT, '租户套餐查看', 'set:tenant-plan:view',     '/api/tenant-plan', 'GET',  960),
    (921007::BIGINT, '租户套餐购买', 'set:tenant-plan:purchase', '/api/tenant-plan/purchase', 'POST', 961),
    (921008::BIGINT, '租户套餐确认', 'set:tenant-plan:confirm',  '/api/tenant-plan/orders/{id}/confirm', 'POST', 962),
    (921009::BIGINT, '租户套餐退款', 'set:tenant-plan:refund',   '/api/tenant-plan/orders/{id}/refund', 'POST', 963)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 超管：全部
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY p.id),
       1, p.id, 1, now()
  FROM sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE p.permission_code LIKE 'set:tenant-plan:%' AND p.deleted = 0
   AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- 租户管理员：查看 / 购买
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY r.id, p.id),
       r.id, p.id, r.tenant_id, now()
  FROM sys_role r
  CROSS JOIN sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE r.deleted = 0 AND r.role_code = 'TENANT_ADMIN'
   AND p.deleted = 0
   AND p.permission_code IN ('set:tenant-plan:view', 'set:tenant-plan:purchase')
   AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_id = r.id AND rp.permission_id = p.id);

-- ── 自检 ─────────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM sys_menu WHERE id = 80629 AND deleted = 0) THEN
        RAISE EXCEPTION '套餐与续费菜单 80629 未登记';
    END IF;
    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'set:tenant-plan:%';
    IF n <> 4 THEN
        RAISE EXCEPTION '租户套餐权限码应为 4 条，实际 %', n;
    END IF;
END $$;
