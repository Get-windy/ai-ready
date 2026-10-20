package cn.aiedge.base.security;

import cn.aiedge.base.entity.SysMenu;
import cn.aiedge.base.entity.SysModulePermission;
import cn.aiedge.base.entity.SysPermission;
import cn.aiedge.base.entity.SysTenantModule;
import cn.aiedge.base.mapper.SysMenuMapper;
import cn.aiedge.base.mapper.SysModulePermissionMapper;
import cn.aiedge.base.mapper.SysPermissionMapper;
import cn.aiedge.base.mapper.SysTenantModuleMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 模块 entitlement 的**公共判定底座**（「某个编码属于哪个模块」「这个租户开通了没」）。
 *
 * <p><b>为什么它在 core-base</b>：模块门有两处消费方 ——
 * <ol>
 *   <li>接口层 {@code ModuleEntitlementInterceptor}（core-api，403 拦截）；</li>
 *   <li>菜单层 {@code SysMenuServiceImpl.getUserMegaMenus} 的过滤④（core-base，导航过滤）。</li>
 * </ol>
 * core-api 依赖 core-base，反之不可。判定所需的 {@code sys_module_permission} /
 * {@code sys_tenant_module} 及其 Mapper 本来就在 core-base，所以把口径放在这里、
 * 由 core-api 复用，才不会有「同一份规则两份实现、日后各自漂移」。
 * 原先该口径实现于 {@code cn.aiedge.module.service.ModuleEntitlementService}（core-api）。</p>
 *
 * <h3>归属判定：列优先，前缀兜底（2026-09-27 改造）</h3>
 * <p>对标 Odoo 的 {@code ir_model_data.module} ——**「这条记录属于哪个模块」是数据自带的列**，
 * 卸载模块时按列级联。本仓原先没有这列，只能拿一张「模块 → 权限码前缀」映射表做最长前缀匹配去猜；
 * 实测 1840 条权限码里 6 条、413 条菜单码里 203 条（49.2%）推不出。现在：</p>
 * <ol>
 *   <li><b>首选 {@code sys_permission.module_code} / {@code sys_menu.module_code}</b>
 *       （迁移 {@code V11.529.0} 回填，生成器 {@code tools/gen-module-ownership-migration.py}），
 *       按编码**精确命中**；</li>
 *   <li>命中不到才退回前缀映射表 —— 这样「新加的码、回填迁移还没跑到」时不会突然失去模块门，
 *       也不会反过来让前缀表成为永久真源。</li>
 * </ol>
 *
 * <p><b>失败方向</b>：{@link #tenantModuleCodes(Long)} 读库失败时**不吞异常**，
 * 由调用方决定方向。接口层与菜单层都选择「不确定就放行 + 大声记 ERROR」——
 * 模块门不是数据隔离的最后一道防线（那是租户拦截器 + 权限码的职责），
 * 而一次 DB 抖动若被判成「未开通」，会把整个租户的导航与接口一起打成不可用
 * （用整站不可用换一条推销口径不划算）。</p>
 *
 * <p><b>缓存</b>：归属列与前缀规则 5 分钟、租户开通集合 30 秒，均为进程内缓存。
 * 平台侧写操作后由调用方调 {@link #evictTenant(Long)} / {@link #evictRules()} 立即失效。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.22
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ModuleEntitlementResolver {

    /** 前缀规则与归属列的有效期：两者都只由迁移/平台配置改动，5 分钟足够新。 */
    private static final long RULES_TTL_MS = Duration.ofMinutes(5).toMillis();
    /** 租户开通集合有效期：平台侧开通/停用后，最迟这么久生效（写入口会主动失效）。 */
    private static final long TENANT_TTL_MS = Duration.ofSeconds(30).toMillis();

    /**
     * 「平台通用」标记：{@code sys_menu.module_code = 'base'} 表示该菜单不参与模块门
     * （工作台之类），{@code sys_module} 里没有这个模块，故判定时必须显式放行。
     */
    public static final String BASE_MODULE = "base";

    private record PrefixRule(String prefix, String moduleCode) {
    }

    private record Cached<T>(T value, long loadedAt) {
        boolean isFresh(long ttlMs) {
            return System.currentTimeMillis() - loadedAt < ttlMs;
        }
    }

    private final SysModulePermissionMapper modulePermissionMapper;
    private final SysTenantModuleMapper tenantModuleMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysMenuMapper menuMapper;

    private volatile Cached<List<PrefixRule>> rules;

    /** 「编码 → 模块」快照。sys_permission / sys_menu 都是系统级共享表（在租户忽略清单里），故不按租户分 */
    private volatile Cached<Map<String, String>> codeModules;

    private final Map<Long, Cached<Set<String>>> tenantModules = new ConcurrentHashMap<>();

    /**
     * 解析一个编码（权限码或菜单码）归属的模块。
     *
     * @return 模块编码；无归属时返回 {@link Optional#empty()}（调用方应放行）
     */
    public Optional<String> resolveModule(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        String trimmed = code.trim();

        // ① 数据自带的归属（对标 Odoo ir_model_data.module）：按编码精确命中
        String byColumn = currentCodeModules().get(trimmed);
        if (byColumn != null) {
            return Optional.of(byColumn);
        }

        // ② 兜底：前缀映射表。新加的码在回填迁移跑到之前仍能解析，不会出现「无门」
        for (PrefixRule rule : currentRules()) {
            if (trimmed.regionMatches(true, 0, rule.prefix(), 0, rule.prefix().length())) {
                return Optional.of(rule.moduleCode());
            }
        }
        return Optional.empty();
    }

    /** 「编码 → 模块」映射（带缓存）。 */
    private Map<String, String> currentCodeModules() {
        Cached<Map<String, String>> cached = codeModules;
        if (cached != null && cached.isFresh(RULES_TTL_MS)) {
            return cached.value();
        }
        synchronized (this) {
            if (codeModules != null && codeModules.isFresh(RULES_TTL_MS)) {
                return codeModules.value();
            }
            Map<String, String> loaded = loadCodeModules();
            codeModules = new Cached<>(loaded, System.currentTimeMillis());
            return loaded;
        }
    }

    /**
     * 从 {@code module_code} 列装载归属映射。
     *
     * <p>读库失败时返回**空映射**并记 WARN —— 调用方会退回前缀表，
     * 于是「一次读库抖动」的后果只是回到改造前的行为，而不是整个模块门消失。</p>
     */
    private Map<String, String> loadCodeModules() {
        Map<String, String> map = new HashMap<>();
        try {
            for (SysPermission p : permissionMapper.selectCodeModuleCodes()) {
                if (p.getPermissionCode() != null && p.getModuleCode() != null) {
                    map.put(p.getPermissionCode().trim(), p.getModuleCode().trim());
                }
            }
            for (SysMenu m : menuMapper.selectCodeModuleCodes()) {
                if (m.getMenuCode() != null && m.getModuleCode() != null) {
                    // 权限码优先：同一个字符串同时出现在两张表时以权限表为准（它是鉴权的真源）
                    map.putIfAbsent(m.getMenuCode().trim(), m.getModuleCode().trim());
                }
            }
        } catch (Exception e) {
            log.warn("加载「编码 → 模块」归属列失败，本次退回前缀映射表兜底: {}", e.getMessage());
        }
        return Map.copyOf(map);
    }

    /** 前缀规则（已按匹配优先级排序）。 */
    private List<PrefixRule> currentRules() {
        Cached<List<PrefixRule>> cached = rules;
        if (cached != null && cached.isFresh(RULES_TTL_MS)) {
            return cached.value();
        }
        synchronized (this) {
            if (rules != null && rules.isFresh(RULES_TTL_MS)) {
                return rules.value();
            }
            List<PrefixRule> loaded = loadRules();
            rules = new Cached<>(loaded, System.currentTimeMillis());
            return loaded;
        }
    }

    /**
     * 某租户的**有效**开通模块集合（status=0 / deleted=0 / 未过期）。
     *
     * <p><b>不吞异常</b>：调用方需要能区分「确实没开通」与「这次读库失败了」。
     * 注意 {@code tenantId == null} 返回**空集合**（= 谁都别想用），
     * 所以调用方必须先自行判定租户上下文，不要把这个值直接当成判定结论。</p>
     */
    public Set<String> tenantModuleCodes(Long tenantId) {
        if (tenantId == null) {
            return Set.of();
        }
        Cached<Set<String>> cached = tenantModules.get(tenantId);
        if (cached != null && cached.isFresh(TENANT_TTL_MS)) {
            return cached.value();
        }
        List<SysTenantModule> rows = tenantModuleMapper.selectValidByTenantId(tenantId);
        LocalDateTime now = LocalDateTime.now();
        Set<String> loaded = rows.stream()
                .filter(m -> m.getExpireTime() == null || now.isBefore(m.getExpireTime()))
                .map(SysTenantModule::getModuleCode)
                .filter(c -> c != null && !c.isBlank())
                .collect(Collectors.toUnmodifiableSet());
        tenantModules.put(tenantId, new Cached<>(loaded, System.currentTimeMillis()));
        return loaded;
    }

    /**
     * 判断某模块对该租户是否已开通。
     *
     * <p>除了精确命中，还接受「开通记录里写的是更细的码」这一历史情况：
     * 迁移前 {@code sys_tenant_module.module_code} 出现过 {@code sale:order} 这类细粒度值，
     * 而映射表里的模块编码是 {@code sale}；两者应视为同一个模块已开通。</p>
     */
    public boolean isModuleOpen(Set<String> validCodes, String moduleCode) {
        if (validCodes == null || moduleCode == null) {
            return false;
        }
        if (validCodes.contains(moduleCode)) {
            return true;
        }
        String prefix = moduleCode + ":";
        for (String valid : validCodes) {
            if (valid != null && valid.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 便捷判定：某编码（权限码 / 菜单码）对某租户是否放行。**fail-open 取向**，用于菜单层这类
     * 「过滤会缩水导航」的场景；接口层的 403 判定请用 {@link #resolveModule} +
     * {@link #tenantModuleCodes} 自行组合（它需要知道被挡的是哪个模块好拼文案）。
     *
     * <p>三种情况一律放行：编码为空 / 派生不出模块 / {@code base}（平台通用）/
     * 读租户开通记录失败（记 ERROR）。</p>
     */
    public boolean isEntitled(Long tenantId, String code) {
        if (tenantId == null) {
            return true;
        }
        Optional<String> moduleOpt = resolveModule(code);
        if (moduleOpt.isEmpty() || BASE_MODULE.equalsIgnoreCase(moduleOpt.get())) {
            return true;
        }
        Set<String> valid;
        try {
            valid = tenantModuleCodes(tenantId);
        } catch (Exception e) {
            log.error("模块 entitlement 判定：读取租户开通记录失败，本次**放行**（fail-open）以避免导航/接口缩水。"
                    + "tenantId={}, code={}", tenantId, code, e);
            return true;
        }
        // 过渡口径：该租户在 sys_tenant_module 里**一行都没有**时按「平台尚未配置」放行，
        // 与菜单层 sys_tenant_menu 的既有口径一致。否则新注册（注册流程不写授权行）的租户
        // 会整站不可用；一旦平台真的配了行，立刻恢复严格判定。
        if (valid.isEmpty()) {
            log.warn("模块 entitlement：租户 {} 没有任何模块授权行，按「平台尚未配置」放行；code={}",
                    tenantId, code);
            return true;
        }
        return isModuleOpen(valid, moduleOpt.get());
    }

    /** 平台侧改动了「模块 → 权限码前缀」映射、或改了归属列后调用。 */
    public void evictRules() {
        rules = null;
        codeModules = null;
    }

    /** 平台侧开通/停用某租户的模块后调用，让判定立刻生效（不必等 TTL）。 */
    public void evictTenant(Long tenantId) {
        if (tenantId != null) {
            tenantModules.remove(tenantId);
        }
    }

    // ══════════════════════ 内部 ══════════════════════

    private List<PrefixRule> loadRules() {
        List<SysModulePermission> rows = modulePermissionMapper.selectList(
                new LambdaQueryWrapper<SysModulePermission>()
                        .eq(SysModulePermission::getDeleted, 0));

        List<SysModulePermission> ordered = rows.stream()
                .filter(r -> r.getPermissionPrefix() != null && !r.getPermissionPrefix().isBlank()
                        && r.getModuleCode() != null)
                .sorted(Comparator
                        .comparingInt((SysModulePermission r) -> r.getPermissionPrefix().trim().length()).reversed()
                        .thenComparing(SysModulePermission::getSort,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(r -> r.getPermissionPrefix().trim()))
                .toList();

        if (ordered.isEmpty()) {
            log.warn("模块 entitlement：sys_module_permission 无有效映射行 —— 「码 → 模块」解析将只剩归属列这一条路。"
                    + "若这是新环境，请确认迁移 V11.454.0 已执行。");
        }

        return ordered.stream()
                .map(r -> new PrefixRule(r.getPermissionPrefix().trim(), r.getModuleCode().trim()))
                .toList();
    }
}
