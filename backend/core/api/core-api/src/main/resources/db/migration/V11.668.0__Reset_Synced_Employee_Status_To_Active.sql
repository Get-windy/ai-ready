-- 外链同步曾把 ql361 的 flag 直接写进 hr_employee.status（0 = 离职），
-- 导致全部同步过来的职员显示「离职」，且离职是终态、页面上无法直接改回。
--
-- 口径（2026-10-29 用户确认）：status 是本系统本地管理的状态（试用 2 / 在职 1 / 离职 0），
-- 不随外链同步覆盖；同步侧已停止写该列（见 sync-engine/core/master_sync.py 的 clerk 映射）。
--
-- 这里只修正「同步写入且未绑定系统账号」的存量行：employee_no 由 ql361 的 code 映射而来
-- （HC 前缀），本系统新建员工走 EMP 号段，不会被误伤；已手工办理离职的本地员工也不受影响
-- （user_id 非空）。
UPDATE hr_employee
   SET status = 1,
       leave_date = NULL,
       update_time = CURRENT_TIMESTAMP
 WHERE status = 0
   AND user_id IS NULL
   AND employee_no LIKE 'HC%';
