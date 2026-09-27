package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.Department;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 部门Mapper
 */
@Mapper
public interface DepartmentMapper extends BaseMapper<Department> {

    /**
     * 按租户读部门（**忽略租户隔离**）。
     *
     * <p>给租户生命周期流程用：复制部门模板时会话租户（平台）与目标租户往往不是同一个，
     * 走普通查询会被租户拦截器收敛到会话租户上，既读不到模板也读不到目标租户已有行。
     * 与 {@code SysRoleMapper#selectByTenantIdIgnoreTenant} 同一口径。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_department WHERE tenant_id = #{tenantId} AND deleted = 0 "
            + "ORDER BY sort, id")
    List<Department> selectByTenantIdIgnoreTenant(@Param("tenantId") Long tenantId);

    /**
     * 读「租户默认组织架构模板」（**忽略租户隔离**）。
     *
     * <p>模板与平台自用的组织**同在系统租户**（{@code tenant_id = 1}），靠 {@code is_template}
     * 区分（与 {@code sys_role.is_system} 同构）—— 所以不能只按 tenant_id 取，
     * 否则会把平台自己的技术研发部、安全合规部一起复制给客户租户。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_department WHERE is_template = 1 AND deleted = 0 ORDER BY sort, id")
    List<Department> selectTemplatesIgnoreTenant();

    /**
     * 根据部门编码查询部门
     */
    Department selectByDeptCode(@Param("deptCode") String deptCode);

    /**
     * 查询子部门列表
     */
    List<Department> selectByParentId(@Param("parentId") Long parentId);

    /**
     * 查询所有启用的部门
     */
    List<Department> selectAllEnabled();

    /**
     * 根据祖级路径查询部门列表
     */
    List<Department> selectByAncestors(@Param("ancestors") String ancestors);
}

