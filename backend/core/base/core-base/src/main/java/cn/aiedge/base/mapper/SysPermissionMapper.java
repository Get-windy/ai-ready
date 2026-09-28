package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.SysPermission;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 权限Mapper
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface SysPermissionMapper extends BaseMapper<SysPermission> {

    /**
     * 根据用户ID查询权限列表。
     *
     * <p>⚠️ `sys_permission.status` 的语义是 <b>0 = 正常 / 1 = 禁用</b>
     * （实证：devdb 454 行全为 0；`PermissionInitializationConfig` 的 `setStatus(0); // 启用`）。
     * 2026-09-19 修正：此处原写 `p.status = 1`（方向反了），等于「只取已禁用权限」
     * ⇒ 该查询恒返回空。当前调用链 `RbacService#getUserMenus` → 本方法，
     * 而 `getUserMenus` 目前无调用方，故此前无可见症状；方向修正后若接入即刻可用。
     */
    @Select("SELECT p.* FROM sys_permission p " +
            "INNER JOIN sys_role_permission rp ON p.id = rp.permission_id " +
            "INNER JOIN sys_user_role ur ON rp.role_id = ur.role_id " +
            "WHERE ur.user_id = #{userId} AND p.deleted = 0 AND p.status = 0 " +
            "ORDER BY p.sort")
    List<SysPermission> selectPermissionsByUserId(@Param("userId") Long userId);

    /**
     * 根据角色ID查询权限列表。
     *
     * <p>⚠️ 同 {@link #selectPermissionsByUserId}：`p.status = 0` 才是「正常」，写 1 会恒空。
     */
    @Select("SELECT p.* FROM sys_permission p " +
            "INNER JOIN sys_role_permission rp ON p.id = rp.permission_id " +
            "WHERE rp.role_id = #{roleId} AND p.deleted = 0 AND p.status = 0 " +
            "ORDER BY p.sort")
    List<SysPermission> selectPermissionsByRoleId(@Param("roleId") Long roleId);

    /**
     * 统计某权限码的「墓碑行」（{@code deleted = 1}）数量。
     *
     * <p><b>为什么需要它：</b>{@link SysPermission} 的 {@code deleted} 带 {@code @TableLogic}，
     * 所以任何走 MyBatis-Plus 条件构造器的查询都会被自动追加 {@code deleted = 0} ——
     * <b>看不见墓碑</b>。而 {@code PermissionInitializationConfig#savePermissions} 正是靠
     * "按码查一次，查到就更新、查不到就插入"来决定动作的：查不到墓碑 ⇒ 把"被有意删掉的码"
     * 当成"从未种过的码"，<b>每重启一次就重新插一行新的</b>。
     *
     * <p>症状：管理端在权限矩阵里删掉一个权限（软删），重启后它又回来了；而且库里同时留着
     * 墓碑行与新的活行（同码两行）。E-02 批次 4 的删码迁移就是这样被反复撤销的 ——
     * 2026-09-21 实测 24 条被复活。
     *
     * <p>本方法用 {@code @Select} 直写 SQL，**绕开** @TableLogic 注入，从而能看见墓碑。
     */
    @Select("SELECT count(*) FROM sys_permission WHERE permission_code = #{code} AND deleted = 1")
    int countDeletedByCode(@Param("code") String code);

    /**
     * 取「权限码 → 所属模块」映射（只投影两列）。
     *
     * <p>对标 Odoo 的 {@code ir_model_data.module}：归属是**数据自带的列**，
     * 运行时按编码精确命中，不再靠「模块 → 码前缀」映射表做最长前缀匹配去猜。
     * 前缀表保留为**兜底**（回填迁移跑之前新加的码仍能解析），见 {@code ModuleEntitlementResolver}。</p>
     */
    @Select("SELECT permission_code, module_code FROM sys_permission "
            + "WHERE deleted = 0 AND status = 0 AND module_code IS NOT NULL")
    List<SysPermission> selectCodeModuleCodes();

    /**
     * 取「某租户**已开通模块**下的全部权限码」。
     *
     * <p>用途：租户超管（{@code sys_user.is_tenant_admin = true}）的有效权限集合。
     * 口径来自用户 2026-09-28：<i>「租户级的超管应该拥有该租户所有权限，最高权限，
     * 包括配置租户内所有权限」</i>。因此不再依赖「往 TENANT_ADMIN 角色里逐条授权」——
     * 那样每新增一个权限码都要回头补授权，漏一次就变成「新功能只有平台超管能用」。
     * 改为按**该租户实际开通的模块**动态算全集，新增码自动生效。</p>
     *
     * <p><b>天然不含平台专属权限</b>：{@code system} 模块按 V11.455.0 口径只开给系统租户，
     * 客户的 {@code sys_tenant_module} 里不会有它 ⇒ 本查询取不到任何 {@code system:*} 码。
     * 这正是「权益层先于角色层」那条铁律的落地：租户超管在**自己买的模块范围内**全权，
     * 越界的模块仍被 {@code ModuleEntitlementInterceptor} 拦下。</p>
     *
     * <p>⚠️ {@code sys_tenant_module.status} 的语义是 <b>0 = 启用</b>（不是 1），
     * 权威判据见 {@code TenantModuleService#getValidModuleCodesStrict}。</p>
     *
     * <p><b>必须一并包含 {@code base} 模块的码</b>：{@code base} = 「平台通用、不参与模块门」
     * 的标记（见 {@code ModuleEntitlementResolver.BASE_MODULE}），它**不属于任何已开通模块**，
     * 只按 {@code module_code IN (已开通模块)} 取数会把它漏掉 —— 那样 V11.538.0 刚把
     * 字典/菜单的读码移进 base，租户超管反而取不到它们，改了等于没改。</p>
     */
    @Select("SELECT DISTINCT p.permission_code FROM sys_permission p "
            + "WHERE p.deleted = 0 AND p.status = 0 AND ("
            + "  p.module_code = 'base' OR p.module_code IN ("
            + "    SELECT tm.module_code FROM sys_tenant_module tm "
            + "     WHERE tm.tenant_id = #{tenantId} AND tm.status = 0 AND tm.deleted = 0))")
    List<String> selectCodesByTenantModules(@Param("tenantId") Long tenantId);
}