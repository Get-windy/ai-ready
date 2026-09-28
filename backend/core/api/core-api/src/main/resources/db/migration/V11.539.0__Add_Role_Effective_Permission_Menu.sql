-- =============================================================================
-- 有效权限总览：挂到「设置 → 系统设置」（2026-09-28 期二）
-- =============================================================================
--
-- 为什么是这个父节点（两个候选里选它，另一个是「系统（一级）→ 系统管理」）：
--
--   · 「系统」(60013) 及其子节点全部 client_type = 'system-admin' —— 那是**平台控制台**，
--     平台租户之外的前端客户端根本拿不到（client_type 是硬过滤）。
--     租户给自己角色看效果，挂在平台控制台等于谁都看不见。
--   · 「设置」(60012) → 「系统设置」(61201) 是租户侧的 client_type = 'tenant-admin' 区域，
--     已经在承载「组织架构」(80627 = views/system/department) 这类租户侧系统管理页，
--     本页（无参数、面向全租户的只读总览）同类。
--
-- 其余字段口径照抄同级兄弟节点（80620~80627）：
--   · menu_level = 0 —— **必须**。`SysMenuServiceImpl#getUserMenuByClientType` 对**普通租户**
--     只下发 menu_level = 0 的菜单（系统租户才见 0+1），错填 1/3 会让整块导航对租户消失
--     （DMS 曾经 20 条自建菜单 menu_level=3 踩过同一个坑）。
--   · module_code = 'settings' —— 与 `set:` 前缀及兄弟节点一致，供模块门判定。
--   · visible = 1 / status = 1（sys_menu 的 status 是 **1 = 启用**）/ client_type = 'tenant-admin'。
--
-- 幂等：ON CONFLICT (id) DO NOTHING，重复执行无副作用。
-- 版本号：本批为 V11.539.0（前一个已应用的是 V11.538.0）。
-- =============================================================================

INSERT INTO sys_menu (
    id, tenant_id, parent_id, menu_name, menu_code, menu_type, path, component,
    route_name, redirect, icon, sort, is_external, is_cache, visible, status,
    client_type, module_code, remark, deleted, create_time, update_time,
    display_group, link_icon, display_mode, list_path, tag_label, menu_level
) VALUES (
    80628, 0, 61201, '有效权限总览', 'set:role-effective', 1, 'set/role-effective',
    'views/system/role/effective.vue',
    'SetRoleEffective', NULL, 'SafetyOutlined', 28, 0, 1, 1, 1,
    'tenant-admin', 'settings',
    '角色/用户最终实际拥有的权限（含角色继承展开与逐条来源），只读；由角色管理列表「有效权限」按钮进入同一页面',
    0, now(), now(), 0, NULL, 0, NULL, NULL, 0
)
ON CONFLICT (id) DO NOTHING;

-- 回滚（需要时手工执行）：
--   DELETE FROM sys_menu WHERE id = 80628;
