package cn.aiedge.base.security;

/**
 * 操作员 → 员工身份解析扩展点。
 *
 * <p>操作员是租户允许登录的账号，员工是租户内用于人事/绩效管理的档案，两者通过
 * {@code hr_employee.user_id} 建立映射。审计留痕要求「操作员登录后的操作以员工名义记录」，
 * 但 core-base 不能反向依赖 HR 模块，故在这里定义接口，由 hr-base 提供实现；
 * 未启用 HR 或未绑定员工时返回 {@code null}，调用方回落到登录账号。</p>
 */
public interface EmployeeIdentityResolver {

    /**
     * 按操作员用户ID查询其绑定员工的姓名。
     *
     * @param userId 操作员在 sys_user 中的ID
     * @return 员工姓名；未绑定返回 {@code null}
     */
    String getEmployeeNameByUserId(Long userId);

    /**
     * 按操作员用户ID查询其绑定员工所属的部门（组织）ID。
     *
     * <p><b>为什么数据权限需要它</b>：操作员只是登录账号，部门挂在员工档案上
     * （{@code hr_employee.dept_id}），{@code sys_user.dept_id} 通常为空。行级数据权限
     * 若只看 {@code sys_user.dept_id}，这类账号（含 AI 操作员）在「本部门 / 本部门及以下」
     * 范围内会一条数据都看不到。</p>
     *
     * <p>默认返回 {@code null}：未启用 HR 模块或不关心员工部门的实现无需改动。</p>
     *
     * @param userId 操作员在 sys_user 中的ID
     * @return 员工部门ID；未绑定员工或员工未挂部门时返回 {@code null}
     */
    default Long getEmployeeDeptIdByUserId(Long userId) {
        return null;
    }
}
