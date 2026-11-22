-- 配送员关联 HR 员工档案（2026-11-20）
--
-- 【背景】企业员工做配送员时，原先要在「配送员管理」再建一份姓名/电话/部门档案，
--   与 HR 员工档案重复，后续改手机号/部门要维护两处。
--
-- 【口径】dms_rider 增加 employee_id，指向 hr_employee.id：
--   · rider_type=1（企业员工）时可关联员工；选中员工后由前端/后端回填
--     real_name / phone / dept_id / user_id；
--   · 同一租户同一员工只能有一条未删除的配送员档案（唯一索引兜底）；
--   · 外部平台配送员/社会车辆司机不关联员工，employee_id 保持 NULL。
--
-- 不加外键：dms 与 hr 模块在库层面保持松耦合，删除员工时由业务校验处理。

ALTER TABLE dms_rider
    ADD COLUMN IF NOT EXISTS employee_id BIGINT;

CREATE UNIQUE INDEX IF NOT EXISTS uk_dms_rider_employee
    ON dms_rider (tenant_id, employee_id)
    WHERE deleted = 0 AND employee_id IS NOT NULL;
