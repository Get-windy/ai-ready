package cn.aiedge.module.model;

import java.util.Set;

/**
 * 平台专属模块（**不参与租户授权**）的判定口径。
 *
 * <p><b>为什么单独成一个类</b>：这条口径此前分散在三处各写一遍 ——
 * {@code TenantModuleService} 里的私有常量（开通/停用校验）、
 * {@code SetAppCenterController#modules}（模块清单）、前端模块授权页（模块网格）。
 * 分散写法的后果是「后端拦住了、前端还在提供入口」这类不一致，
 * 故收成一个可被共同引用的定义。</p>
 *
 * <p><b>为什么「系统」模块属于平台专属</b>：依据 V11.455.0 的裁定
 * （用户原话：「平台级『系统』模块只开给系统租户；设置模块才是租户级的管理设置模块」）。
 * 租户内的员工/角色/权限管理走的是 {@code tenant-admin:*} 权限族，
 * 它映射在 <b>settings（设置）</b> 模块下，与「系统」模块无关
 * （见 {@code sys_module_permission} 的 {@code settings|tenant-admin:} 行）。</p>
 *
 * <p>因此：租户**永远**不在「系统」模块的可选范围内 ——
 * 平台侧不能给它开通（{@code TenantModuleService#assignModule} 拒绝），
 * 前端模块授权页也不再把它当成一个可勾选的租户模块，
 * 租户自己的应用中心也不会列出它。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.29
 */
public final class PlatformModules {

    /** 系统租户 id：本仓 `admin` 即该租户（`sys_role.SUPER_ADMIN.tenant_id = 1`）。 */
    public static final Long SYSTEM_TENANT_ID = 1L;

    /** 平台专属模块编码：只能开通给系统租户，不出现在任何租户级的模块清单里。 */
    public static final String SYSTEM_MODULE_CODE = "system";

    /** 平台专属模块编码集合。 */
    public static final Set<String> PLATFORM_ONLY_CODES = Set.of(SYSTEM_MODULE_CODE);

    private PlatformModules() {
    }

    /** 该模块编码是否属平台专属（不参与租户授权）。 */
    public static boolean isPlatformOnly(String moduleCode) {
        return moduleCode != null && PLATFORM_ONLY_CODES.contains(moduleCode);
    }

    /** 该租户是否为系统租户（平台自己的租户）。 */
    public static boolean isSystemTenant(Long tenantId) {
        return SYSTEM_TENANT_ID.equals(tenantId);
    }

    /**
     * 该模块编码对该租户是否**可见/可选**：平台专属模块只有系统租户看得见，
     * 其余模块所有租户都看得见（是否已开通是另一回事）。
     */
    public static boolean isVisibleToTenant(String moduleCode, Long tenantId) {
        return !isPlatformOnly(moduleCode) || isSystemTenant(tenantId);
    }
}
