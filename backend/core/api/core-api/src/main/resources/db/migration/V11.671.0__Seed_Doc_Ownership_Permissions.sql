-- 单据归属类权限（2026-10-31）
--
-- 默认口径：所有登录用户只能查看 / 修改 / 打印「自己经手」的单据（create_by = 当前用户）。
-- 下面三条权限用于把范围放开到「他人的单据」：
--   · doc:draft:view-others 已有（他人草稿查看）
--   · doc:draft:edit-others 修改 / 删除他人草稿
--   · doc:view-others       查看他人单据（非草稿）
--   · print:others          打印他人单据
--
-- 说明：create_by 为空的历史单据按「无归属」放行，避免权限上线后老数据全部不可见。

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91581, 1, 0, 0, now(), now(), '他人草稿修改', 'doc:draft:edit-others', 3, NULL, NULL, 1049, 1, 0),
 (91582, 1, 0, 0, now(), now(), '他人单据查看', 'doc:view-others',       3, NULL, NULL, 1050, 1, 0),
 (91583, 1, 0, 0, now(), now(), '他人单据打印', 'print:others',          3, NULL, NULL, 1051, 1, 0)
ON CONFLICT (id) DO NOTHING;

-- 模块归属（与 V11.529.0 同口径）：单据类权限归 finance，打印类归 settings。
UPDATE sys_permission SET module_code = 'finance'
WHERE permission_code IN ('doc:draft:edit-others', 'doc:view-others') AND (module_code IS NULL OR module_code = '');

UPDATE sys_permission SET module_code = 'settings'
WHERE permission_code = 'print:others' AND (module_code IS NULL OR module_code = '');
