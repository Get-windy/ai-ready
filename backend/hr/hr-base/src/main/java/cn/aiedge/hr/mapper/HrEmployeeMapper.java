package cn.aiedge.hr.mapper;

import cn.aiedge.hr.employee.HrEmployee;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 员工 Mapper
 *
 * <p>此前 3 个自定义方法（selectByDeptId / selectByEmployeeNo / updateStatus）既无 XML 也无
 * &#64;Select，一旦调用即抛 {@code Invalid bound statement (not found)}（转正/离职必挂）。
 * 现已全部改为 Service 层用 LambdaQueryWrapper / UpdateWrapper 实现——
 * 这样多租户拦截器与逻辑删除才能正常生效。</p>
 *
 * <p>唯一保留的手写 SQL 是 {@link #selectDeptIdByUserId}：它要在租户/数据权限上下文
 * **建立之前**读取部门，必须显式绕过两个拦截器，无法用 Wrapper 表达。</p>
 */
@Mapper
public interface HrEmployeeMapper extends BaseMapper<HrEmployee> {

    /**
     * 按操作员ID取绑定员工所属部门，供登录时构建数据权限上下文使用。
     *
     * <p>同时忽略租户与行级数据权限：本查询发生在「租户/部门上下文正在建立」的时刻，
     * 若按旧会话条件过滤会自锁（切换企业时尤其明显）。{@code user_id} 是全局唯一的
     * 雪花ID，按它取行不存在跨租户取错的风险。</p>
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT dept_id FROM hr_employee WHERE user_id = #{userId} AND deleted = 0 LIMIT 1")
    Long selectDeptIdByUserId(@Param("userId") Long userId);
}
