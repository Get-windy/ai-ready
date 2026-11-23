package cn.aiedge.base.event;

import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.security.PermissionCacheKeys;
import cn.aiedge.base.security.UnifiedPermissionCacheService;
import cn.aiedge.base.utils.SecurityUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Set;

/**
 * 权限变更 → 清理权限缓存的**唯一消费者**。
 *
 * <p><b>为什么需要它</b>（2026-09-28 实踩）：`PermissionChangeEvent` 一直有人发布
 * （角色/菜单/权限/用户角色的增删改都会发），但**全仓没有任何监听者**；
 * `UnifiedPermissionCacheService` 里那句 `redisTemplate.convertAndSend(CACHE_CHANNEL, ...)`
 * 的广播同样**没有订阅者**。结果是：改了角色权限或摘了角色，用户的权限缓存
 * （L1 Caffeine 30s + L2 Redis 300s + `PermissionServiceImpl` 自己那份 300s）
 * 不会被清 ⇒ **最长 5 分钟才生效**。收权存在安全窗口、配完看不到效果
 * （写验收脚本时实踩：改完立刻读，拿到的还是旧值）。</p>
 *
 * <p>清理粒度：</p>
 * <ul>
 *   <li>定向事件（带 {@code affectedUserIds}，如"给某人分配角色"）⇒ 只清那几个人；</li>
 *   <li>广播事件 ⇒ 清**整个租户**的用户 + 该租户的超管全集缓存
 *       （角色/菜单/权限的改动影响面就是整个租户；角色变更是低频管理动作，
 *        按角色反查持有者要额外索引，为省几毫秒不值得 —— 与
 *        {@code RoleInheritanceServiceImpl#evictTenantUserPermissions} 同一取舍原则）。</li>
 * </ul>
 *
 * <p>两个实现细节：</p>
 * <ol>
 *   <li>用 {@code @TransactionalEventListener(AFTER_COMMIT)}：在事务提交**之后**才清，
 *       否则并发请求可能把提交前的旧值又塞回缓存。控制器里发布的事件没有事务上下文，
 *       故必须带 {@code fallbackExecution = true}，否则那些事件根本不会被投递。</li>
 *   <li>清理失败一律吞掉（只记 warn）：配置本身已经生效，缓存有 TTL 兜底；
 *       让"清缓存失败"把一次成功的授权动作变成失败，才是更大的问题。</li>
 * </ol>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PermissionCacheEvictionListener {

    private final UnifiedPermissionCacheService permissionCacheService;
    private final SysUserMapper sysUserMapper;
    /** 清 core-api `PermissionServiceImpl` 那份 TTL 2 小时的历史缓存（键定义见 PermissionCacheKeys） */
    private final org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    /**
     * 清一个用户的权限/角色缓存。
     *
     * <p>必须**两份都清**：`UnifiedPermissionCacheService` 那份有 {@code invalidate()}，
     * 而 {@code PermissionServiceImpl} 那份（{@code permission:user:} / {@code role:user:}，
     * TTL **2 小时**）此前只有手动的 {@code /cache/refresh} 能清 —— 只清前者会让
     * "撤销角色后对方最长 2 小时仍有权限"。键的字面量统一在 {@link PermissionCacheKeys}。</p>
     */
    private void evictUser(Long userId) {
        permissionCacheService.invalidate(userId);
        try {
            // 缓存键含租户维度，按模式展开删除该用户在所有租户下的键
            for (String pattern : PermissionCacheKeys.patternsFor(userId)) {
                Set<String> keys = redisTemplate.keys(pattern);
                if (keys != null && !keys.isEmpty()) {
                    redisTemplate.delete(keys);
                }
            }
        } catch (Exception e) {
            log.warn("清理 PermissionServiceImpl 的二级缓存失败（TTL 兜底）: userId={}", userId, e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPermissionChange(PermissionChangeEvent event) {
        try {
            Set<Long> affected = event.getAffectedUserIds();
            if (affected != null && !affected.isEmpty()) {
                affected.forEach(this::evictUser);
                log.info("权限变更后清理缓存（定向）: type={}, 用户数={}",
                        event.getChangeType(), affected.size());
                return;
            }

            // 广播事件：优先用事件自带的租户；发布方没带时退回「当前操作人所在租户」
            // （平台管理员跨租户改配置时这里可能落到系统租户 —— 那种情况交给 TTL 兜底，
            //  不为了猜租户去查角色，避免为一个低频路径引入额外查询）
            Long tenantId = event.getTenantId() != null ? event.getTenantId() : SecurityUtils.getCurrentTenantId();
            if (tenantId == null) {
                log.debug("权限变更后无法确定租户，跳过主动清理（TTL 兜底）: type={}, desc={}",
                        event.getChangeType(), event.getDescription());
                return;
            }
            evictTenant(tenantId, event.getChangeType().name());
        } catch (Exception e) {
            log.warn("权限变更后清理缓存失败（缓存 TTL 会兜底）: type={}, desc={}",
                    event.getChangeType(), event.getDescription(), e);
        }
    }

    /** 清掉该租户全部用户的权限缓存 + 该租户的"超管全集"缓存 */
    private void evictTenant(Long tenantId, String changeType) {
        List<SysUser> users = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .select(SysUser::getId)
                .eq(SysUser::getTenantId, tenantId));
        int count = 0;
        for (SysUser user : users) {
            if (user.getId() != null) {
                evictUser(user.getId());
                count++;
            }
        }
        // 租户超管的权限集合按 tenantId 缓存（base + 已开通模块），角色/模块变更后同样要失效
        permissionCacheService.evictTenantAdminPermissions(tenantId);
        log.info("权限变更后清理缓存（整租户）: type={}, tenantId={}, 用户数={}", changeType, tenantId, count);
    }
}
