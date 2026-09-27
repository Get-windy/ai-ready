package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.SysRole;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 角色Mapper
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface SysRoleMapper extends BaseMapper<SysRole> {

    /**
     * 根据角色编码查询
     */
    SysRole selectByRoleCode(@Param("roleCode") String roleCode, @Param("tenantId") Long tenantId);

    /**
     * 查询用户的角色列表
     */
    List<SysRole> selectRolesByUserId(@Param("userId") Long userId);

    /**
     * 分页查询角色列表
     */
    Page<SysRole> selectRolePage(Page<SysRole> page,
                                  @Param("tenantId") Long tenantId,
                                  @Param("roleName") String roleName,
                                  @Param("status") Integer status);

    /**
     * 检查角色编码是否存在
     */
    int checkRoleCodeExists(@Param("roleCode") String roleCode, 
                            @Param("tenantId") Long tenantId,
                            @Param("excludeId") Long excludeId);

    /**
     * 获取角色的权限ID列表
     */
    List<Long> selectPermissionIdsByRoleId(@Param("roleId") Long roleId);

    /**
     * 获取角色的菜单ID列表
     */
    List<Long> selectMenuIdsByRoleId(@Param("roleId") Long roleId);

    /**
     * 按租户查角色的**全部**行（**忽略租户隔离**，可跨租户读）。
     *
     * <p><b>为什么必须忽略</b>：租户注册审批（{@code TenantRegistrationService#approve}）
     * 与租户初始化（{@code TenantRoleInitializer}）都要读「系统租户（tenant_id=1）里的预置角色模板」、
     * 并查「目标租户已有哪几个角色编码」。而 {@code sys_role} 是**参与租户隔离**的表
     * （不在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 里），不忽略时拦截器会在 SQL 上
     * 再追加一条 {@code AND tenant_id = <会话租户>} —— 当两者的租户不是同一个时，
     * 模板一行都读不到（表现为「租户初始化静默不建任何角色」），
     * 或已有角色查不到（表现为「重复插入同 role_code」）。</p>
     *
     * <p>只用于**平台侧**的租户生命周期流程；业务查询请照常走 {@code LambdaQueryWrapper}
     * 让隔离自动生效。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    List<SysRole> selectByTenantIdIgnoreTenant(@Param("tenantId") Long tenantId);
}