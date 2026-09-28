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

    /** 某用户在**两份缓存**里的全部键（缓存失效时一次清干净） */
    public static List<String> allFor(Long userId) {
        String id = String.valueOf(userId);
        return List.of(
                UNIFIED_PERMISSION + id,
                UNIFIED_ROLE + id,
                SERVICE_PERMISSION + id,
                SERVICE_ROLE + id);
    }
}
