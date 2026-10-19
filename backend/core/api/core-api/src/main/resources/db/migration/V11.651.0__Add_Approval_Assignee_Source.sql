-- 审批人来源留痕（2026-10-19）
--
-- 背景：审批人自动指派改为四级兜底
--   ① 部门负责人 DEPT_LEADER → ② 审批人配置 CONFIG
--   → ③ 租户最终兜底人 FALLBACK → ④ 租户管理员 TENANT_ADMIN
-- 需求：审批记录必须能看出"这一格是常规配置还是兜底来的"，
-- 否则超管会误以为单据是专门指给他的，审计也看不出异常。
--
-- 说明：
--   * erp_expense_doc.current_approver_source：当前一级审批人的来源（随指派写入，审批后清空）；
--   * erp_expense_approval.approver_source：落库留痕（审批动作发生时从费用单带过来）；
--   * workflow_task.assignee_source：工作流待办/审批记录的来源。
ALTER TABLE erp_expense_doc
    ADD COLUMN IF NOT EXISTS current_approver_source VARCHAR(32);

ALTER TABLE erp_expense_approval
    ADD COLUMN IF NOT EXISTS approver_source VARCHAR(32);

ALTER TABLE workflow_task
    ADD COLUMN IF NOT EXISTS assignee_source VARCHAR(32);

COMMENT ON COLUMN erp_expense_doc.current_approver_source IS
    '当前审批人来源：DEPT_LEADER-部门负责人 CONFIG-审批人配置 FALLBACK-租户兜底人 TENANT_ADMIN-租户管理员 MANUAL-人工指定';

COMMENT ON COLUMN erp_expense_approval.approver_source IS
    '审批人来源：DEPT_LEADER / CONFIG / FALLBACK / TENANT_ADMIN / MANUAL（提交记录可为空）';

COMMENT ON COLUMN workflow_task.assignee_source IS
    '审批人来源：DEPT_LEADER / CONFIG / FALLBACK / TENANT_ADMIN；操作记录/抄送可为空';
