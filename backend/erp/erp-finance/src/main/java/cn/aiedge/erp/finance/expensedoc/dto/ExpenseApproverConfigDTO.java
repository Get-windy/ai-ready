package cn.aiedge.erp.finance.expensedoc.dto;

import lombok.Data;

/**
 * 费用审批人配置（按级别默认审批人）
 *
 * 存储于系统参数（sys_config，group=expense_approval）：
 *   expense.approval.level1.approverId / level2 / level3
 *   expense.approval.fallback.approverId（租户最终兜底人，费用审批与工作流共用）
 * 指派顺序：部门负责人 → 各级配置 → 兜底人 → 租户管理员。
 */
@Data
public class ExpenseApproverConfigDTO {

    /** 第一级（部门审批）默认审批人 */
    private Long level1ApproverId;

    /** 第二级（财务审批）默认审批人 */
    private Long level2ApproverId;

    /** 第三级（总经理审批）默认审批人 */
    private Long level3ApproverId;

    /**
     * 租户最终兜底人（四级链的第 ③ 格）。
     * <p>部门负责人与各级审批人配置都取不到人时使用；仍未取到则落租户管理员（TENANT_ADMIN）。
     * 单列一个 sys_config key，不并入按级配置。</p>
     */
    private Long fallbackApproverId;
}
