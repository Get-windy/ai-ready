package cn.aiedge.base.mapper;

import cn.aiedge.base.dto.RoleUserVO;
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
     * 查询角色下的用户成员列表（「谁有这角色」）。
     *
     * <p><b>租户隔离查证结论（2026-09-28，写死在此以免后人重复踩）</b>：</p>
     * <ol>
     *   <li>{@code sys_user_role} <b>有</b> {@code tenant_id} 列（真库 information_schema 实测：
     *       {@code tenant_id bigint NULL DEFAULT 0}），实体 {@code SysUserRole#tenantId} 也已声明。
     *       所以本 JOIN <b>不会</b>触发「字段 tenant_id 不存在」类 500。</li>
     *   <li>{@code sys_user_role} <b>不在</b> {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}
     *       忽略清单里（该清单只有 {@code sys_user_tenant}，没有 {@code sys_user_role}）；
     *       {@code sys_user}、{@code sys_department} 同样不在清单里。</li>
     *   <li>于是 {@code AiReadyTenantLineInnerInterceptor} 会给本 SQL 的<b>三张表各自</b>
     *       注入会话租户条件（主表进 WHERE，JOIN 表进 ON）——三张表的该列都存在，SQL 合法；
     *       最终可见集被收敛到 {@code role_id = ? AND sur.tenant_id = 会话租户 AND u.tenant_id = 会话租户}，
     *       即<b>不会越租户</b>。平台超管（SUPER_ADMIN）按既有口径整体豁免，保持全局视野。</li>
     *   <li>真库现有 45 行 {@code sys_user_role} 的 {@code tenant_id} 与对应 {@code sys_user.tenant_id}
     *       逐行一致（44 行租户 1、1 行租户 2104228493089542145），故注入 {@code sur.tenant_id}
     *       不会误伤历史数据。</li>
     * </ol>
     *
     * <p><b>口径</b>：{@code sys_user_role.role_id = ?} + {@code sys_user.deleted = 0}，按
     * {@code sys_user.id} 升序。返回精简 VO（{@link cn.aiedge.base.dto.RoleUserVO}），不带密码哈希。</p>
     */
    List<RoleUserVO> selectUsersByRoleId(@Param("roleId") Long roleId);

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