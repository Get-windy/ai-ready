package cn.aiedge.permission.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.config.SuperAdminConfig;
import cn.aiedge.base.entity.SysDataScope;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysRolePermission;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.base.mapper.RoleMapper;
import cn.aiedge.base.entity.SysPermission;
import cn.aiedge.base.mapper.SysPermissionMapper;
import cn.aiedge.base.mapper.SysRolePermissionMapper;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.service.SysDataScopeService;
import cn.aiedge.permission.service.PermissionService;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 权限服务实现
 * 基于 Sa-Token 和 Redis 缓存
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PermissionServiceImpl implements PermissionService {

    private final RedisTemplate<String, Object> redisTemplate;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysUserMapper sysUserMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;
    private final SysPermissionMapper sysPermissionMapper;
    private final RoleMapper roleMapper;
    private final SuperAdminConfig superAdminConfig;
    private final cn.aiedge.base.service.AdminRoleGuard adminRoleGuard;
    private final SysDataScopeService sysDataScopeService;
    private final cn.aiedge.base.service.SysSodRuleService sysSodRuleService;
    
    // 键的字面量与租户维度统一在 cn.aiedge.base.security.PermissionCacheKeys：
    // 本类这份缓存（TTL 2 小时）是**第二层**，core-base 的 PermissionCacheEvictionListener
    // 在权限变更时会连它一起清 —— 两边共用同一组常量，避免改了一处另一处漏掉。
    // 键含 tenantId：角色/权限按租户算，act-as 后不同租户的同一用户必须各自缓存。
    private static final long CACHE_EXPIRE_HOURS = 2;

    // ==================== 当前用户信息 ====================

    @Override
    public Long getCurrentUserId() {
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Long getCurrentTenantId() {
        try {
            Object tenantId = StpUtil.getSession().get("tenantId");
            return tenantId != null ? Long.valueOf(tenantId.toString()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Long getCurrentUserDeptId() {
        try {
            Object deptId = StpUtil.getSession().get("deptId");
            return deptId != null ? Long.valueOf(deptId.toString()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Set<Long> getCurrentUserDeptAndChildIds() {
        try {
            Object deptIds = StpUtil.getSession().get("deptAndChildIds");
            if (deptIds instanceof Set) {
                return (Set<Long>) deptIds;
            }
        } catch (Exception e) {
            log.debug("获取用户部门及子部门失败: {}", e.getMessage());
        }
        return Collections.emptySet();
    }

    /**
     * 当前会话的行级数据范围（0 全部 / 1 本部门 / 2 本部门及以下 / 3 仅本人 / 4 自定义）。
     *
     * <p><b>取不到时 fail-closed 到「仅本人」（3），绝不回落 0（全部）</b>：Session 缺键可能是
     * 旧 token（签发时还没写入该键）或读取异常 —— 这两种情况下把「不知道范围」当成
     * 「全部可见」正是最危险的 fail-open。登录链路 {@code SysUserServiceImpl#applyDataScopeContext}
     * 的失败方向同样是 3，这里保持一致。</p>
     */
    @Override
    public Integer getCurrentUserDataScope() {
        try {
            Object dataScope = StpUtil.getSession().get("dataScope");
            if (dataScope == null) {
                log.warn("会话缺少 dataScope，按「仅本人」处理；请重新登录以刷新权限上下文");
                return 3;
            }
            return Integer.valueOf(dataScope.toString());
        } catch (Exception e) {
            log.warn("读取 dataScope 失败，按「仅本人」处理: {}", e.getMessage());
            return 3;
        }
    }

    // ==================== 行级数据权限：启用表清单 ====================

    /** 「已启用数据权限控制」的表名（小写）缓存 */
    private volatile Set<String> enabledDataScopeTablesCache = Set.of();
    private volatile long enabledDataScopeTablesExpireAt = 0L;
    /** 防重入标志：加载过程中本方法会经拦截器被再次调用（见方法内注释） */
    private final java.util.concurrent.atomic.AtomicBoolean loadingDataScopeTables =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 缓存有效期：管理员在「数据范围」改配置后最多 1 分钟生效（避免每条 SQL 都查库） */
    private static final long DATA_SCOPE_TABLE_CACHE_TTL_MS = 60_000L;

    /**
     * 已启用数据权限控制的表名集合（小写）。
     *
     * <p>对标用友「数据权限控制设置」：先在「数据范围」里为哪些业务对象配置规则，
     * 这些表才进入本集合，行级拦截器据此决定要不要给该表的查询注入过滤条件。</p>
     *
     * <p><b>返回空集合时拦截器直接返回</b>（当前 sys_data_scope 为 0 行，即默认状态），
     * 所以本机制「不配置就完全不影响现有查询」。</p>
     */
    @Override
    public Set<String> getEnabledDataScopeTables() {
        long now = System.currentTimeMillis();
        if (now < enabledDataScopeTablesExpireAt) {
            return enabledDataScopeTablesCache;
        }
        // 🔴 防重入（本轮实踩 StackOverflowError，栈深 242 层）：
        //    本方法要查 sys_data_scope 表，而**这条查询自己也会经过数据权限拦截器**
        //    → beforeQuery → resolveDataScopeTable → 又回到本方法 → 无限递归。
        //    正在加载时直接返回上一次的快照（首次为不可变空集合），宁可这一轮不注入，
        //    也不能让拦截器把应用打成栈溢出。
        if (!loadingDataScopeTables.compareAndSet(false, true)) {
            return enabledDataScopeTablesCache;
        }
        try {
            List<SysDataScope> rows = sysDataScopeService.list(
                    new LambdaQueryWrapper<SysDataScope>()
                            .eq(SysDataScope::getStatus, 1)
                            .select(SysDataScope::getTargetTable));
            enabledDataScopeTablesCache = rows.stream()
                    .map(SysDataScope::getTargetTable)
                    .filter(StrUtil::isNotBlank)
                    .map(t -> t.toLowerCase().trim())
                    .collect(Collectors.toSet());
        } catch (Exception e) {
            log.debug("加载「已启用数据权限的表」失败: {}", e.getMessage());
            enabledDataScopeTablesCache = Set.of();
        } finally {
            enabledDataScopeTablesExpireAt = now + DATA_SCOPE_TABLE_CACHE_TTL_MS;
            loadingDataScopeTables.set(false);
        }
        return enabledDataScopeTablesCache;
    }

    @Override
    public List<SysDataScope> getUserCustomDataScopes(String tableName) {
        try {
            Long userId = getCurrentUserId();
            if (userId == null) return List.of();
            List<Long> roleIds = getUserRoleIds(userId);
            if (roleIds.isEmpty()) return List.of();

            if (tableName != null) {
                return sysDataScopeService.getByRoleAndTable(roleIds, tableName);
            }
            return sysDataScopeService.getByRoleIds(roleIds);
        } catch (Exception e) {
            log.debug("获取自定义数据权限规则失败: {}", e.getMessage());
            return List.of();
        }
    }

    // ==================== 权限查询 ====================

    @Override
    public Set<String> getCurrentUserPermissions() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return Collections.emptySet();
        }
        
        List<String> permissions = getUserPermissionCodes(userId);
        return new HashSet<>(permissions);
    }

    @Override
    public Set<String> getCurrentUserRoles() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return Collections.emptySet();
        }
        
        List<String> roles = getUserRoleCodes(userId);
        return new HashSet<>(roles);
    }

    @Override
    public boolean isSuperAdmin() {
        Set<String> roles = getCurrentUserRoles();
        return superAdminConfig.hasSuperAdminRole(roles);
    }

    @Override
    public boolean hasPermission(String permissionCode) {
        if (StrUtil.isBlank(permissionCode)) {
            return true;
        }
        
        if (isSuperAdmin()) {
            return true;
        }
        
        return getCurrentUserPermissions().contains(permissionCode);
    }

    @Override
    public boolean hasRole(String roleCode) {
        if (StrUtil.isBlank(roleCode)) {
            return true;
        }
        
        if (isSuperAdmin()) {
            return true;
        }
        
        return getCurrentUserRoles().contains(roleCode);
    }

    // ==================== 用户权限管理 ====================

    @Override
    public List<String> getUserPermissionCodes(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        
        // 尝试从缓存获取
        String cacheKey = cn.aiedge.base.security.PermissionCacheKeys.servicePermission(userId);
        List<String> cached = getCachedPermissions(cacheKey);
        if (cached != null) {
            return cached;
        }
        
        // 从 Sa-Token 获取权限列表
        List<String> permissions = StpUtil.getPermissionList(userId);
        
        // 缓存结果
        cachePermissions(cacheKey, permissions);
        
        return permissions != null ? permissions : Collections.emptyList();
    }

    @Override
    public List<String> getUserRoleCodes(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        
        // 尝试从缓存获取
        String cacheKey = cn.aiedge.base.security.PermissionCacheKeys.serviceRole(userId);
        List<String> cached = getCachedPermissions(cacheKey);
        if (cached != null) {
            return cached;
        }
        
        // 从 Sa-Token 获取角色列表
        List<String> roles = StpUtil.getRoleList(userId);
        
        // 缓存结果
        cachePermissions(cacheKey, roles);
        
        return roles != null ? roles : Collections.emptyList();
    }

    @Override
    public List<Long> getUserRoleIds(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }

        try {
            List<SysUserRole> userRoles = sysUserRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRole>()
                            .eq(SysUserRole::getUserId, userId));

            return userRoles.stream()
                    .map(SysUserRole::getRoleId)
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.error("查询用户角色ID列表失败: userId={}, error={}", userId, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignUserRoles(Long userId, Long tenantId, List<Long> roleIds) {
        if (userId == null || tenantId == null || CollUtil.isEmpty(roleIds)) {
            log.warn("分配用户角色参数不完整: userId={}, tenantId={}, roleIds={}", userId, tenantId, roleIds);
            return;
        }
        // 租户归属校验：非平台超管只能给本租户的用户授权。
        // sys_user_role 的写入带 tenantId，若不校验目标用户归属，可按 userId 跨租户挂角色
        // （sys_role_permission / sys_user_role 的隔离口径不统一，跨租户边会污染对方权限）。
        if (!MyBatisPlusConfig.isTenantScopeExempt()) {
            SysUser target = sysUserMapper.selectById(userId);
            if (target == null || target.getTenantId() == null || !tenantId.equals(target.getTenantId())) {
                throw new RuntimeException("目标用户不存在或不属于当前租户");
            }
        }
        // 预置管理员角色（平台超管 / 租户超管）：唯一持有 + 不可撤销（与
        // SysUserServiceImpl#assignRoles 同一道守卫，两条写入路径口径必须一致）
        adminRoleGuard.assertAdminRoleChange(userId, roleIds);

        // 角色作用域校验
        try {
            Collection<SysRole> roles = roleMapper.selectBatchIds(roleIds);
            if (roles.size() != roleIds.size()) {
                log.warn("部分角色不存在: roleIds={}", roleIds);
                throw new RuntimeException("部分角色不存在");
            }
            Map<Long, SysRole> roleMap = roles.stream().collect(Collectors.toMap(SysRole::getId, r -> r));
            boolean hasTenantContext = tenantId != null;
            for (Long roleId : roleIds) {
                SysRole role = roleMap.get(roleId);
                if (role == null) continue;
                if ("PLATFORM".equals(role.getScope()) && hasTenantContext) {
                    throw new RuntimeException("不能将平台级角色「" + role.getRoleName() + "」分配给租户用户");
                }
                if ("TENANT".equals(role.getScope()) && !hasTenantContext) {
                    throw new RuntimeException("不能将租户级角色「" + role.getRoleName() + "」分配给平台用户");
                }
            }
        } catch (RuntimeException e) {
            log.warn("角色作用域校验失败: {}", e.getMessage());
            throw e;
        }

        // SoD（职责分离）校验：检查新角色集合内部是否有互斥
        try {
            java.util.List<Long> conflictingRoleIds = sysSodRuleService.findConflictingRoleIds(roleIds);
            if (!conflictingRoleIds.isEmpty()) {
                String conflictNames = roleMapper.selectBatchIds(conflictingRoleIds).stream()
                        .map(SysRole::getRoleName).collect(java.util.stream.Collectors.joining(", "));
                log.warn("SoD 校验失败: 角色[{}]存在互斥", conflictNames);
                throw new RuntimeException("职责分离冲突：角色「" + conflictNames + "」互斥，不能同时分配");
            }
        } catch (RuntimeException e) {
            log.warn("SoD 校验失败: {}", e.getMessage());
            throw e;
        }

        try {
            // 1. 删除该用户在该租户下的现有角色关联
            sysUserRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>()
                    .eq(SysUserRole::getUserId, userId)
                    .eq(SysUserRole::getTenantId, tenantId));

            // 2. 插入新的用户角色关联
            List<SysUserRole> userRoles = roleIds.stream()
                    .map(roleId -> new SysUserRole()
                            .setUserId(userId)
                            .setTenantId(tenantId)
                            .setRoleId(roleId))
                    .collect(Collectors.toList());

            for (SysUserRole userRole : userRoles) {
                sysUserRoleMapper.insert(userRole);
            }

            // 3. 刷新权限缓存
            refreshUserPermissionCache(userId);
            log.info("用户角色分配完成: userId={}, tenantId={}, roleIds={}", userId, tenantId, roleIds);
        } catch (Exception e) {
            log.error("分配用户角色失败: userId={}, tenantId={}, error={}", userId, tenantId, e.getMessage(), e);
            throw new RuntimeException("分配用户角色失败: " + e.getMessage(), e);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearUserRoles(Long userId) {
        if (userId == null) {
            return;
        }
        assertUserInCurrentTenant(userId);

        try {
            // 删除该用户的所有角色关联
            sysUserRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>()
                    .eq(SysUserRole::getUserId, userId));

            refreshUserPermissionCache(userId);
            log.info("用户角色已清除: userId={}", userId);
        } catch (Exception e) {
            log.error("清除用户角色失败: userId={}, error={}", userId, e.getMessage(), e);
            throw new RuntimeException("清除用户角色失败: " + e.getMessage(), e);
        }
    }

    // ==================== 角色权限管理 ====================

    @Override
    public List<Long> getRolePermissionIds(Long roleId) {
        if (roleId == null) {
            return Collections.emptyList();
        }

        try {
            List<SysRolePermission> rolePermissions = sysRolePermissionMapper.selectList(
                    new LambdaQueryWrapper<SysRolePermission>()
                            .eq(SysRolePermission::getRoleId, roleId));

            return rolePermissions.stream()
                    .map(SysRolePermission::getPermissionId)
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.error("查询角色权限ID列表失败: roleId={}, error={}", roleId, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignRolePermissions(Long roleId, Long tenantId, List<Long> permissionIds) {
        if (roleId == null || tenantId == null || CollUtil.isEmpty(permissionIds)) {
            log.warn("分配角色权限参数不完整: roleId={}, tenantId={}, permissionIds={}", roleId, tenantId, permissionIds);
            return;
        }
        // 角色归属校验：sys_role_permission 在租户拦截器里是平台级表，
        // 不校验角色租户即可给别的租户的角色写入权限（跨租户提权）。
        if (!MyBatisPlusConfig.isTenantScopeExempt()) {
            SysRole role = roleMapper.selectById(roleId);
            if (role == null || !tenantId.equals(role.getTenantId())) {
                throw new RuntimeException("角色不存在或不属于当前租户");
            }
        }

        try {
            // 1. 删除该角色在该租户下的现有权限关联
            sysRolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                    .eq(SysRolePermission::getRoleId, roleId)
                    .eq(SysRolePermission::getTenantId, tenantId));

            // 2. 插入新的角色权限关联
            List<SysRolePermission> rolePermissions = permissionIds.stream()
                    .map(permissionId -> new SysRolePermission()
                            .setRoleId(roleId)
                            .setTenantId(tenantId)
                            .setPermissionId(permissionId))
                    .collect(Collectors.toList());

            for (SysRolePermission rolePermission : rolePermissions) {
                sysRolePermissionMapper.insert(rolePermission);
            }

            // 3. 清除拥有该角色的所有用户的权限缓存
            clearAffectedUserCaches(roleId);

            log.info("角色权限分配完成: roleId={}, tenantId={}, permissionIds={}", roleId, tenantId, permissionIds);
        } catch (Exception e) {
            log.error("分配角色权限失败: roleId={}, tenantId={}, error={}", roleId, tenantId, e.getMessage(), e);
            throw new RuntimeException("分配角色权限失败: " + e.getMessage(), e);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearRolePermissions(Long roleId) {
        if (roleId == null) {
            return;
        }
        assertRoleInCurrentTenant(roleId);

        try {
            // 删除该角色的所有权限关联
            sysRolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                    .eq(SysRolePermission::getRoleId, roleId));

            // 清除拥有该角色的所有用户的权限缓存
            clearAffectedUserCaches(roleId);

            log.info("角色权限已清除: roleId={}", roleId);
        } catch (Exception e) {
            log.error("清除角色权限失败: roleId={}, error={}", roleId, e.getMessage(), e);
            throw new RuntimeException("清除角色权限失败: " + e.getMessage(), e);
        }
    }

    /**
     * 非平台超管的租户归属守卫：目标用户必须属于当前会话租户。
     * <p>平台超管（{@link MyBatisPlusConfig#isTenantScopeExempt()}）保留跨租户运维能力。</p>
     */
    private void assertUserInCurrentTenant(Long userId) {
        if (MyBatisPlusConfig.isTenantScopeExempt()) {
            return;
        }
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        SysUser user = userId == null ? null : sysUserMapper.selectById(userId);
        if (tenantId == null || user == null || !tenantId.equals(user.getTenantId())) {
            throw new RuntimeException("目标用户不存在或不属于当前租户");
        }
    }

    /**
     * 非平台超管的租户归属守卫：目标角色必须属于当前会话租户。
     */
    private void assertRoleInCurrentTenant(Long roleId) {
        if (MyBatisPlusConfig.isTenantScopeExempt()) {
            return;
        }
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        SysRole role = roleId == null ? null : roleMapper.selectById(roleId);
        if (tenantId == null || role == null || !tenantId.equals(role.getTenantId())) {
            throw new RuntimeException("角色不存在或不属于当前租户");
        }
    }

    // ==================== 权限验证 ====================

    @Override
    public boolean checkApiPermission(Long userId, String apiPath, String method) {
        if (userId == null || StrUtil.isBlank(apiPath)) {
            return false;
        }

        // 超级管理员有所有权限
        if (isSuperAdmin()) {
            return true;
        }

        try {
            // 1. 查询用户的角色ID列表
            List<SysUserRole> userRoles = sysUserRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRole>()
                            .eq(SysUserRole::getUserId, userId));

            if (CollUtil.isEmpty(userRoles)) {
                log.debug("用户 {} 没有分配任何角色", userId);
                return false;
            }

            List<Long> roleIds = userRoles.stream()
                    .map(SysUserRole::getRoleId)
                    .distinct()
                    .collect(Collectors.toList());

            // 2. 查询这些角色拥有的权限ID列表
            List<SysRolePermission> rolePermissions = sysRolePermissionMapper.selectList(
                    new LambdaQueryWrapper<SysRolePermission>()
                            .in(SysRolePermission::getRoleId, roleIds));

            if (CollUtil.isEmpty(rolePermissions)) {
                log.debug("用户 {} 的角色没有任何权限", userId);
                return false;
            }

            List<Long> permissionIds = rolePermissions.stream()
                    .map(SysRolePermission::getPermissionId)
                    .distinct()
                    .collect(Collectors.toList());

            // 3. 查询权限表中匹配API路径和方法的记录
            List<SysPermission> apiPermissions = sysPermissionMapper.selectList(
                    new LambdaQueryWrapper<SysPermission>()
                            .in(SysPermission::getId, permissionIds)
                            .eq(SysPermission::getPermissionType, 3)  // 类型3为API权限
                            .eq(SysPermission::getApiPath, apiPath)
                            .eq(SysPermission::getStatus, 0));  // 状态0为正常

            // 如果指定了HTTP方法，进一步过滤
            if (StrUtil.isNotBlank(method)) {
                apiPermissions = apiPermissions.stream()
                        .filter(p -> p.getMethod() != null
                                && p.getMethod().equalsIgnoreCase(method))
                        .collect(Collectors.toList());
            }

            boolean hasPermission = !apiPermissions.isEmpty();
            log.debug("API权限检查: userId={}, apiPath={}, method={}, result={}",
                    userId, apiPath, method, hasPermission);
            return hasPermission;
        } catch (Exception e) {
            log.error("检查API权限失败: userId={}, apiPath={}, method={}, error={}",
                    userId, apiPath, method, e.getMessage(), e);
            return false;
        }
    }

    @Override
    public boolean checkTenantPermission(Long userId, Long tenantId) {
        if (userId == null || tenantId == null) {
            return false;
        }
        
        // 超级管理员有所有权限
        if (isSuperAdmin()) {
            return true;
        }
        
        // 普通用户只能访问自己所属租户
        Long userTenantId = getCurrentTenantId();
        return tenantId.equals(userTenantId);
    }

    // ==================== 缓存管理 ====================

    @Override
    public void refreshUserPermissionCache(Long userId) {
        if (userId == null) {
            return;
        }
        
        // 清除 Redis 缓存（该用户在所有租户维度下的键）
        for (String pattern : cn.aiedge.base.security.PermissionCacheKeys.patternsFor(userId)) {
            Set<String> keys = redisTemplate.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        }
        
        // 清除Sa-Token会话缓存
        try {
            StpUtil.getSessionByLoginId(userId).delete("Permission_List");
            StpUtil.getSessionByLoginId(userId).delete("Role_List");
        } catch (Exception e) {
            log.debug("清除Sa-Token缓存失败: {}", e.getMessage());
        }
        
        log.info("用户 {} 权限缓存已刷新", userId);
    }

    @Override
    public void clearPermissionCache() {
        // 清除所有权限缓存
        Set<String> keys = redisTemplate.keys(cn.aiedge.base.security.PermissionCacheKeys.SERVICE_PERMISSION + "*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }

        Set<String> roleKeys = redisTemplate.keys(cn.aiedge.base.security.PermissionCacheKeys.SERVICE_ROLE + "*");
        if (roleKeys != null && !roleKeys.isEmpty()) {
            redisTemplate.delete(roleKeys);
        }
        
        log.info("权限缓存已全部清除");
    }

    // ==================== 私有方法 ====================

    @SuppressWarnings("unchecked")
    private List<String> getCachedPermissions(String cacheKey) {
        try {
            Object cached = redisTemplate.opsForValue().get(cacheKey);
            if (cached instanceof List) {
                return (List<String>) cached;
            }
        } catch (Exception e) {
            log.debug("获取缓存失败: {}", e.getMessage());
        }
        return null;
    }

    private void cachePermissions(String cacheKey, List<String> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            return;
        }

        try {
            redisTemplate.opsForValue().set(cacheKey, permissions, CACHE_EXPIRE_HOURS, TimeUnit.HOURS);
        } catch (Exception e) {
            log.warn("缓存权限失败: {}", e.getMessage());
        }
    }

    /**
     * 清除所有拥有指定角色的用户的权限缓存
     * 当角色的权限变更时调用，确保相关用户的权限缓存同步更新
     */
    private void clearAffectedUserCaches(Long roleId) {
        if (roleId == null) {
            return;
        }

        try {
            // 查询拥有该角色的所有用户
            List<SysUserRole> userRoles = sysUserRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRole>()
                            .eq(SysUserRole::getRoleId, roleId));

            if (CollUtil.isEmpty(userRoles)) {
                return;
            }

            // 为每个受影响的用户刷新缓存
            Set<Long> affectedUserIds = userRoles.stream()
                    .map(SysUserRole::getUserId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            for (Long userId : affectedUserIds) {
                refreshUserPermissionCache(userId);
            }

            log.info("角色 {} 权限变更，已刷新 {} 个用户的权限缓存", roleId, affectedUserIds.size());
        } catch (Exception e) {
            log.warn("清除受影响用户缓存失败: roleId={}, error={}", roleId, e.getMessage());
        }
    }
}
