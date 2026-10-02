package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.SysTenantModule;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 租户模块调用权 Mapper
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface SysTenantModuleMapper extends BaseMapper<SysTenantModule> {

    /**
     * 按租户读取「有效开通行」（未删除 + 状态正常），**显式忽略租户拦截器**。
     *
     * <p><b>为什么要忽略租户</b>：本表的 {@code tenant_id} 是**数据归属**列
     * （「给哪个租户开通了模块」），不是「本次会话属于哪个租户」的过滤条件。
     * 调用方（模块 entitlement 门、菜单层模块门）都是**显式传入要判定的 tenantId**；
     * 若再叠一层会话租户注入，就会出现「判定租户 ≠ 会话租户」时
     * {@code WHERE tenant_id = X AND tenant_id = <会话租户>} 恒空 ——
     * 而空集在这条链路上表示「该租户什么都没开通」，
     * 会把整个租户的菜单/接口打成不可用（**fail-closed 误伤**，比漏拦严重得多）。</p>
     *
     * <p><b>为什么手写 SQL</b>：本方法要在**方法级**忽略租户拦截器，
     * 而 {@code BaseMapper} 的 {@code selectList} 是按 MappedStatement id 匹配拦截规则的，
     * 用 default 方法包一层不会生效。另：手写 {@code @Select} 不走 {@code @TableLogic}，
     * 所以 {@code deleted = 0} 必须显式写出。</p>
     *
     * <p>过期时间（{@code expire_time}）刻意不放进 SQL：本仓统一用**应用时间**判断，
     * 避免数据库时区/时钟与应用不一致造成的口径漂移（与
     * {@code TenantModuleService#getValidModuleCodesStrict} 同口径）。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT id, tenant_id, module_code, module_name, purchase_type, expire_time, "
            + "status, create_time, update_time, create_by, update_by, deleted "
            + "FROM sys_tenant_module WHERE tenant_id = #{tenantId} AND deleted = 0 AND status = 0")
    List<SysTenantModule> selectValidByTenantId(@Param("tenantId") Long tenantId);

    /**
     * 按租户读取**全部**开通记录（含已停用/已过期），显式忽略租户拦截器。
     *
     * <p>与 {@link #selectValidByTenantId} 的差别只在于**不过滤 status**：平台侧「应用中心」
     * 要能区分「没开通过」与「开通过但已停用」，全用 valid 口径会把后者的状态抹掉。</p>
     *
     * <p>2026-10-02 补：这里同样必须忽略租户注入 —— 调用方传的是**被查看的租户**，
     * 而 2026-10-02 起平台超管的会话也有租户（未选活动租户时回退到自己的会话租户）。
     * 若叠上注入，就会出现 {@code tenant_id = A AND tenant_id = B} ⇒ 恒空 ⇒
     * 应用中心显示"什么都没开通"（平台看别的租户时的静默假阴性）。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT id, tenant_id, module_code, module_name, purchase_type, expire_time, "
            + "status, create_time, update_time, create_by, update_by, deleted "
            + "FROM sys_tenant_module WHERE tenant_id = #{tenantId} AND deleted = 0")
    List<SysTenantModule> selectByTenantIdIgnoreTenant(@Param("tenantId") Long tenantId);

    /**
     * **跨租户**取「模块 → 已开通租户」的二元组（去重），显式忽略租户拦截器。
     *
     * <p>用途：平台侧「模块使用统计」里的"已授权租户数"（{@code ModuleServiceImpl}）。
     * 那条统计的语义**本身就是跨租户**的，一旦被注入会话租户，结果会静默退化成
     * "我自己有没有开通这个模块" —— 数字看着正常、其实是错的。</p>
     *
     * <p>只 SELECT 两列并去重，复用 {@code SysTenantModule} 承载（其余字段为 null），
     * 调用方只读 {@code moduleCode} / {@code tenantId}。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT DISTINCT module_code, tenant_id FROM sys_tenant_module WHERE deleted = 0")
    List<SysTenantModule> selectGrantedModuleTenantPairsIgnoreTenant();
}
