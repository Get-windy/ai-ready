package cn.aiedge.module.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.module.mapper.SysModuleMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 模块门判定单测（L2-B 的「先证明它在拦，再决定要不要改方向」）。
 *
 * <p><b>为什么先写这个</b>：曾有结论说「模块门是装饰（49.2% 菜单派生不出模块）」，
 * 2026-10-02 复验推翻了它（列优先归属在 V11.529.0 后 live NULL = 0，49.2% 是脚本口径过时）。
 * 但推翻一个错误结论**不等于**证明了门有效 —— 所以这里把判定逻辑钉死：
 * 拦的时机、不拦的四种情形、AND/OR 语义、以及「读库失败 fail-open」这条**刻意**的取向。</p>
 *
 * <p>运行期还有一支互补证据：{@code tools/verify-l2-module-gate.py} 用真实请求验证
 * 「未开通 wms 的租户打不到 /api/wms/**，但打得到 /api/erp/warehouse（wms:list 属 warehouse）」
 * —— 证明 V11.600.0 的按调用方归属没有把 ERP 主数据一起误关。</p>
 */
@ExtendWith(MockitoExtension.class)
class ModuleEntitlementServiceTest {

    private static final Long TENANT = 2104228493089542145L;

    @Mock
    private ModuleEntitlementResolver resolver;
    @Mock
    private SysModuleMapper sysModuleMapper;

    @InjectMocks
    private ModuleEntitlementService service;

    private void resolved(String code, String module) {
        lenient().when(resolver.resolveModule(code)).thenReturn(Optional.ofNullable(module));
    }

    @Test
    @DisplayName("租户未开通该模块 → 拦住，并给出模块码（用于 403 文案）")
    void blocksWhenModuleNotOpen() {
        resolved("wms:inventory:list", "wms");
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("sale", "purchase", "warehouse"));
        lenient().when(resolver.isModuleOpen(Set.of("sale", "purchase", "warehouse"), "wms")).thenReturn(false);

        Optional<ModuleEntitlementService.BlockedModule> blocked =
                service.firstBlockedModule(TENANT, List.of("wms:inventory:list"), true);

