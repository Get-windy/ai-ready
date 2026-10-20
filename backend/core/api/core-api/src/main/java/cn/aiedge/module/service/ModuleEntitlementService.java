package cn.aiedge.module.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.module.mapper.SysModuleMapper;
import cn.aiedge.module.model.SysModule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 模块 entitlement 判定（「这个租户有没有开通这个模块」）—— **接口层的 403 判定与文案**。
 *
 * <p><b>为什么需要它</b>：本仓授权有两层 —— ① 模块授权（平台方决定某租户有没有这个模块）；
 * ② 权限（租户内管理员决定某角色能不能做某件事）。2026-09-21 之前，
 * {@code TenantModuleService.hasModuleAccess()} **只有读接口调用**，没有任何一处参与请求拦截，
 * 于是平台侧的「模块开关」纯属展示：把仓储模块关掉，仓储接口照样能用。
 * 本类把两层接起来：**接口需要某个权限码 ⇒ 该码归属某个模块 ⇒ 该模块必须已给本租户开通**。</p>
 *
 * <p><b>归属判定口径与「租户开通了哪些模块」的读取，已下沉到
 * {@link ModuleEntitlementResolver}（core-base）</b>：菜单层（core-base 的
 * {@code SysMenuServiceImpl}）也要用同一套口径，而 core-base 不能反向依赖 core-api。
 * 本类因此只剩两件事：把判定结果拼成 403 文案、以及表达多个权限码之间的 AND/OR 语义。</p>
 *
 * <p><b>判定口径与例外</b>（都是为了让这道门只表达"卖没卖"，不误伤）：
 * <ol>
 *   <li><b>码无归属 → 不拦</b>。把"查不到归属"当成"未开通"会让任何新写的码当场 403。
 *       （2026-09-27 起归属来自 {@code sys_permission.module_code} 列，推不出的已清零；
 *       前缀表保留为兜底。）</li>
 *   <li><b>{@code base} → 不拦</b>：平台通用（工作台类），显式不参与模块门。</li>
 *   <li><b>平台超管 → 同样拦</b>（2026-10-20 起）：模块授权是「平台 → 租户」的权益，
 *       系统租户与超管也要遵守；否则未开通的模块仍能调用接口，与菜单层口径不一致。</li>
 *   <li><b>读库失败 → 不拦</b>，但会大声记 ERROR。理由：模块门不是数据隔离的最后一道防线
 *       （数据边界由租户拦截器 + 权限码负责），而一次 DB 抖动若判成"未开通"，
 *       会把**整个租户**打成全站 403 —— 用整站不可用换一条推销口径不划算。</li>
 * </ol>
 * </p>
 *
 * @author AI-Ready Team
 * @since 0.3.22
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModuleEntitlementService {

    /** 模块名称缓存时长：只用于 403 文案，与 resolver 的前缀规则同寿命。 */
    private static final long NAMES_TTL_MS = Duration.ofMinutes(5).toMillis();

    private final ModuleEntitlementResolver resolver;
    private final SysModuleMapper sysModuleMapper;

    /** 被挡住的模块（用于拼 403 文案） */
    public record BlockedModule(String moduleCode, String moduleName) {
    }

    private record CachedNames(Map<String, String> value, long loadedAt) {
        boolean isFresh(long ttlMs) {
            return System.currentTimeMillis() - loadedAt < ttlMs;
        }
    }

    private volatile CachedNames moduleNames;

    /**
     * 解析一个权限码归属的模块。
     *
     * @return 模块编码；无任何前缀命中时返回 {@link Optional#empty()}（调用方应放行）
     */
    public Optional<String> resolveModule(String permissionCode) {
        return resolver.resolveModule(permissionCode);
    }

    /**
     * 判断本租户能否使用「要求这些权限码」的接口。
     *
     * @param requireAll {@code true} = 全部码都要满足（AND，{@code @SaCheckPermission} 的默认语义）；
     *                   {@code false} = 满足其一即可（OR，{@code @RequirePermission} 的默认语义）。
     *                   <b>这个参数不能省</b>：OR 语义下"第一个码的模块没开通"不足以拦人 ——
     *                   用户可能靠第二个码进得来，拦了就变成误伤。
     * @return 被挡住的模块；全部通过（或无法判定）时返回 {@link Optional#empty()} 表示放行
     */
    public Optional<BlockedModule> firstBlockedModule(Long tenantId, Collection<String> permissionCodes,
                                                      boolean requireAll) {
        if (tenantId == null || permissionCodes == null || permissionCodes.isEmpty()) {
            return Optional.empty();
        }

        Set<String> valid;
        try {
            valid = resolver.tenantModuleCodes(tenantId);
        } catch (Exception e) {
            // 见类注释第 ③ 条：不确定就放行，但必须留下可排查的痕迹
            log.error("模块 entitlement 判定：读取租户开通记录失败，本次**放行**（fail-open）以避免整租户 403。"
                    + "tenantId={}", tenantId, e);
            return Optional.empty();
        }

        // 过渡口径：零授权行 = 平台尚未配置（新注册租户即如此），放行，避免整租户 403。
        // 与菜单层 sys_tenant_menu 的既有口径一致；平台一旦配上授权行即恢复严格判定。
        if (valid.isEmpty()) {
            log.warn("模块 entitlement：租户 {} 没有任何模块授权行，按「平台尚未配置」放行", tenantId);
            return Optional.empty();
        }

        BlockedModule firstBlocked = null;
        boolean anySatisfied = false;
        for (String code : permissionCodes) {
            Optional<String> moduleOpt = resolver.resolveModule(code);
            if (moduleOpt.isEmpty()
                    || ModuleEntitlementResolver.BASE_MODULE.equalsIgnoreCase(moduleOpt.get())) {
                // 见类注释第 ① 条：无归属 = 不受模块约束；base = 平台通用（工作台类），同样不受约束
                anySatisfied = true;
                continue;
            }
            String moduleCode = moduleOpt.get();
            if (resolver.isModuleOpen(valid, moduleCode)) {
                anySatisfied = true;
            } else if (firstBlocked == null) {
                firstBlocked = new BlockedModule(moduleCode, moduleName(moduleCode));
            }
        }

        if (firstBlocked == null) {
            return Optional.empty();
        }
        // AND：任一码的模块没开通就进不来；OR：还有一个码能进来就不拦
        return requireAll || !anySatisfied ? Optional.of(firstBlocked) : Optional.empty();
    }

    /** 平台侧开通/停用某租户的模块后调用，让判定立刻生效（不必等 TTL）。 */
    public void evictTenant(Long tenantId) {
        resolver.evictTenant(tenantId);
    }

    /** 平台侧改动了「模块 → 权限码前缀」映射后调用。 */
    public void evictRules() {
        resolver.evictRules();
        moduleNames = null;
    }

    // ══════════════════════ 内部 ══════════════════════

    private String moduleName(String moduleCode) {
        return currentModuleNames().getOrDefault(moduleCode, moduleCode);
    }

    private Map<String, String> currentModuleNames() {
        CachedNames cached = moduleNames;
        if (cached != null && cached.isFresh(NAMES_TTL_MS)) {
            return cached.value();
        }
        synchronized (this) {
            if (moduleNames != null && moduleNames.isFresh(NAMES_TTL_MS)) {
                return moduleNames.value();
            }
            Map<String, String> loaded = new HashMap<>();
            try {
                // 复用 selectInstalledModules：它已 @InterceptorIgnore(tenantLine)，能在租户会话里读到平台注册表
                for (SysModule m : sysModuleMapper.selectInstalledModules()) {
                    if (m.getModuleCode() != null) {
                        loaded.put(m.getModuleCode(), m.getModuleName());
                    }
                }
            } catch (Exception e) {
                // 只是为了 403 文案好看，取不到就回落成模块编码
                log.warn("模块 entitlement：读取模块名称失败，403 文案将回落为模块编码", e);
            }
            moduleNames = new CachedNames(Map.copyOf(loaded), System.currentTimeMillis());
            return moduleNames.value();
        }
    }
}
