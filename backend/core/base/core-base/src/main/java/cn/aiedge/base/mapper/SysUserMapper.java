package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用户Mapper
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 根据用户名查询用户（忽略租户拦截器，因为用户名全局唯一）
     */
    @InterceptorIgnore(tenantLine = "true")
    SysUser selectByUsername(@Param("username") String username, @Param("tenantId") Long tenantId);

    /**
     * 只读用户的部门 ID，忽略租户拦截器。
     *
     * <p>用途：切换企业时重算行级数据权限上下文。那一刻会话租户已经改成目标企业，
     * 而 {@code sys_user} 的行仍挂着用户的主租户 ⇒ 普通查询会被租户拦截器收敛掉、
     * 返回 null，导致上下文按「无部门」降级。部门归属是用户属性，本就不该随会话租户变。</p>
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT dept_id FROM sys_user WHERE id = #{userId} AND deleted = 0")
    Long selectDeptIdIgnoreTenant(@Param("userId") Long userId);

    /**
     * 按主键查用户，忽略租户拦截器。
     *
     * <p>用途：AI 能力清单校验。登录 ID 来自已认证 Token，用户属性（如 ai_enabled）
     * 不应因会话租户上下文缺失/不一致而被过滤成 null，否则会误报“不是 AI 操作员”。</p>
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT * FROM sys_user WHERE id = #{userId} AND deleted = 0")
    SysUser selectByIdIgnoreTenant(@Param("userId") Long userId);

    /**
     * 根据手机号查询用户
     */
    SysUser selectByPhone(@Param("phone") String phone, @Param("tenantId") Long tenantId);

    /**
     * 按手机号查询用户列表（登录专用：全局、跨租户）
     * <p>
     * 与 {@link #selectByUsername} 同口径 —— 登录发生在认证之前，此时尚未确定企业，
     * 必须全局查。显式忽略租户拦截器，不依赖"租户不可解析时自动跳过"这一隐式行为。
     * </p>
     * <p>
     * 返回 List 而非单个：{@code sys_user.phone} 目前**没有唯一约束**，
     * 手机号可能命中多个账号，调用方必须显式处理这种歧义而不是随机取一个。
     * </p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_user WHERE phone = #{phone} AND deleted = 0")
    List<SysUser> selectListByPhoneForLogin(@Param("phone") String phone);

    /**
     * 根据邮箱查询用户
     */
    SysUser selectByEmail(@Param("email") String email, @Param("tenantId") Long tenantId);

    /**
     * 按邮箱查询用户列表（登录专用：全局、跨租户、忽略大小写）。
     *
     * <p>与 {@link #selectListByPhoneForLogin} 同口径：{@code sys_user.email} **没有唯一约束**，
     * 同一个邮箱可能命中多个账号，调用方必须显式处理歧义而不是随机取一个
     * （2026-10-17 管理端新增「邮箱登录」入口时补）。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_user WHERE lower(email) = lower(#{email}) AND deleted = 0")
    List<SysUser> selectListByEmailForLogin(@Param("email") String email);

    /**
     * 查询用户的角色列表
     */
    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);

    /**
     * 查询用户的权限列表（含角色继承展开）。
     *
     * <p><b>为什么必须显式忽略租户拦截器</b>（2026-09-28 实踩）：SQL 改写成
     * {@code WITH RECURSIVE user_role_tree AS (…)} 之后，MyBatis-Plus 的
     * `TenantLineInnerInterceptor` **不认 CTE**，会把 CTE 别名当成普通表，
     * 往 JOIN 条件里注入 {@code t.tenant_id = ?}（t 是 CTE，只有 role_id / depth 两列）
     * ⇒ 运行期 {@code PSQLException: 字段 t.tenant_id 不存在} ⇒ **500**。
     * 而这条查询落在「解析当前用户权限码」的主链上（StpInterfaceImpl →
     * UnifiedPermissionCacheService → 这里），于是表现为
     * 「**任何非超管用户访问任何接口都 500**」——超管走 {@code ["*"]} 短路，故只在
     * 非超管身上暴露（这也正是它容易被漏掉的原因）。</p>
     *
     * <p>租户边界并未因此放松：SQL 里已有 {@code r.tenant_id = u.tenant_id}，
     * 且角色 ID 全部源自该用户自己的 {@code sys_user_role}；跨租户的继承父角色
     * 会在这一步被收敛掉。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    List<String> selectPermissionCodesByUserId(@Param("userId") Long userId);

    /**
     * 查询用户的菜单ID列表（同样含角色继承展开，忽略租户拦截器的原因见
     * {@link #selectPermissionCodesByUserId}：CTE 别名会被注入 {@code t.tenant_id} 而报错）。
     */
    @InterceptorIgnore(tenantLine = "true")
    List<Long> selectMenuIdsByUserId(@Param("userId") Long userId);

    /**
     * 分页查询用户列表
     */
    Page<SysUser> selectUserPage(Page<SysUser> page, 
                                   @Param("tenantId") Long tenantId,
                                   @Param("username") String username,
                                   @Param("status") Integer status,
                                   @Param("deptId") Long deptId);

    /**
     * 更新最后登录信息
     */
    int updateLoginInfo(@Param("userId") Long userId, 
                        @Param("loginIp") String loginIp);
}