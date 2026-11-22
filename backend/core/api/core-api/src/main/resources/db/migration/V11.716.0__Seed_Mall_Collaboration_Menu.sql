-- 跨租户协作菜单（交易 → 商城管理 → 跨租户协作）
-- 页面：frontend/apps/pc-admin/src/views/mall/collaboration/index.vue
-- 接口：/api/tenant-links、/api/cross-tenant、/api/channel-routing（权限码 party:link:*）
-- =============================================================

INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type, remark,
                      biz_flow_tag, display_group, link_icon, display_mode, list_path, tag_label,
                      menu_level, module_code)
VALUES
 (80481, 0, 61509, 0, now(), now(),
  '跨租户协作', 'mall:collaboration', 1, 'mall/collaboration', 'views/mall/collaboration/index.vue',
  NULL, NULL, NULL, 107, 0, 1, 1, 1, 'tenant-admin',
  '共享协议 / 协同管道 / 检测报告 / 渠道授权 / 订单路由 / 串货告警',
  NULL, 0, NULL, 0, NULL, NULL, 0, 'trade')
ON CONFLICT (id) DO NOTHING;

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_menu
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           row_number() OVER (ORDER BY r.id) AS rn
    FROM sys_role r
    WHERE r.deleted = 0
      AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN',
                          'SALES_REP', 'ORDER_TAKER')
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_menu rm
          WHERE rm.role_id = r.id AND rm.menu_id = 80481 AND rm.deleted = 0
      )
)
INSERT INTO sys_role_menu (id, role_id, menu_id, tenant_id, create_time, deleted)
SELECT base.max_id + pairs.rn, pairs.role_id, 80481, pairs.tenant_id, now(), 0
FROM pairs CROSS JOIN base;
