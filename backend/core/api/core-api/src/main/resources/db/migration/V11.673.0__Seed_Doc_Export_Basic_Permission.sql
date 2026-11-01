-- 单据导出基础权限（2026-10-31）
--
-- 与打印一致：**导出自己的单据也需要权限**，不能因为 create_by = 本人就无条件放行。
--   · doc:export           基础导出权（导出任意自己经手的单据）
--   · doc:export-others    在基础导出权之上，再放开到他人单据
--
-- 业务接口上的 xxx:export 仍保留（它控制「能不能进入这个导出功能」）；
-- doc:export 控制「导出的数据范围里是否允许包含单据」——两者共同决定最终结果。

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91580, 1, 0, 0, now(), now(), '单据导出', 'doc:export', 3, NULL, NULL, 1053, 1, 0)
ON CONFLICT (id) DO NOTHING;

UPDATE sys_permission SET module_code = 'finance'
WHERE permission_code = 'doc:export' AND (module_code IS NULL OR module_code = '');
