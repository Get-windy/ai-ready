package cn.aiedge.base.security;

import java.util.List;

/**
 * 权限相关缓存的 **Redis 键前缀**（全仓唯一定义处）。
 *
 * <p><b>为什么要集中定义</b>（2026-09-28 实踩）：这套系统里同一个用户的权限码被**缓存了两份**，
 * 用的是两组不同的键、由两个类各自维护：</p>
 * <ul>
 *   <li>{@link UnifiedPermissionCacheService}：{@code up:perms:} / {@code up:roles:}
 *       （L1 Caffeine 30s + L2 Redis 300s，有 {@code invalidate()} 可清）；</li>
 *   <li>{@code PermissionServiceImpl}（core-api）：{@code permission:user:} / {@code role:user:}
 *       （Redis，**TTL 2 小时**，此前只有手动的 {@code /cache/refresh} 能清）。</li>
 * </ul>
 *
 * <p>后果：改了角色只清第一份，第二份最长 2 小时才过期 ⇒「收权了但对方仍有权限」。
 * 现在键的字面量集中在这里，{@code PermissionCacheEvictionListener} 一次清全两组，
 * 谁也不需要再写魔法字符串。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class PermissionCacheKeys {

    /** {@link UnifiedPermissionCacheService}：用户权限码（L2 Redis） */
    public static final String UNIFIED_PERMISSION = "up:perms:";

    /** {@link UnifiedPermissionCacheService}：用户角色码（L2 Redis） */
    public static final String UNIFIED_ROLE = "up:roles:";

    /** {@code PermissionServiceImpl} 的权限码缓存（历史遗留的第二层，TTL 2 小时） */
    public static final String SERVICE_PERMISSION = "permission:user:";

    /** {@code PermissionServiceImpl} 的角色码缓存（历史遗留的第二层，TTL 2 小时） */
    public static final String SERVICE_ROLE = "role:user:";

    private PermissionCacheKeys() {
    }

    /**
     * 缓存键的租户维度：{@code <tenantId>:<userId>}。
     *
     * <p><b>为什么必须带租户</b>：角色与权限都是按当前租户算出来的
     * （{@code sys_user_role} 行本身带 tenant_id）。平台超管「以某租户身份查看」后，
     * 同一 userId 在不同租户下的角色集合可能完全不同。键若只有 userId：
     * 一次 act-as 计算出的「租户内角色」会被后续未切换的会话命中，
     * 表现为超管在后续登录时 {@code hasRole(SUPER_ADMIN)} 误判为 false
     * （2026-11-22 实测：切换租户后重新登录，切换接口返回「仅平台管理员…」）。</p>
     */
    public static String tenantScoped(Long userId) {
        Long tenantId = cn.aiedge.base.config.MyBatisPlusConfig.getCurrentTenantIdValue();
        return (tenantId == null ? 0L : tenantId) + ":" + userId;
    }

    public static String unifiedPermission(Long userId) {
        return UNIFIED_PERMISSION + tenantScoped(userId);
    }

    public static String unifiedRole(Long userId) {
        return UNIFIED_ROLE + tenantScoped(userId);
    }

    public static String servicePermission(Long userId) {
        return SERVICE_PERMISSION + tenantScoped(userId);
    }

    public static String serviceRole(Long userId) {
        return SERVICE_ROLE + tenantScoped(userId);
    }

    /**
     * 某用户在**两份缓存**里、**所有租户维度**下的键模式（缓存失效时一次清干净）。
     * 调用方按这些模式做 KEYS 展开后批量删除。
     */
    public static List<String> patternsFor(Long userId) {
        String suffix = ":" + userId;
        return List.of(
                UNIFIED_PERMISSION + "*" + suffix,
                UNIFIED_ROLE + "*" + suffix,
                SERVICE_PERMISSION + "*" + suffix,
                SERVICE_ROLE + "*" + suffix);
    }
}
