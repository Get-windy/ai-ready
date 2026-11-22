-- 客服工作台菜单（交易 → 商城管理 → 客户会话）
--
-- 页面：frontend/apps/pc-admin/src/views/mall/chat/index.vue
-- 路由：dynamicRoutes.ts 已登记 'mall/chat' / 'mall/chat/index'
-- 接口：/api/erp/mall/chat/**（权限码 mall:chat:list / reply / rule，见 V11.707.0）
--
-- 说明：菜单按 sys_role_menu 下发（selectMenusByUserId 的 INNER JOIN 口径），
-- 因此除了插菜单本身，还要把它挂到「已持有聊天权限的角色」上，二者不能只做一半。
-- =============================================================

INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type, remark,
                      biz_flow_tag, display_group, link_icon, display_mode, list_path, tag_label,
                      menu_level, module_code)
VALUES
 (80480, 0, 61509, 0, now(), now(),
  '客户会话', 'mall:chat', 1, 'mall/chat', 'views/mall/chat/index.vue', NULL, NULL,
  NULL, 106, 0, 1, 1, 1, 'tenant-admin', '买家/人工/AI 同一窗口；含 AI 应答规则',
  NULL, 0, NULL, 0, NULL, NULL, 0, 'trade')
ON CONFLICT (id) DO NOTHING;

-- 挂到与聊天权限一致的角色集合上；已有则不重复插入
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_menu
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           row_number() OVER (ORDER BY r.id) AS rn
    FROM sys_role r
    WHERE r.deleted = 0
      AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN', 'SALES_REP', 'ORDER_TAKER')
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_menu rm
          WHERE rm.role_id = r.id AND rm.menu_id = 80480 AND rm.deleted = 0
      )
)
INSERT INTO sys_role_menu (id, role_id, menu_id, tenant_id, create_time, deleted)
SELECT base.max_id + pairs.rn, pairs.role_id, 80480, pairs.tenant_id, now(), 0
FROM pairs CROSS JOIN base;
