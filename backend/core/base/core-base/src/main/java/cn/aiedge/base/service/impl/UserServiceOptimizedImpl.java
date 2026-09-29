package cn.aiedge.base.service.impl;

import cn.aiedge.base.entity.SysPermission;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.base.entity.SysUserTenant;
import cn.aiedge.base.service.AdminRoleGuard;
import cn.aiedge.base.mapper.PermissionMapper;
import cn.aiedge.base.mapper.RoleMapper;
import cn.aiedge.base.mapper.UserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.service.UserService;
import cn.aiedge.common.dto.user.*;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.PageResult;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 用户服务实现类 - 性能优化版本
 * 
 * 优化点：
 * 1. 引入Caffeine本地缓存 + Redis分布式缓存多级缓存策略
 * 2. 批量查询优化，减少N+1问题
 * 3. 异步处理非关键路径
 * 4. 数据库查询优化（索引提示）
 */
@Slf4j
@Service
@Primary
public class UserServiceOptimizedImpl extends ServiceImpl<UserMapper, SysUser> implements UserService {

    @Autowired
    private UserMapper userMapper;
    
    @Autowired
    private RoleMapper roleMapper;
    
    @Autowired
    private PermissionMapper permissionMapper;
    
    @Autowired
    private SysUserRoleMapper userRoleMapper;

    /** 用户-企业关联（登录分流 LoginFlowService#proceed 的唯一事实来源） */
    @Autowired
    private SysUserTenantMapper userTenantMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;
    
    @Autowired(required = false)
    private RedisTemplate<String, Object> redisTemplate;

    /** 超管身份判据（只认角色，见 AdminRoleGuard）—— 全仓一处口径 */
    @Autowired
    private AdminRoleGuard adminRoleGuard;

    // 本地缓存 - 用户基础信息（高频读取）
    private final Cache<String, SysUser> userLocalCache = Caffeine.newBuilder()
            .maximumSize(10000)
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .recordStats()
            .build();

    // 本地缓存 - 用户角色（高频读取）
    private final Cache<Long, List<SysRole>> userRoleLocalCache = Caffeine.newBuilder()
            .maximumSize(5000)
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .recordStats()
            .build();

    /** 平台超级管理员角色码（与 SysMenuServiceImpl / SysUserServiceImpl 同源，不新造判定） */
    private static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";

    // Redis缓存Key前缀
    private static final String USER_CACHE_KEY_PREFIX = "user:info:";
    private static final String USER_ROLES_CACHE_KEY_PREFIX = "user:roles:";
    private static final String USER_PERMISSIONS_CACHE_KEY_PREFIX = "user:permissions:";
    private static final long USER_CACHE_TTL = 30; // 30分钟

    @Override
    public PageResult<UserVO> pageList(UserQueryRequest request) {
        // 优化：使用覆盖索引查询，避免回表
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<>();
        
        // 构建查询条件 - 优先使用索引字段
        if (StringUtils.hasText(request.getUsername())) {
            wrapper.like(SysUser::getUsername, request.getUsername());
        }
        if (StringUtils.hasText(request.getRealName())) {
            wrapper.like(SysUser::getRealName, request.getRealName());
        }
        if (StringUtils.hasText(request.getPhone())) {
            wrapper.eq(SysUser::getPhone, request.getPhone());
        }
        if (StringUtils.hasText(request.getEmail())) {
            wrapper.eq(SysUser::getEmail, request.getEmail());
        }
        if (request.getStatus() != null) {
            wrapper.eq(SysUser::getStatus, request.getStatus());
        }
        if (request.getDeptId() != null) {
            wrapper.eq(SysUser::getDeptId, request.getDeptId());
        }

        // 租户收敛：`sys_user` 在多租户忽略表内（登录需跨租户按用户名查账号），拦截器不会注入 tenant_id，
        // 而本方法此前**完全没有租户条件** → 任意租户的管理员能翻到全库所有租户的账号。
        // 口径与 /api/user/page 一致：**超管豁免，其余强制限本租户**。
        if (!SecurityUtils.hasRole(SUPER_ADMIN_ROLE)) {
            Long sessionTenantId = SecurityUtils.getCurrentTenantId();
            if (sessionTenantId == null) {
                throw BusinessException.forbidden("无法确定当前租户，已拒绝查询用户列表");
            }
            wrapper.eq(SysUser::getTenantId, sessionTenantId);
        }

        // 优化：使用索引排序
        wrapper.orderByDesc(SysUser::getCreateTime);

        Page<SysUser> page = new Page<>(request.getPageNum(), request.getPageSize());
        Page<SysUser> result = page(page, wrapper);

        // 优化：批量查询角色信息，避免N+1问题
        List<Long> userIds = result.getRecords().stream()
                .map(SysUser::getId)
                .collect(Collectors.toList());
        
        // 批量获取用户角色映射
        List<SysUserRole> userRoles = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().in(SysUserRole::getUserId, userIds));
        
