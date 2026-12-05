package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.base.security.StpInterfaceImpl;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.aiedge.tenant.dto.TenantRegisterDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 租户注册审批单测：钉住「跨租户操作必须显式忽略租户拦截器」。
 *
 * <p><b>为什么需要它</b>（2026-12-04 实踩）：审批由平台侧已登录账号发起，会话租户是
 * **审批人自己的租户**，而待启用的管理员属于刚注册的新租户。一次普通的
 * {@code selectById / updateById} 会被注入 {@code tenant_id = <审批人租户>} ⇒
 * 查不到人、更新 0 行，整段启用逻辑被静默跳过。表现为「审批通过、密码正确，
 * 登录仍报用户已禁用」。本测试断言走的是 {@code *IgnoreTenant} 方法，
 * 防止后续重构又改回普通的 BaseMapper 方法。</p>
 */
@ExtendWith(MockitoExtension.class)
class TenantRegistrationServiceTest {

    private static final Long TENANT_ID = 2104228493089542145L;
    private static final Long ADMIN_ID = 2128737930914410498L;

    @Mock
    private TenantMapper tenantMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private SysUserRoleMapper sysUserRoleMapper;
    @Mock
    private SysUserTenantMapper sysUserTenantMapper;
    @Mock
    private StpInterfaceImpl stpInterface;
    @Mock
    private TenantRoleInitializer tenantRoleInitializer;
    @Mock
    private TenantDeptInitializer tenantDeptInitializer;
    @Mock
    private TenantModuleService tenantModuleService;
    @Mock
    private ModuleEntitlementService entitlementService;
    @Mock
    private PrintTemplateSeedService printTemplateSeedService;
    @Mock
    private cn.aiedge.erp.b2b.service.MallSubscriptionService mallSubscriptionService;

    @InjectMocks
    private TenantRegistrationService service;

    private SysTenant pendingTenant() {
        return new SysTenant()
                .setId(TENANT_ID)
                .setTenantName("测试租户")
                .setAdminUserId(ADMIN_ID)
                .setLevel("basic")
                .setStatus(0)
                .setDeleted(0);
    }

    @Test
    @DisplayName("审批通过：跨租户启用管理员，不走被租户条件过滤的普通方法")
    void approve_enablesAdminAcrossTenantBoundary() {
        SysTenant tenant = pendingTenant();
        when(tenantMapper.selectById(TENANT_ID)).thenReturn(tenant);
        when(sysUserMapper.selectByIdIgnoreTenant(ADMIN_ID)).thenReturn(new SysUser().setId(ADMIN_ID));
        when(tenantRoleInitializer.initializePresetRoles(TENANT_ID)).thenReturn(0);
        when(tenantDeptInitializer.initializePresetDepartments(TENANT_ID)).thenReturn(0);
        when(tenantModuleService.assignModulesForLevel(TENANT_ID, "basic")).thenReturn(0);
        when(tenantRoleInitializer.findRole(TENANT_ID, "TENANT_ADMIN")).thenReturn(Optional.empty());
        // 打印模板种子不是本测试的关注点；抛异常会被服务内部的 try-catch 兜住
        when(printTemplateSeedService.seedForTenant(TENANT_ID))
                .thenThrow(new IllegalStateException("skip in test"));

        service.approve(TENANT_ID, new TenantRegisterDTO.Approve("通过"));

        verify(sysUserMapper).enableTenantAdminIgnoreTenant(ADMIN_ID);
        verify(sysUserMapper, never()).selectById(any());
        verify(sysUserMapper, never()).updateById(any(SysUser.class));
        verify(stpInterface).clearUserPermissionCache(ADMIN_ID);
        verify(tenantModuleService).assignModulesForLevel(TENANT_ID, "basic");
        verify(entitlementService).evictTenant(TENANT_ID);
    }

    @Test
    @DisplayName("驳回：跨租户逻辑删除管理员，避免用户名被残留账号永久占用")
    void reject_deletesAdminAcrossTenantBoundary() {
        SysTenant tenant = pendingTenant();
        when(tenantMapper.selectById(TENANT_ID)).thenReturn(tenant);

        service.reject(TENANT_ID, new TenantRegisterDTO.Reject("资料不全"));

        verify(sysUserMapper).logicDeleteByIdIgnoreTenant(ADMIN_ID);
        verify(sysUserMapper, never()).deleteById((java.io.Serializable) ADMIN_ID);
        verify(tenantMapper).deleteById(TENANT_ID);
    }
}
