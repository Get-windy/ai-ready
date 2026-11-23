package cn.aiedge.base.security;

import cn.aiedge.base.config.SuperAdminConfig;
import cn.aiedge.base.config.TenantAdminConfig;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysPermissionMapper;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.base.websocket.SseNotificationService;
import cn.dev33.satoken.stp.StpUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 统一权限缓存服务
 *
 * 两级缓存策略:
 *   L1: Caffeine 本地缓存（30秒 TTL，用于高频读取，避免 Redis 压力）
 *   L2: Redis 集中缓存（5分钟 TTL，用于分布式环境下的缓存共享）
 *
 * 缓存失效机制:
 *   1. 权限变更 → 删除 Redis 缓存
 *   2. 通过 Redis Pub/Sub 通知所有实例
 *   3. 各实例收到通知后清空本地 Caffeine 缓存
 *
 * 废弃的旧缓存:
 *   - StpInterfaceImpl 中的 5min Redis 缓存 → 由此服务统一管理
 *   - PermissionCacheManager 30min 缓存 → 由此服务统一管理
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class UnifiedPermissionCacheService {

    private final StringRedisTemplate redisTemplate;
    private final SysUserService userService;
    private final SseNotificationService sseService;
    private final SuperAdminConfig superAdminConfig;
    private final TenantAdminConfig tenantAdminConfig;
    private final SysPermissionMapper permissionMapper;

    // 可选：Redis listener 用于接收缓存失效通知
    private RedisMessageListenerContainer listenerContainer;

    // L1: Caffeine 本地缓存（30秒 TTL，最多 10000 个用户）。
    // 键是「租户:用户」而不是裸 userId：角色/权限按租户算，act-as 会算出不同结果（见 PermissionCacheKeys#tenantScoped）。
    private final Cache<String, List<String>> permissionLocalCache = Caffeine.newBuilder()
            .expireAfterWrite(30, TimeUnit.SECONDS)
            .maximumSize(10_000)
            .recordStats()
            .build();

    private final Cache<String, List<String>> roleLocalCache = Caffeine.newBuilder()
            .expireAfterWrite(30, TimeUnit.SECONDS)
            .maximumSize(10_000)
            .recordStats()
            .build();

    /**
     * 租户超管权限集合：{@code tenantId → 该租户已开通模块下的全部权限码}。
     *
     * <p>与用户级缓存分开：它按**租户**维度算（同一租户的所有超管共享一份），
     * 30 秒 TTL 与本地缓存的量级一致 —— 新开通/停用模块后最多 30 秒生效，
     * 需要立即生效时调 {@link #evictTenantAdminPermissions(Long)}。</p>
     */
    private final Cache<Long, List<String>> tenantAdminPermCache = Caffeine.newBuilder()
            .expireAfterWrite(30, TimeUnit.SECONDS)
            .maximumSize(2_000)
            .recordStats()
            .build();

    // 键前缀统一在 PermissionCacheKeys（本类那份 + core-api PermissionServiceImpl 那份）
    private static final String PERMISSION_REDIS_PREFIX = PermissionCacheKeys.UNIFIED_PERMISSION;
    private static final String ROLE_REDIS_PREFIX = PermissionCacheKeys.UNIFIED_ROLE;
    private static final long REDIS_TTL_SECONDS = 300; // 5分钟
    private static final String CACHE_CHANNEL = "permission:cache:change";

    /**
     * 获取用户权限列表
     */
    public List<String> getPermissions(Long userId) {
        if (userId == null) return new ArrayList<>();

        // 平台超管：始终全权限。
        // 为什么要在角色判定之前：角色是按**当前租户**算的，平台超管的 SUPER_ADMIN
        // 角色只挂在系统租户上；「以某租户身份查看」后角色集合里没有它，
        // 按角色判定会让超管在 act-as 期间失去所有平台权限（2026-11-22 实测
        // act-as 后预览接口 403 print:format:view）。会话里的 tenantScopeExempt
        // 标记是登录时写入的平台身份，与租户无关，正是这里要用的信号。
        if (isCurrentUserPlatformAdmin(userId)) {
            List<String> allPerms = new ArrayList<>();
            allPerms.add("*");
            return allPerms;
        }

        // 超级管理员角色检查：拥有所有权限
        List<String> roles = getRoles(userId);
        if (roles != null && superAdminConfig.hasSuperAdminRole(roles)) {
            List<String> allPerms = new ArrayList<>();
            allPerms.add("*");  // 通配符权限，表示拥有所有权限
            return allPerms;
        }

        // 租户超管：本租户内最高权限（用户口径 2026-09-28）。
        // 必须排在下面两级缓存**之前** —— 它的集合按 tenantId 算，不是按 userId 逐条授权的那份。
        // 身份判定走**角色**（roles 已在上方取出），不再看 sys_user.is_tenant_admin 字段：
        // 字段那份权威会导致「在角色页摘掉 TENANT_ADMIN 并不降权」。
        List<String> tenantAdminPerms = resolveTenantAdminPermissions(userId, roles);
        if (tenantAdminPerms != null && !tenantAdminPerms.isEmpty()) {
            return tenantAdminPerms;
        }

        // 缓存键带租户维度（角色/权限按当前租户算）。
        String cacheKey = PermissionCacheKeys.unifiedPermission(userId);

        // L1: 本地缓存
        List<String> perms = permissionLocalCache.getIfPresent(cacheKey);
        if (perms != null) {
            return perms;
        }

        // L2: Redis 缓存
        String json = redisTemplate.opsForValue().get(cacheKey);
        if (json != null && !json.isEmpty()) {
            try {
                perms = cn.hutool.json.JSONUtil.toList(json, String.class);
                permissionLocalCache.put(cacheKey, perms);
                return perms;
            } catch (Exception e) {
                log.warn("解析权限 Redis 缓存失败: userId={}, error={}", userId, e.getMessage());
                redisTemplate.delete(cacheKey);
            }
        }

        // 数据库查询
        perms = userService.getUserPermissionCodes(userId);
        if (perms == null) {
            perms = new ArrayList<>();
        }

        // 写入 Redis 缓存
        final List<String> finalPerms = perms;
        try {
            redisTemplate.opsForValue().set(cacheKey,
                    cn.hutool.json.JSONUtil.toJsonStr(finalPerms),
                    REDIS_TTL_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入权限 Redis 缓存失败: userId={}, error={}", userId, e.getMessage());
        }

        // 写入本地缓存
        permissionLocalCache.put(cacheKey, finalPerms);

        return finalPerms;
    }

    /**
     * 被查询的用户是否就是当前会话里的平台超管。
     * 只有「查自己」时才认会话标记，避免管理员查别人权限时被误判成全权限。
     */
    private boolean isCurrentUserPlatformAdmin(Long userId) {
        try {
            return StpUtil.getLoginIdAsLong() == userId.longValue()
                    && cn.aiedge.base.config.MyBatisPlusConfig.isTenantScopeExempt();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 租户超管在**本租户内**的全权集合；非租户超管返回 {@code null}（调用方继续走逐条授权）。
     *
     * <p>口径来自用户 2026-09-28：「租户级的超管应该拥有该租户所有权限，最高权限，
     * 包括配置租户内所有权限」。实现为「按该租户**已开通的模块**取权限码全集」，
     * 好处是**新增权限码自动生效** —— 不必再回头往 TENANT_ADMIN 角色里补授权
     * （历史上多次出现「新功能只有平台超管能用」，根因就是漏补一条授权）。</p>
     *
     * <p><b>身份判定走角色</b>（2026-09-28 用户裁定「都应该是角色，不是标记」）：
     * 由 {@link TenantAdminConfig} 决定哪些角色码算租户超管（默认 {@code TENANT_ADMIN}），
     * 与平台超管 {@link SuperAdminConfig} 同一模式。这样「在角色页摘掉 TENANT_ADMIN」
     * 就真的降权了。</p>
     *
     * <p>天然不含平台专属权限：{@code system} 模块只开给系统租户，
     * 客户租户的 {@code sys_tenant_module} 里没有它 ⇒ 取不到任何 {@code system:*} 码。</p>
     *
     * <p><b>失败返回 {@code null} 而非空列表</b>：空列表等于「此人没有任何权限」，
     * 会把一次读库抖动放大成全站 403；返回 null 则回退逐条授权，最坏只少几条码。</p>
     */
    private List<String> resolveTenantAdminPermissions(Long userId, List<String> roles) {
        try {
            if (!tenantAdminConfig.hasTenantAdminRole(roles)) {
                return null;
            }
            SysUser user = userService.getById(userId);
            if (user == null || user.getTenantId() == null) {
                return null;
            }
            return tenantAdminPermCache.get(user.getTenantId(), tid -> {
                List<String> loaded = permissionMapper.selectCodesByTenantModules(tid);
                return loaded == null ? new ArrayList<>() : loaded;
            });
        } catch (Exception e) {
            log.warn("解析租户超管权限失败，回退到逐条授权: userId={}", userId, e);
            return null;
        }
    }

    /**
     * 清掉某租户的超管权限缓存。
     *
     * <p>模块开通/停用后调用（否则最长 30 秒才生效）。缓存的 TTL 是兜底，不是唯一保障。</p>
     */
    public void evictTenantAdminPermissions(Long tenantId) {
        if (tenantId != null) {
            tenantAdminPermCache.invalidate(tenantId);
        }
    }

    /**
     * 获取用户角色列表
     */
    public List<String> getRoles(Long userId) {
        if (userId == null) return new ArrayList<>();

        // 缓存键带租户维度（角色按当前租户算）。
        String cacheKey = PermissionCacheKeys.unifiedRole(userId);

        // L1: 本地缓存
        List<String> roles = roleLocalCache.getIfPresent(cacheKey);
        if (roles != null) {
            return roles;
        }

        // L2: Redis 缓存
        String json = redisTemplate.opsForValue().get(cacheKey);
        if (json != null && !json.isEmpty()) {
            try {
                roles = cn.hutool.json.JSONUtil.toList(json, String.class);
                roleLocalCache.put(cacheKey, roles);
                return roles;
            } catch (Exception e) {
                log.warn("解析角色 Redis 缓存失败: userId={}, error={}", userId, e.getMessage());
                redisTemplate.delete(cacheKey);
            }
        }

        // 数据库查询
        roles = userService.getUserRoleCodes(userId);
        if (roles == null) {
            roles = new ArrayList<>();
        }

        // 写入 Redis 缓存
        final List<String> finalRoles = roles;
        try {
            redisTemplate.opsForValue().set(cacheKey,
                    cn.hutool.json.JSONUtil.toJsonStr(finalRoles),
                    REDIS_TTL_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入角色 Redis 缓存失败: userId={}, error={}", userId, e.getMessage());
        }

        // 写入本地缓存
        roleLocalCache.put(cacheKey, finalRoles);

        return finalRoles;
    }

    /**
     * 使指定用户的权限缓存失效（权限变更时调用）
     */
    public void invalidate(Long userId) {
        if (userId == null) return;

        // 清除本地缓存（该用户在所有租户维度下的条目）
        invalidateLocalFor(userId);

        // 清除 Redis 缓存（该用户在所有租户维度下的键）
        deleteRedisKeysFor(userId);

        // 广播失效通知到其他实例
        try {
            redisTemplate.convertAndSend(CACHE_CHANNEL, userId.toString());
        } catch (Exception e) {
            log.warn("发送缓存失效广播失败: userId={}, error={}", userId, e.getMessage());
        }

        log.info("权限缓存已失效: userId={}", userId);

        // 通过 SSE 通知该用户的前端页面立即刷新权限缓存
        sseService.notifyCacheInvalidation(userId);
    }

    /**
     * 刷新用户权限缓存（清除后重新加载）
     */
    public List<String> refreshPermissions(Long userId) {
        invalidate(userId);
        return getPermissions(userId);
    }

    /**
     * 刷新用户角色缓存
     */
    public List<String> refreshRoles(Long userId) {
        invalidate(userId);
        return getRoles(userId);
    }

    /**
     * 获取缓存统计信息
     */
    public String getStats() {
        return String.format(
            "PermissionCache: hitRate=%.2f, evictions=%d, size=%d | RoleCache: hitRate=%.2f, evictions=%d, size=%d",
            permissionLocalCache.stats().hitRate(),
            permissionLocalCache.stats().evictionCount(),
            permissionLocalCache.estimatedSize(),
            roleLocalCache.stats().hitRate(),
            roleLocalCache.stats().evictionCount(),
            roleLocalCache.estimatedSize()
        );
    }

    /**
     * 清除指定用户的权限缓存（供 CacheEvictor 调用）
     * 等同于 invalidate 但不发送 Redis Pub/Sub 通知（避免重复广播）
     */
    public void evictUserCache(Long userId) {
        if (userId == null) return;
        invalidateLocalFor(userId);
        deleteRedisKeysFor(userId);
        log.debug("用户权限缓存已清除: userId={}", userId);
    }

    /** 清掉该用户在所有租户维度下的本地缓存条目（键形如 {@code <tenantId>:<userId>}） */
    private void invalidateLocalFor(Long userId) {
        String suffix = ":" + userId;
        permissionLocalCache.asMap().keySet().removeIf(k -> k.endsWith(suffix));
        roleLocalCache.asMap().keySet().removeIf(k -> k.endsWith(suffix));
    }

    /** 清掉该用户在所有租户维度下的 Redis 缓存键（模式见 {@link PermissionCacheKeys#patternsFor}） */
    private void deleteRedisKeysFor(Long userId) {
        for (String pattern : PermissionCacheKeys.patternsFor(userId)) {
            Set<String> keys = redisTemplate.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        }
    }

    /**
     * 清除所有用户的权限缓存（供 CacheEvictor 调用）
     */
    public void evictAllCache() {
        permissionLocalCache.invalidateAll();
        roleLocalCache.invalidateAll();
        // 使用 SCAN 命令批量删除 Redis 缓存键
        try {
            var permKeys = redisTemplate.keys(PERMISSION_REDIS_PREFIX + "*");
            if (permKeys != null && !permKeys.isEmpty()) {
                redisTemplate.delete(permKeys);
            }
            var roleKeys = redisTemplate.keys(ROLE_REDIS_PREFIX + "*");
            if (roleKeys != null && !roleKeys.isEmpty()) {
                redisTemplate.delete(roleKeys);
            }
        } catch (Exception e) {
            log.warn("批量清除Redis缓存失败: {}", e.getMessage());
        }
        log.info("所有用户权限缓存已清除");
    }

    @PostConstruct
    public void init() {
        log.info("统一权限缓存服务已初始化 (L1: Caffeine 30s, L2: Redis 5min)");
    }

    @PreDestroy
    public void destroy() {
        permissionLocalCache.invalidateAll();
        roleLocalCache.invalidateAll();
        log.info("统一权限缓存服务已关闭，本地缓存已清空");
    }
}