        // 转换为VO
        List<UserVO> voList = result.getRecords().stream()
                .map(user -> convertToVOWithRoles(user, userRoles))
                .collect(Collectors.toList());

        return new PageResult<>(voList, result.getTotal(), result.getCurrent(), result.getSize(), result.getPages());
    }

    @Override
    public UserVO getDetail(Long id) {
        String cacheKey = USER_CACHE_KEY_PREFIX + id;
        
        SysUser user = userLocalCache.getIfPresent(String.valueOf(id));
        if (user != null) {
            log.debug("User {} hit local cache", id);
            return buildUserVOWithCache(user);
        }
        
        if (redisTemplate != null) {
            user = (SysUser) redisTemplate.opsForValue().get(cacheKey);
            if (user != null) {
                log.debug("User {} hit redis cache", id);
                userLocalCache.put(String.valueOf(id), user);
                return buildUserVOWithCache(user);
            }
        }
        
        user = getById(id);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        
        userLocalCache.put(String.valueOf(id), user);
        if (redisTemplate != null) {
            redisTemplate.opsForValue().set(cacheKey, user, USER_CACHE_TTL, TimeUnit.MINUTES);
        }
        
        return buildUserVOWithCache(user);
    }

    /**
     * 从缓存构建UserVO
     */
    private UserVO buildUserVOWithCache(SysUser user) {
        UserVO vo = convertToVO(user);
        
        // 从缓存获取角色
        Long userId = user.getId();
        List<SysRole> roles = getUserRolesFromCache(userId);
        vo.setRoles(roles.stream().map(this::convertToRoleVO).collect(Collectors.toList()));
        vo.setRoleIds(roles.stream().map(SysRole::getId).collect(Collectors.toList()));
        
        return vo;
    }

    /**
     * 从缓存获取用户角色
     */
    private List<SysRole> getUserRolesFromCache(Long userId) {
        List<SysRole> roles = userRoleLocalCache.getIfPresent(userId);
        if (roles != null) {
            return roles;
        }

        if (redisTemplate != null) {
            String cacheKey = USER_ROLES_CACHE_KEY_PREFIX + userId;
            roles = (List<SysRole>) redisTemplate.opsForValue().get(cacheKey);
            if (roles != null) {
                userRoleLocalCache.put(userId, roles);
                return roles;
            }
        }
        
        roles = roleMapper.selectByUserId(userId);
        
        userRoleLocalCache.put(userId, roles);
        if (redisTemplate != null) {
            String cacheKey = USER_ROLES_CACHE_KEY_PREFIX + userId;
            redisTemplate.opsForValue().set(cacheKey, roles, USER_CACHE_TTL, TimeUnit.MINUTES);
        }
        
        return roles;
    }

    /**
     * 创建用户（/api/v2/user 的 POST 实际走这里）。
     *
     * <p><b>为什么是本类</b>：本类标了 {@code @Primary}，而注入点是按类型注入的
     * {@code private final UserService userService}（{@code UserController}），
     * 所以另一实现 {@link UserServiceImpl#create} 被遮蔽、**不可达**；
     * 「用户 + 企业关联」这套写入只在这里补一次，不去改那条死路径（见 UserServiceImpl#create 的注释）。</p>
     *
     * <p><b>本次修复</b>：此方法只 {@code save(user)}，既不写 {@code sys_user_tenant}、
     * 也没管 tenantId / status 兜底 —— 走这条路径新建的账号一律登不进去（"该账号未关联任何企业"）。
     * 现与 {@link SysUserServiceImpl#createUser} 同口径：补建关联、tenantId 回退会话租户、status 默认启用。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long create(UserCreateRequest request) {
        // 优化：批量校验唯一性，减少数据库查询次数
        validateUserUniqueness(request.getUsername(), request.getPhone(), request.getEmail());

        // 创建用户
        SysUser user = new SysUser();
        BeanUtils.copyProperties(request, user);
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        user.setIsSuperAdmin(false);

        // 归属企业：本 DTO（common.dto.user.UserCreateRequest）**没有 tenantId 字段**，
        // 连平台超管替指定企业建号也无从传入 ⇒ 一律回退会话租户。
        // 不能留空 —— 权限 SQL 里的 `(u.tenant_id IS NULL OR r.tenant_id = u.tenant_id)`
        // 会让 tenant_id 为空的账号看到**所有租户**的角色（fail-open）。
        if (user.getTenantId() == null) {
            user.setTenantId(SecurityUtils.getCurrentTenantId());
        }

        // 状态口径：1 = 启用（唯一能登录的值），见 SysUser#status 的字段注释。
        // DTO 里 status 的 Java 默认值是 1，但请求体显式传 `"status": null` 时
        // BeanUtils 会把 null 拷进来 → 落库 NULL，登录门 `status != 1` 直接拒绝登录。
        // 这里统一兜底为「启用」；调用方显式传了值则原样尊重。
        if (user.getStatus() == null) {
            user.setStatus(1);
        }

        save(user);

        // 关联到企业（sys_user_tenant）：登录分流 LoginFlowService#proceed 只按该表
        // （且 status=1）解析「该账号可访问的企业」，没有这行关联的账号一律被拒
        // （"该账号未关联任何企业，请联系管理员"）—— 即本条路径建出来的账号
        // 即便状态正确也登不进去。租户注册流程（TenantRegistrationService）同样是用户 + 关联一起写。
        if (user.getTenantId() != null) {
            userTenantMapper.insert(new SysUserTenant()
                    .setUserId(user.getId())
                    .setTenantId(user.getTenantId())
                    .setIsDefault(true)
                    .setStatus(1)   // sys_user_tenant.status 同样是 1=启用（查询侧只认 status=1）
                    .setCreateTime(LocalDateTime.now())
                    .setUpdateTime(LocalDateTime.now()));
        } else {
            log.warn("创建用户时无法确定归属企业，账号将无法登录: userId={}, username={}",
                    user.getId(), user.getUsername());
        }

        // 分配角色
        if (!CollectionUtils.isEmpty(request.getRoleIds())) {
            assignRoles(user.getId(), request.getRoleIds());
        }

        // 清除相关缓存
        evictUserCache(user.getId());

        log.info("创建用户成功: {}", user.getUsername());
        return user.getId();
    }

    /**
     * 批量校验用户唯一性
     */
    private void validateUserUniqueness(String username, String phone, String email) {
        // 使用单个查询检查多个条件
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysUser::getUsername, username)
               .or().eq(StringUtils.hasText(phone), SysUser::getPhone, phone)
               .or().eq(StringUtils.hasText(email), SysUser::getEmail, email);
        
        List<SysUser> existingUsers = list(wrapper);
        
        for (SysUser existing : existingUsers) {
            if (existing.getUsername().equals(username)) {
                throw BusinessException.badRequest("用户名已存在");
            }
            if (StringUtils.hasText(phone) && phone.equals(existing.getPhone())) {
                throw BusinessException.badRequest("手机号已被使用");
            }
            if (StringUtils.hasText(email) && email.equals(existing.getEmail())) {
                throw BusinessException.badRequest("邮箱已被使用");
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void update(UserUpdateRequest request) {
        SysUser user = getById(request.getId());
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }

        // 校验唯一性
        if (StringUtils.hasText(request.getPhone()) && !request.getPhone().equals(user.getPhone())) {
            if (getByPhone(request.getPhone()) != null) {
                throw BusinessException.badRequest("手机号已被使用");
            }
        }

        if (StringUtils.hasText(request.getEmail()) && !request.getEmail().equals(user.getEmail())) {
            if (getByEmail(request.getEmail()) != null) {
                throw BusinessException.badRequest("邮箱已被使用");
            }
        }

        // 更新用户信息
        BeanUtils.copyProperties(request, user);
        updateById(user);
        
        // 更新角色
        if (request.getRoleIds() != null) {
            assignRoles(user.getId(), request.getRoleIds());
        }
        
        // 清除缓存
        evictUserCache(user.getId());
        
        log.info("更新用户成功: {}", user.getUsername());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        SysUser user = getById(id);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        
        // 超管判定只认角色（2026-09-28 用户裁定「都应该是角色，不是标记」）；
        // 原先读 sys_user.is_super_admin 字段，持角色但字段未置的账号会被误删
        if (adminRoleGuard.isPlatformSuperAdmin(id)) {
            throw BusinessException.badRequest("超级管理员不能删除");
        }

        // 删除用户角色关联
        userRoleMapper.deleteByUserId(id);
        
        // 删除用户
        removeById(id);
        
        // 清除缓存
        evictUserCache(id);
        
        log.info("删除用户成功: {}", user.getUsername());
    }

    @Override
    public void updateStatus(Long id, Integer status) {
        SysUser user = getById(id);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        
        if (adminRoleGuard.isPlatformSuperAdmin(id)) {
            throw BusinessException.badRequest("超级管理员不能修改状态");
        }
        
        user.setStatus(status);
        updateById(user);
        evictUserCache(id);
        
        log.info("更新用户状态成功: id={}, status={}", id, status);
    }

    @Override
    public void changePassword(Long id, String oldPassword, String newPassword) {
        SysUser user = getById(id);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            throw BusinessException.badRequest("原密码错误");
        }
        
        user.setPassword(passwordEncoder.encode(newPassword));
        updateById(user);
        evictUserCache(id);
        
        log.info("修改密码成功: {}", user.getUsername());
    }

    @Override
    public void resetPassword(Long id, String newPassword) {
        SysUser user = getById(id);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        
        user.setPassword(passwordEncoder.encode(newPassword));
        updateById(user);
        evictUserCache(id);
        
        log.info("重置密码成功: {}", user.getUsername());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchDelete(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return;
        }
        
        // 检查是否包含超级管理员（按**角色**判，不再看 is_super_admin 字段）
        Set<Long> superAdminHolders = adminRoleGuard.platformSuperAdminHolderIds();
        boolean hasSuperAdmin = ids.stream().anyMatch(superAdminHolders::contains);

        if (hasSuperAdmin) {
            throw BusinessException.badRequest("不能删除超级管理员");
        }
        
        // 批量删除用户角色关联
        ids.forEach(userId -> userRoleMapper.deleteByUserId(userId));
        
        // 批量删除用户
        removeByIds(ids);
        
        // 批量清除缓存
        ids.forEach(this::evictUserCache);
        
        log.info("批量删除用户成功: {} 个", ids.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignRoles(Long userId, List<Long> roleIds) {
        // ⚠️ tenant_id 必须显式写：SysUserRoleMapper.batchInsert 的 SQL 把 tenant_id 列写进了
        // INSERT 列表，不设就落 **NULL**（列默认值 0 不生效）。而权限解析的递归 CTE 会被租户
        // 拦截器注入 `ur.tenant_id = 会话租户`，NULL 行被过滤掉 ⇒ 这些角色**静默不生效**
        // （不报错，只是授权缺失）。取**目标用户**的租户（分配人可能来自平台侧，不能取会话租户）。
        SysUser targetUser = getById(userId);
        Long targetTenantId = targetUser != null ? targetUser.getTenantId() : null;

        // 删除原有角色
        userRoleMapper.deleteByUserId(userId);

        // 添加新角色
        if (!CollectionUtils.isEmpty(roleIds)) {
            List<SysUserRole> userRoles = roleIds.stream()
                    .map(roleId -> {
                        SysUserRole ur = new SysUserRole();
                        ur.setUserId(userId);
                        ur.setRoleId(roleId);
                        ur.setTenantId(targetTenantId);
                        ur.setCreateTime(LocalDateTime.now());
                        return ur;
                    })
                    .collect(Collectors.toList());
            userRoleMapper.batchInsert(userRoles);
        }
        
        // 清除角色缓存
        evictUserRoleCache(userId);
        
        log.info("分配角色成功: userId={}, roleIds={}", userId, roleIds);
    }

    /**
     * 清除用户缓存
     */
    private void evictUserCache(Long userId) {
        String cacheKey = USER_CACHE_KEY_PREFIX + userId;
        userLocalCache.invalidate(String.valueOf(userId));
        if (redisTemplate != null) {
            redisTemplate.delete(cacheKey);
        }
        evictUserRoleCache(userId);
    }

    /**
     * 清除用户角色缓存
     */
    private void evictUserRoleCache(Long userId) {
        String cacheKey = USER_ROLES_CACHE_KEY_PREFIX + userId;
        userRoleLocalCache.invalidate(userId);
        if (redisTemplate != null) {
            redisTemplate.delete(cacheKey);
        }
    }

    @Override
    public SysUser getByUsername(String username) {
        // 优化：使用本地缓存
        return userLocalCache.get(username, k -> userMapper.selectByUsername(k));
    }

    @Override
    public SysUser getByPhone(String phone) {
        return userMapper.selectByPhone(phone);
    }

    @Override
    public SysUser getByEmail(String email) {
        return userMapper.selectByEmail(email);
    }

    @Override
    public void updateLoginInfo(Long userId, String loginIp) {
        String safeLoginIp = (loginIp != null && !loginIp.isEmpty()) ? loginIp : "0.0.0.0";
        userMapper.updateLoginInfo(userId, safeLoginIp);
        // 清除缓存
        evictUserCache(userId);
    }

    @Override
    public List<String> getRoleCodes(Long userId) {
        List<SysRole> roles = getUserRolesFromCache(userId);
        return roles.stream()
                .map(SysRole::getRoleCode)
                .collect(Collectors.toList());
    }

    @Override
    public List<String> getPermissionCodes(Long userId) {
        if (redisTemplate != null) {
            String cacheKey = USER_PERMISSIONS_CACHE_KEY_PREFIX + userId;
            List<String> permissions = (List<String>) redisTemplate.opsForValue().get(cacheKey);
            
            if (permissions != null) {
                return permissions;
            }
        }
        
        List<SysPermission> perms = permissionMapper.selectByUserId(userId);
        List<String> permissions = perms.stream()
                .map(SysPermission::getPermissionCode)
                .collect(Collectors.toList());
        
        if (redisTemplate != null) {
            String cacheKey = USER_PERMISSIONS_CACHE_KEY_PREFIX + userId;
            redisTemplate.opsForValue().set(cacheKey, permissions, USER_CACHE_TTL, TimeUnit.MINUTES);
        }
        
        return permissions;
    }

    /**
     * 转换为VO（带批量角色信息）
     */
    private UserVO convertToVOWithRoles(SysUser user, List<SysUserRole> allUserRoles) {
        UserVO vo = new UserVO();
        BeanUtils.copyProperties(user, vo);
        
        // 从批量数据中提取当前用户的角色
        List<Long> roleIds = allUserRoles.stream()
                .filter(ur -> ur.getUserId().equals(user.getId()))
                .map(SysUserRole::getRoleId)
                .collect(Collectors.toList());
        
        vo.setRoleIds(roleIds);
        return vo;
    }

    /**
     * 转换为VO
     */
    private UserVO convertToVO(SysUser user) {
        UserVO vo = new UserVO();
        BeanUtils.copyProperties(user, vo);
        return vo;
    }

    /**
     * 转换为角色VO
     */
    private cn.aiedge.common.dto.user.RoleVO convertToRoleVO(SysRole role) {
        cn.aiedge.common.dto.user.RoleVO vo = new cn.aiedge.common.dto.user.RoleVO();
        BeanUtils.copyProperties(role, vo);
        return vo;
    }
}
