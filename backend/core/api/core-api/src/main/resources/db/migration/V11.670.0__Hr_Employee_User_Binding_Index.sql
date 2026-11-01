-- 操作员（sys_user）↔ 员工（hr_employee）映射查询索引。
--
-- 绑定关系落在 hr_employee.user_id（历史设计，见 V11.380.0）。
-- 操作日志留痕（OperationLogAspect / FieldChangeAuditRecorder）在每次写请求都要按
-- user_id 反查员工姓名，操作员列表也要按一批 user_id 批量查绑定关系；
-- 没有索引时这两条路径都会全表扫描 hr_employee。
--
-- 说明：这里只加普通索引，不加唯一约束 —— 当前账号是租户级、一对一由服务层校验；
-- 后续账号升级为用户级、允许跨租户绑定时，唯一约束的维度需要重新设计。
CREATE INDEX IF NOT EXISTS idx_hr_employee_user_id
    ON hr_employee (user_id)
    WHERE user_id IS NOT NULL AND deleted = 0;
