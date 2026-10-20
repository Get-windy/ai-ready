-- =============================================================================
-- 打印管理 · 模板设计器菜单与权限
-- V11.659.0 · 2026-10-20
--
-- 【背景】打印模板已支持 DOC / 标签多场景与 PAGE / LABEL 两种模式，设计器页面
--   （views/printing/designer/index.vue）在磁盘上已存在，但 61205「打印管理」
--   下一直没有入口（V11.428.0 只登记了模板/链路/客户端/任务四个叶子）。
--
-- 【号段核对】（2026-10-20）
--   · 菜单 id：81000~81015 已被 V11.428.0 占用，81016 已被 V11.487.0 占用，
--     81017 在本迁移前无占用（grep 全量 migration 无命中）；
--   · 权限 id：116000~116062 已被 V11.465.0 占用，116070/116071 空闲；
--   · 角色关联 id：9660000 起的打印域关联已用到 9660061，9660700/9660701 空闲。
--
-- 【字段口径】与 V11.428.0 的打印菜单保持一致：
--   tenant_id=0 / client_type='tenant-admin' / menu_type=1（叶子）/ visible=1 /
--   status=1（本项目 sys_menu 是 1=启用）/ menu_level=0 / display_mode=0。
--
-- 【幂等】菜单 ON CONFLICT (id) DO NOTHING；权限与角色关联走 NOT EXISTS。
-- =============================================================================

INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type,
                      remark, biz_flow_tag, display_group, display_mode, menu_level)
VALUES (81017, 0, 61205, 0, now(), now(),
        '模板设计器', 'set:print-designer', 1, 'printing/designer',
        'views/printing/designer/index.vue', '', '',
        'HighlightOutlined', 6, 0, 1, 1, 1, 'tenant-admin',
        '', '', 0, 0, 0)
ON CONFLICT (id) DO NOTHING;

-- ── 设计器权限码 ──────────────────────────────────────────────────────────────
-- 设计器读模板/场景：printing:designer:view；保存/另存/发布等写操作：printing:designer:edit。
-- 与既有 print:template:* 并存：模板 CRUD 仍校验 print:template:*，
-- 设计器页面的按钮级权限用这两个前端码（页面入口权限由菜单本身控制）。
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0
FROM (VALUES
 (116070, '打印模板设计器查看', 'printing:designer:view', '/api/v2/print/templates', 'GET', 1270),
 (116071, '打印模板设计器编辑', 'printing:designer:edit', '/api/v2/print/templates/{id}', 'PUT', 1271)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 超管角色必须关联，否则平台管理员进设计器后按钮不可用。
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT v.id, 1, p.id, 1, now()
FROM (VALUES
 (9660700, 'printing:designer:view'),
 (9660701, 'printing:designer:edit')
) AS v(id, code)
JOIN sys_permission p ON p.permission_code = v.code
WHERE NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);