        assertTrue(blocked.isPresent(), "未开通 wms 就该拦住");
        assertEquals("wms", blocked.get().moduleCode());
    }

    @Test
    @DisplayName("ERP 仓库主数据的裸码 wms:list 归 warehouse → 租户有 warehouse 就放行（拆分不能误关）")
    void allowsErpWarehouseCodeForWarehouseTenant() {
        resolved("wms:list", "warehouse");
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse"));
        lenient().when(resolver.isModuleOpen(Set.of("warehouse"), "warehouse")).thenReturn(true);

        assertTrue(service.firstBlockedModule(TENANT, List.of("wms:list"), true).isEmpty(),
                "wms:list 是 ERP 仓库档案（/api/erp/warehouse），不能因为名字带 wms 就被拦");
    }

    @Test
    @DisplayName("AND 语义：任一码所属模块未开通即拦（@SaCheckPermission 默认）")
    void blocksOnAnyMissingModuleUnderAndSemantics() {
        resolved("stock:list", "warehouse");
        resolved("wms:pick:list", "wms");
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse"));
        lenient().when(resolver.isModuleOpen(Set.of("warehouse"), "warehouse")).thenReturn(true);
        lenient().when(resolver.isModuleOpen(Set.of("warehouse"), "wms")).thenReturn(false);

        Optional<ModuleEntitlementService.BlockedModule> blocked =
                service.firstBlockedModule(TENANT, List.of("stock:list", "wms:pick:list"), true);
        assertTrue(blocked.isPresent(), "AND 下有一个模块没开通就该拦");
        assertEquals("wms", blocked.get().moduleCode());
    }

    @Test
    @DisplayName("OR 语义：还有一个码能进就不拦（@RequirePermission 默认）—— 拦了就是误伤")
    void doesNotBlockUnderOrSemanticsWhenOneCodePasses() {
        resolved("stock:list", "warehouse");
        resolved("wms:pick:list", "wms");
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse"));
        lenient().when(resolver.isModuleOpen(Set.of("warehouse"), "warehouse")).thenReturn(true);
        lenient().when(resolver.isModuleOpen(Set.of("warehouse"), "wms")).thenReturn(false);

        assertTrue(service.firstBlockedModule(TENANT, List.of("stock:list", "wms:pick:list"), false).isEmpty(),
                "OR 语义下用户靠 stock:list 进得来，不能因为 wms 没开通就把人挡在外面");
    }

    @Test
    @DisplayName("派不出归属的码 → 不拦（否则任何新写的码当场 403）")
    void allowsCodeWithoutModuleOwner() {
        resolved("no-such-prefix:do", null);
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of());

        assertTrue(service.firstBlockedModule(TENANT, List.of("no-such-prefix:do"), true).isEmpty());
    }

    @Test
    @DisplayName("base（平台通用）→ 不拦")
    void allowsBaseModule() {
        resolved("dashboard:index", ModuleEntitlementResolver.BASE_MODULE);
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of());

        assertTrue(service.firstBlockedModule(TENANT, List.of("dashboard:index"), true).isEmpty());
    }

    @Test
    @DisplayName("读租户开通记录失败 → **放行**（刻意的 fail-open：一次 DB 抖动不该打成整租户 403）")
    void failsOpenWhenTenantLookupThrows() {
        resolved("wms:inventory:list", "wms");
        when(resolver.tenantModuleCodes(TENANT)).thenThrow(new IllegalStateException("db down"));

        Optional<ModuleEntitlementService.BlockedModule> blocked =
                assertDoesNotThrow(() -> service.firstBlockedModule(TENANT, List.of("wms:inventory:list"), true),
                        "读库失败必须吞掉异常、不能把 500 抛给业务");
        assertTrue(blocked.isEmpty(),
                "这是刻意的取向：模块门表达的是「卖没卖」，不是数据隔离的最后一道防线"
                        + "（那是租户拦截器 + 权限码的职责）—— 用整站不可用换一条推销口径不划算");
    }

    @Test
    @DisplayName("租户上下文为空 → 不拦（数据层已由租户拦截器收敛为 fail-closed）")
    void allowsWhenTenantMissing() {
        assertTrue(service.firstBlockedModule(null, List.of("wms:inventory:list"), true).isEmpty());
        assertTrue(service.firstBlockedModule(TENANT, List.of(), true).isEmpty());
    }

    @Test
    @DisplayName("模块名取不到时文案回落到模块码 —— 403 不能给出空文案")
    void fallsBackToModuleCodeWhenNameMissing() {
        resolved("wms:inventory:list", "wms");
        // 非空集合 = 平台已配置该租户的模块，但没开通 wms
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("sale"));
        lenient().when(resolver.isModuleOpen(any(), any())).thenReturn(false);
        // 注册表读不到名称（含抛异常）时，moduleName() 必须回落成模块编码本身
        when(sysModuleMapper.selectInstalledModules()).thenReturn(List.of());

        Optional<ModuleEntitlementService.BlockedModule> blocked =
                service.firstBlockedModule(TENANT, List.of("wms:inventory:list"), true);
        assertTrue(blocked.isPresent());
        assertEquals("wms", blocked.get().moduleName());
    }

    @Test
    @DisplayName("租户没有任何授权行 → 按「平台尚未配置」放行（注册流程不写授权行，不能整站 403）")
    void failsOpenWhenTenantHasNoModuleGrants() {
        resolved("wms:inventory:list", "wms");
        when(resolver.tenantModuleCodes(TENANT)).thenReturn(Set.of());

        Optional<ModuleEntitlementService.BlockedModule> blocked =
                service.firstBlockedModule(TENANT, List.of("wms:inventory:list"), true);
        assertTrue(blocked.isEmpty());
    }
}
