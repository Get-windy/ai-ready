-- 他人单据导出权限（2026-10-31）
--
-- 导出是「把数据带走」，比在线查看更敏感，因此与 doc:view-others 分开授权：
--   · 默认只能导出自己经手（create_by = 当前用户）或 create_by 为空的历史单据；
--   · 授予 doc:export-others 后，导出范围才跟随查看范围放开到他人单据。
--
-- 注意：即使拥有 doc:export-others，仍然要能「看到」他人单据（doc:view-others /
-- doc:draft:view-others）才会出现在导出行里 —— 导出不越过查看边界。

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91579, 1, 0, 0, now(), now(), '他人单据导出', 'doc:export-others', 3, NULL, NULL, 1052, 1, 0)
ON CONFLICT (id) DO NOTHING;

UPDATE sys_permission SET module_code = 'finance'
WHERE permission_code = 'doc:export-others' AND (module_code IS NULL OR module_code = '');
