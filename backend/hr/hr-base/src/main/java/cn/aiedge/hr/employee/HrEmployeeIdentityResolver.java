package cn.aiedge.hr.employee;

import cn.aiedge.base.security.EmployeeIdentityResolver;
import cn.aiedge.hr.mapper.HrEmployeeMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 操作员 → 员工身份解析的 HR 侧实现。
 *
 * <p>查询 {@code hr_employee.user_id} 映射。租户隔离由 MyBatis 租户插件自动注入
 * （{@code hr_employee} 不在忽略清单里），因此这里只按 user_id 取一行即可。</p>
 */
@Component
@RequiredArgsConstructor
public class HrEmployeeIdentityResolver implements EmployeeIdentityResolver {

    private final HrEmployeeMapper employeeMapper;

    @Override
    public String getEmployeeNameByUserId(Long userId) {
        if (userId == null) {
            return null;
        }
        HrEmployee employee = employeeMapper.selectOne(new LambdaQueryWrapper<HrEmployee>()
                .select(HrEmployee::getEmployeeName)
                .eq(HrEmployee::getUserId, userId)
                .last("LIMIT 1"));
        return employee == null ? null : employee.getEmployeeName();
    }

    @Override
    public Long getEmployeeDeptIdByUserId(Long userId) {
        if (userId == null) {
            return null;
        }
        return employeeMapper.selectDeptIdByUserId(userId);
    }
}
