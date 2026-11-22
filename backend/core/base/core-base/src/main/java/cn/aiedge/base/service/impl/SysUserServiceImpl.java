package cn.aiedge.base.service.impl;

import cn.aiedge.base.config.TenantAdminConfig;
import cn.aiedge.base.entity.Department;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.base.entity.SysUserTenant;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.base.mapper.RoleMapper;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.security.EmployeeIdentityResolver;
import cn.aiedge.base.service.AdminRoleGuard;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.base.spi.PlatformSecuritySettingsProvider;
import cn.aiedge.base.spi.PlatformSecuritySettingsProvider.PlatformSecuritySettings;
import cn.aiedge.base.util.PasswordPolicy;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户服务实现类
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class SysUserServiceImpl extends ServiceImpl<SysUserMapper, SysUser> 
        implements SysUserService {

    private final SysUserRoleMapper userRoleMapper;
    private final AdminRoleGuard adminRoleGuard;
    private final SysUserTenantMapper userTenantMapper;
    private final RoleMapper roleMapper;
    private final DepartmentMapper departmentMapper;
    /** 超管身份判定只认角色（2026-09-28 用户裁定），判据集中在 AdminRoleGuard 一处 */


    /** 密码最长有效期（天）—— **yml 兜底值**；平台安全策略有配置时以策略为准 */
    @Value("${password.policy.max-age-days:90}")
    private int passwordMaxAgeDays;

    /** 平台安全策略读取口（core-api 提供实现）；裁剪部署或单测下可能缺失 → 允许为 null */
    @Autowired(required = false)
    private PlatformSecuritySettingsProvider securitySettingsProvider;

    /** SoD（职责分离）规则校验：分配角色前检查是否存在互斥组合 */
    @Autowired(required = false)
    private cn.aiedge.base.service.SysSodRuleService sysSodRuleService;

    /**
     * 操作员 → 员工身份解析（hr-base 提供实现，裁剪部署可能缺失）。
     *
     * <p>用于「账号本身不挂部门、部门在员工档案上」的场景：登录时若
     * {@code sys_user.dept_id} 为空，回退取绑定员工的部门作为会话部门。</p>
     */
    @Autowired(required = false)
    private EmployeeIdentityResolver employeeIdentityResolver;

    /**
     * 解析密码最长有效期。
     *
     * <p>优先级：平台安全策略（「系统 → 平台设置 → 安全策略」的 `password_expire_days`）
     * → yml `password.policy.max-age-days` → 默认 90。
     *
     * <p>约定：返回值 {@code <=0} 表示**不过期**（页面把有效期设为 0 即关闭该检查）。
     * 读取失败一律回退 yml，**不因为读不到策略就报错或放宽校验**。
     */
    private int resolvePasswordMaxAgeDays() {
        try {
            PlatformSecuritySettingsProvider p = securitySettingsProvider;
            if (p != null) {
                PlatformSecuritySettings s = p.currentSecuritySettings();
                if (s != null && s.passwordExpireDays() != null) {
                    return s.passwordExpireDays();
                }
            }
        } catch (Exception e) {
            log.warn("读取平台安全策略的密码有效期失败，回退到 yml password.policy.max-age-days", e);
        }
        return passwordMaxAgeDays;
    }

    @Override
    public String login(String username, String password, Long tenantId, String loginIp) {
        return completeLogin(verifyCredentials(username, password), tenantId, loginIp);
    }

    @Override
    public SysUser verifyCredentials(String username, String password) {
        // 用户名全局唯一，据此跨租户定位账号（登录发生在认证之前，见 MyBatisPlusConfig 对 sys_user 的说明）
        SysUser user = baseMapper.selectByUsername(username, null);
        // 账号密码登录之外还支持**邮箱登录**（用户口径 2026-10-17：管理端登录方式可选）。
        // 邮箱不是主标识、也没有唯一约束 ⇒ 只有在"用户名查不到、且输入确实像邮箱"时才回退，
        // 并把歧义显式拒绝（与手机号登录同口径，绝不随机挑一个把人登进别人的账号）。
        if (user == null && username != null && username.contains("@")) {
            List<SysUser> byEmail = baseMapper.selectListByEmailForLogin(username.trim());
            if (byEmail.size() > 1) {
                log.warn("邮箱命中多个账号，拒绝邮箱登录: email={}, count={}", username, byEmail.size());
                throw BusinessException.badRequest("该邮箱关联了多个账号，请改用用户名登录");
            }
            if (!byEmail.isEmpty()) {
                user = byEmail.get(0);
            }
        }
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }

        // 检查用户状态。
        // ⚠️ 必须 null 安全：`status` 是 Integer 且 DDL 允许 NULL（旧数据 / 直连库写入都可能留 NULL），
        // 写成 `getStatus() != 1` 会**拆箱 NPE** → 500，而不是「拒绝登录」。
        // 语义与原来一致：NULL = 非启用 = 拒绝（不因为空值放宽登录门）。
        if (!Objects.equals(user.getStatus(), 1)) {
            throw new BusinessException(403, "用户已禁用或锁定");
        }

        // 验证密码
        if (!BCrypt.checkpw(password, user.getPassword())) {
            throw BusinessException.badRequest("密码错误");
        }
        return user;
    }

    @Override
    public SysUser findByPhoneForLogin(String phone) {
        List<SysUser> users = baseMapper.selectListByPhoneForLogin(phone);
        if (users.isEmpty()) {
            throw BusinessException.notFound("该手机号未绑定账号");
        }
        if (users.size() > 1) {
            // phone 无唯一约束：宁可拒绝也不能随机选一个，否则会把人登进别人的账号
            log.warn("手机号命中多个账号，拒绝短信登录: phone={}, count={}", phone, users.size());
            throw BusinessException.badRequest("该手机号关联了多个账号，请改用用户名登录");
        }

        SysUser user = users.get(0);
        // 同上：`status` 为 Integer 且可为 NULL，`!= 1` 会拆箱 NPE（500）。
        // 语义不变：NULL 视为非启用 ⇒ 拒绝短信登录。
        if (!Objects.equals(user.getStatus(), 1)) {
            throw new BusinessException(403, "用户已禁用或锁定");
        }
        return user;
    }

    @Override
    public String completeLogin(SysUser user, Long tenantId, String loginIp) {
        // 校验用户确实属于该企业。用 getUserTenants 而非 isUserInTenant：
        // 前者额外过滤了「企业已停用 / 已删除」，否则停用的企业仍能登进去。
        boolean allowed = tenantId != null && getUserTenants(user.getId()).stream()
                .anyMatch(t -> t.getId().equals(tenantId));
        if (!allowed) {
            throw BusinessException.badRequest("该用户不属于所选企业");
        }

        // 登录成功，生成Token
        StpUtil.login(user.getId());
        // 员工域标记：与商城 token 隔离（见 PrincipalDomainInterceptor）
        cn.aiedge.base.security.PrincipalType.markStaff();
        String token = StpUtil.getTokenValue();

        // 将租户ID存入Sa-Token Session，避免多租户拦截器递归查询
        StpUtil.getSession().set("tenantId", tenantId);
        StpUtil.getSession().set("username", user.getUsername());

        // 写入「租户隔离整体豁免」标记（平台超管）。
        // 必须在这里算并写进 Session —— 拦截器侧只能读缓存，实时算角色会经过 SQL 造成无限递归。
        // 也必须排在 tenantId 落会话之后：角色是按租户查的。
        StpUtil.getSession().set("tenantScopeExempt", StpUtil.hasRole("SUPER_ADMIN"));

        // 行级数据权限上下文（dataScope / deptId / deptAndChildIds）。
        // 同样必须写在 tenantId 之后：三个值都按当前租户的角色与部门算。
        applyDataScopeContext(user.getId(), user.getDeptId());

        // 密码过期检查（有效期来自平台安全策略，未配置时回退 yml）
        int maxAgeDays = resolvePasswordMaxAgeDays();
        boolean passwordExpired = false;
        if (user.getPasswordUpdateTime() != null && maxAgeDays > 0) {
            passwordExpired = Duration.between(user.getPasswordUpdateTime(), LocalDateTime.now())
                .toDays() >= maxAgeDays;
        }
        StpUtil.getSession().set("passwordExpired", passwordExpired);

        // 记录「上次登录该企业」的时间 → 下次登录把它排在候选第一位
        touchTenantLoginTime(user.getId(), tenantId);

        // 更新登录信息
        String safeLoginIp = (loginIp != null && !loginIp.isEmpty()) ? loginIp : "0.0.0.0";
        baseMapper.updateLoginInfo(user.getId(), safeLoginIp);

        log.info("用户登录成功: userId={}, username={}, tenantId={}, passwordExpired={}",
            user.getId(), user.getUsername(), tenantId, passwordExpired);
        return token;
    }

    /**
     * 把行级数据权限上下文写进 Sa-Token Session。
     *
     * <p><b>为什么必须有这一步</b>：{@code DataPermissionInterceptor}、
     * {@code PermissionServiceImpl#getCurrentUserDataScope/getCurrentUserDeptId/getCurrentUserDeptAndChildIds}
     * 读的都是 Session 里的 {@code dataScope} / {@code deptId} /
     * {@code deptAndChildIds} 三个键（原先还列了 {@code checkDataPermission}，该方法因全仓零业务调用
     * 已于 2026-10-02 删除，见 {@code docs} 审计记录）。此前全仓**没有任何写入点**，于是
     * {@code getCurrentUserDataScope()} 恒返回 0（= 全部数据）——
     * 「按角色的数据可见范围」这条线看起来在、实际从未生效。</p>
     *
     * <p><b>多角色取最宽</b>：{@code sys_role.data_scope} 0/null=全部、1=本部门、
     * 2=本部门及以下、3=仅本人、4=自定义；数值越小范围越大，故取 {@code min}。
     * 与「功能权限取并集」同一取向：用户挂多个角色时，不应因为其中一个范围小而失去另一个给的视野。</p>
     *
     * <p><b>失败方向</b>：写上下文时出错一律降级为「仅本人」（值 3）并记 WARN，
     * 绝不降级成 0（全部）—— 一次数据库抖动不该变成全量可见。</p>
     */
    private void applyDataScopeContext(Long userId, Long deptId) {
        // 操作员是登录账号，部门通常挂在绑定员工上（hr_employee.dept_id），
        // sys_user.dept_id 往往为空。这里优先用账号自身部门，为空时回退员工部门，
        // 否则 data_scope=1/2 的账号会因「无部门」被注入恒假条件、什么都看不到。
        Long effectiveDeptId = deptId != null ? deptId : resolveEmployeeDeptId(userId);
        try {
            SaSession session = StpUtil.getSession();
            // ⚠️ **不要往 Session 里写 null**：`session.set(key, null)` 会抛一个
            //    `getMessage()` 为 null 的异常，定位成本极高；而这段在**登录主链路上**，
            //    后果是「所有没有部门的用户一律登不进来」——
            //    2026-09-27 实测：admin 与新建租户的管理员 dept_id 都是 null，
            //    登录 100% 失败且日志只有一句 `reason=null`（连业务异常文案都没有）。
            //    「无部门」用**不写这个键**表达，消费方 get() 拿到的仍是 null，语义不变。
            if (effectiveDeptId == null) {
                session.delete("deptId");
                session.delete("deptAndChildIds");
            } else {
                session.set("deptId", effectiveDeptId);
                session.set("deptAndChildIds", loadDeptAndChildIds(effectiveDeptId));
            }
            session.set("dataScope", resolveEffectiveDataScope(userId));
        } catch (Exception e) {
            // 日志必须带上异常对象：只打 e.getMessage() 时 NPE 会输出 "null"，等于没打
            log.warn("写入数据权限上下文失败，按「仅本人」降级: userId={}", userId, e);
            degradeDataScopeContext();
        }
    }

    /**
     * 账号自身没有部门时，取绑定员工的部门作为会话部门。
     *
     * <p>失败不抛：登录/切租户不能因为 HR 档案读取失败而中断；按「无部门」处理，
     * 由数据权限侧 fail-closed（查不到），而不是静默放行全部数据。</p>
     */
    private Long resolveEmployeeDeptId(Long userId) {
        EmployeeIdentityResolver resolver = employeeIdentityResolver;
        if (resolver == null || userId == null) {
            return null;
        }
        try {
            return resolver.getEmployeeDeptIdByUserId(userId);
        } catch (Exception e) {
            log.warn("读取员工部门失败，按账号部门处理: userId={}", userId, e);
            return null;
        }
    }

    /**
     * 数据权限上下文的降级写入（写失败时按最窄范围收口，绝不降级成「全部」）。
     *
     * <p>降级本身也失败时**不能把异常抛出去** —— 登录不该因为行级权限上下文而失败；
     * 但必须留下 ERROR 级日志，否则表现为「登录莫名失败」而无人知道原因。</p>
     */
    private void degradeDataScopeContext() {
        try {
            SaSession session = StpUtil.getSession();
            session.delete("deptId");
            session.delete("deptAndChildIds");
            session.set("dataScope", 3);
        } catch (Exception e) {
            log.error("数据权限上下文降级失败：登录将继续，但本次会话的行级权限上下文缺失", e);
        }
    }

    @Override
    public void refreshDataScopeContext(Long userId) {
        if (userId == null) {
            return;
        }
        // dept_id 忽略租户读：切换企业时会话租户已经变了，普通查询会被租户拦截器收敛到新租户而查不到本用户
        applyDataScopeContext(userId, baseMapper.selectDeptIdIgnoreTenant(userId));
    }

    /** 用户所有角色里**最宽**的数据范围（数值最小）；无角色时按「全部」(0) */
    private Integer resolveEffectiveDataScope(Long userId) {
        List<SysUserRole> userRoles = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        List<Long> roleIds = userRoles.stream()
                .map(SysUserRole::getRoleId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (roleIds.isEmpty()) {
            return 0;
        }
        return roleMapper.selectBatchIds(roleIds).stream()
                .map(SysRole::getDataScope)
                .filter(Objects::nonNull)
                .min(Integer::compareTo)
                .orElse(0);
    }

    /**
     * 部门及其所有子部门 ID（含自身）。
     *
     * <p>{@code sys_department.ancestors} 存祖级路径（如 {@code "0,1,2"}），
     * 因此「某部门的子孙」= ancestors 里出现该 deptId 的部门。按逗号切分后**逐段精确比较**，
     * 不能用 {@code contains} —— 那样部门 1 会把部门 10、11 的子孙也算进来。</p>
     */
    private Set<Long> loadDeptAndChildIds(Long deptId) {
        Set<Long> ids = new HashSet<>();
        ids.add(deptId);
        String target = String.valueOf(deptId);
        List<Department> all = departmentMapper.selectList(
                new LambdaQueryWrapper<Department>().select(Department::getId, Department::getAncestors));
        for (Department dept : all) {
            String ancestors = dept.getAncestors();
            if (ancestors == null || ancestors.isBlank() || dept.getId() == null) {
                continue;
            }
            for (String segment : ancestors.split(",")) {
                if (target.equals(segment.trim())) {
                    ids.add(dept.getId());
                    break;
                }
            }
        }
        return ids;
    }

    @Override
    public List<SysTenant> getUserTenants(Long userId) {
        return userTenantMapper.selectTenantsByUserId(userId);
    }

    @Override
    public boolean isUserInTenant(Long userId, Long tenantId) {
        SysUserTenant ut = userTenantMapper.selectByUserAndTenant(userId, tenantId);
        return ut != null;
    }

    @Override
    public void touchTenantLoginTime(Long userId, Long tenantId) {
        userTenantMapper.updateLastLoginTime(userId, tenantId);
    }

    @Override
    public Long getLastLoginTenantId(Long userId) {
        return userTenantMapper.selectLastLoginTenantId(userId);
    }

    @Override
    public void logout() {
        StpUtil.logout();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createUser(SysUser user) {
        // 入参卫生：拒绝通过 API 直接提交"超管标记"。
        // 注：这两个字段自 2026-09-28 起**已不参与身份判定**（身份只看角色，见 holdsSuperAdminRole/
        // holdsTenantAdminRole），这里拦的是"以为写个字段就能提权"的误用，而非身份校验。
        if (Boolean.TRUE.equals(user.getIsSuperAdmin())) {
            throw BusinessException.badRequest("不能直接创建超级管理员");
        }
        if (Boolean.TRUE.equals(user.getIsTenantAdmin())) {
            throw BusinessException.badRequest("不能直接创建租户管理员");
        }

        // 检查密码复杂度
        String passwordError = PasswordPolicy.validate(user.getPassword());
        if (passwordError != null) {
            throw BusinessException.badRequest(passwordError + "（" + PasswordPolicy.getStrengthDescription() + "）");
        }

        // 用户名全局唯一（登录发生在确定租户之前，按用户名跨租户定位账号）。
        // 这里必须用 null 查全局；传 tenantId 只会校验本租户，其他租户可重复建同名账号。
        if (baseMapper.selectByUsername(user.getUsername(), null) != null) {
            throw BusinessException.badRequest("用户名已存在（全局唯一，不能与其他租户重复）");
        }

        // 归属企业：调用方未指定时取会话租户（平台超管建号时可显式传 tenantId）。
        // 不能留空 —— 权限 SQL 里的 `(u.tenant_id IS NULL OR r.tenant_id = u.tenant_id)`
        // 会让 tenant_id 为空的账号看到**所有租户**的角色（fail-open）。
        if (user.getTenantId() == null) {
            user.setTenantId(SecurityUtils.getCurrentTenantId());
        }

        // 加密密码
        user.setPassword(BCrypt.hashpw(user.getPassword(), BCrypt.gensalt()));
        user.setPasswordUpdateTime(LocalDateTime.now());
        user.setIsSuperAdmin(false);
        user.setLoginCount(0);
        user.setCreateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());

        // 状态口径：1 = 启用（唯一能登录的值），见 SysUser#status 的字段注释。
        // ⚠️ 此前这里无条件 `setStatus(0)`（旧约定「0-正常」的残留），与登录门
        // `verifyCredentials` 的 `status != 1` 直接冲突 ⇒ 经 POST /api/user 新建的账号
        // 一律落 status=0，**新建的用户根本登不上系统**（403「用户已禁用或锁定」），
        // 而列表页只看得到状态列、看不出这是在拒绝登录。
        // 现口径：调用方显式传了 status 就尊重它（表单里有「状态」单选项，不该被后端吞掉），
        // 传 null 时才默认「启用」。
        if (user.getStatus() == null) {
            user.setStatus(1);
        }
        // AI 操作员标记：不传默认普通账号
        if (user.getAiEnabled() == null) {
            user.setAiEnabled(false);
        }

        save(user);

        // 关联到企业（sys_user_tenant）：登录分流 LoginFlowService#proceed 只按
        // sys_user_tenant（且 status=1）解析「该账号可访问的企业」，没有这行关联的账号
        // 一律被拒（"该账号未关联任何企业，请联系管理员"）—— 即 POST /api/user 建出来的账号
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

        log.info("创建用户成功: userId={}, username={}", user.getId(), user.getUsername());
        return user.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateUser(SysUser user) {
        if (user == null || user.getId() == null) {
            throw BusinessException.badRequest("用户ID不能为空");
        }
        SysUser existing = getById(user.getId());
        if (existing == null) {
            throw BusinessException.notFound("用户不存在");
        }
        user.setUpdateTime(LocalDateTime.now());
        updateById(user);
        // 管理员关闭「AI 操作员」标记时，立即踢掉该账号已有会话，避免旧 token 继续调用
        if (Boolean.FALSE.equals(user.getAiEnabled()) && Boolean.TRUE.equals(existing.getAiEnabled())) {
            StpUtil.kickout(user.getId());
            log.info("AI 操作员标记已关闭，已踢下线: userId={}", user.getId());
        }
        log.info("更新用户成功: userId={}", user.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(Long userId) {
        SysUser user = getById(userId);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        if (holdsSuperAdminRole(userId)) {
            throw BusinessException.badRequest("超级管理员不可删除");
        }
        if (holdsTenantAdminRole(userId)) {
            throw BusinessException.badRequest("租户管理员不可删除，请先转移管理员权限");
        }
        removeById(userId);
        log.info("删除用户成功: userId={}", userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchDeleteUsers(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        List<SysUser> users = listByIds(userIds);
        if (users.size() != userIds.size()) {
            throw BusinessException.notFound("部分用户不存在");
        }
        // 检查是否有超级管理员或租户管理员（按**角色**判定，见类内 holds* 辅助方法；
        // 批量删除是低频管理动作，这里逐人查角色码换取判定的正确性，不做批量优化）
        boolean hasSuperAdmin = users.stream().anyMatch(u -> holdsSuperAdminRole(u.getId()));
        if (hasSuperAdmin) {
            throw BusinessException.badRequest("超级管理员不可删除");
        }
        boolean hasTenantAdmin = users.stream().anyMatch(u -> holdsTenantAdminRole(u.getId()));
        if (hasTenantAdmin) {
            throw BusinessException.badRequest("租户管理员不可删除，请先转移管理员权限");
        }
        removeByIds(userIds);
        log.info("批量删除用户成功: userIds={}", userIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetPassword(Long userId, String newPassword) {
        SysUser existing = getById(userId);
        if (existing == null) {
            throw BusinessException.notFound("用户不存在");
        }
        if (holdsSuperAdminRole(userId)) {
            throw BusinessException.badRequest("超级管理员密码不可通过此接口重置");
        }
        // 检查新密码复杂度
        String passwordError = PasswordPolicy.validate(newPassword);
        if (passwordError != null) {
            throw BusinessException.badRequest(passwordError + "（" + PasswordPolicy.getStrengthDescription() + "）");
        }
        SysUser user = new SysUser();
        user.setId(userId);
        user.setPassword(BCrypt.hashpw(newPassword, BCrypt.gensalt()));
        user.setPasswordUpdateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());
        updateById(user);
        log.info("重置密码成功: userId={}", userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        SysUser user = getById(userId);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        if (!BCrypt.checkpw(oldPassword, user.getPassword())) {
            throw BusinessException.badRequest("原密码错误");
        }
        resetPassword(userId, newPassword);
    }

    /** 平台超级管理员角色码（与本库既有口径一致：SysMenuServiceImpl 亦以此判定超管） */
    private static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";

    /**
     * 分页查询用户。
     *
     * <p><b>租户条件必须在这里显式施加</b>：`sys_user` 被登记在
     * `MyBatisPlusConfig.IGNORE_TENANT_TABLES`（登录要按用户名跨租户查账号，不能移除），
     * 多租户拦截器因此**不会**为它注入 `tenant_id`，全靠 `SysUserMapper.selectUserPage` 的
     * `<if test="tenantId != null"> AND tenant_id = #{tenantId} </if>` 这一段 ——
     * 而此前传入的 `tenantId` **完全来自 HTTP 查询参数**：前端不传就没有任何租户条件，
     * 任意租户的管理员即可翻到全库所有租户的账号（用户名 / 邮箱 / 手机号）。
     *
     * <p>现按「**超管豁免、其余强制收敛到会话租户**」收敛。
     */
    @Override
    public Page<SysUser> pageUsers(Page<SysUser> page, Long tenantId,
                                   String username, Integer status, Long deptId) {
        return baseMapper.selectUserPage(page, resolveScopedTenantId(tenantId), username, status, deptId);
    }

    /**
     * 计算「实际生效的租户条件」。
     *
     * <ul>
     *   <li><b>平台超管</b> → 豁免：沿用调用方传入值（null 表示不限制，保持全局视野与「切换租户」能力）；</li>
     *   <li><b>其它角色</b> → 强制收敛到会话租户，<b>忽略</b>调用方传入值；</li>
     *   <li>取不到会话租户且非超管 → 直接拒绝（宁可报错，也不放行全表）。</li>
     * </ul>
     *
     * <p>超管判定用 Sa-Token 角色列表（`SUPER_ADMIN`），与 `SysMenuServiceImpl` 同源，
     * 不新造第二套判定。会话租户取自 `SecurityUtils.getCurrentTenantId()` —— 它读 Sa-Token Session
     * 中的 `tenantId`，故超管切换租户后立即生效，无需额外适配。
     */
    private Long resolveScopedTenantId(Long requestedTenantId) {
        if (SecurityUtils.hasRole(SUPER_ADMIN_ROLE)) {
            return requestedTenantId;
        }
        Long sessionTenantId = SecurityUtils.getCurrentTenantId();
        if (sessionTenantId == null) {
            throw BusinessException.forbidden("无法确定当前租户，已拒绝查询用户列表");
        }
        return sessionTenantId;
    }

    @Override
    public SysUser getUserDetail(Long userId) {
        SysUser user = getById(userId);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        return user;
    }

    @Override
    public List<String> getUserRoleCodes(Long userId) {
        return baseMapper.selectRoleCodesByUserId(userId);
    }

    @Override
    public List<String> getUserPermissionCodes(Long userId) {
        return baseMapper.selectPermissionCodesByUserId(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignRoles(Long userId, List<Long> roleIds) {
        // 参数校验
        if (userId == null) {
            throw new IllegalArgumentException("用户ID不能为空");
        }
        // 预置管理员角色（平台超管 / 租户超管）：唯一持有 + 不可撤销。
        // 必须在「清空角色」那个早退分支**之前** —— 否则"清空"这条路径等于一键摘掉超管。
        adminRoleGuard.assertAdminRoleChange(userId, roleIds);
        if (roleIds == null || roleIds.isEmpty()) {
            // 清空用户角色
            userRoleMapper.deleteByUserId(userId);
            log.info("清空用户角色: userId={}", userId);
            return;
        }

        // 查询目标用户的租户上下文
        SysUser targetUser = getById(userId);
        if (targetUser == null) {
            throw BusinessException.notFound("用户不存在");
        }

        // 查询角色作用域并校验
        Collection<SysRole> roles = roleMapper.selectBatchIds(roleIds);
        if (roles.size() != roleIds.size()) {
            throw BusinessException.notFound("部分角色不存在");
        }
        Map<Long, SysRole> roleMap = roles.stream().collect(Collectors.toMap(SysRole::getId, r -> r));
        boolean isTenantUser = targetUser.getTenantId() != null;
        for (Long roleId : roleIds) {
            SysRole role = roleMap.get(roleId);
            if (role == null) continue;
            if ("PLATFORM".equals(role.getScope()) && isTenantUser) {
                throw BusinessException.forbidden(
                    "不能将平台级角色「" + role.getRoleName() + "」分配给租户用户");
            }
            if ("TENANT".equals(role.getScope()) && !isTenantUser) {
                throw BusinessException.forbidden(
                    "不能将租户级角色「" + role.getRoleName() + "」分配给平台用户");
            }
        }

        // SoD（职责分离）校验：新角色集合内部是否存在互斥组合。
        // ⚠️ 此前只有 core-api 的 assignUserRoles 做了这个校验，而前端「分配角色」走的是本方法
        //    （POST /user/{id}/roles），导致 SoD 规则配了也不拦人（2026-09-20 修复）。
        //    规则为空表时 findConflictingRoleIds 返回空集合，故对现有行为零影响。
        if (sysSodRuleService != null) {
            List<Long> conflictingRoleIds = sysSodRuleService.findConflictingRoleIds(roleIds);
            if (conflictingRoleIds != null && !conflictingRoleIds.isEmpty()) {
                String conflictNames = roleMapper.selectBatchIds(conflictingRoleIds).stream()
                        .map(SysRole::getRoleName)
                        .collect(Collectors.joining("、"));
                log.warn("SoD 校验失败: userId={}, 互斥角色={}", userId, conflictNames);
                throw BusinessException.forbidden(
                        "职责分离冲突：角色「" + conflictNames + "」互斥，不能同时分配给同一用户");
            }
        }

        // 删除原有角色关联
        userRoleMapper.deleteByUserId(userId);

        // 批量插入新的角色关联
        List<SysUserRole> userRoles = roleIds.stream()
                .distinct()
                .map(roleId -> {
                    SysUserRole userRole = new SysUserRole();
                    userRole.setUserId(userId);
                    userRole.setRoleId(roleId);
                    userRole.setTenantId(getUserTenantId(userId));
                    return userRole;
                })
                .toList();

        if (!userRoles.isEmpty()) {
            userRoleMapper.batchInsert(userRoles);
        }

        log.info("分配角色成功: userId={}, roleIds={}", userId, roleIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchAssignRoles(List<Long> userIds, List<Long> roleIds) {
        if (userIds == null || userIds.isEmpty()) {
            throw new IllegalArgumentException("用户ID列表不能为空");
        }
        for (Long userId : userIds) {
            assignRoles(userId, roleIds);
        }
        log.info("批量分配角色成功: userIds={}, roleIds={}", userIds, roleIds);
    }

    /**
     * 获取用户所属租户ID
     */
    private Long getUserTenantId(Long userId) {
        SysUser user = getById(userId);
        return user != null ? user.getTenantId() : null;
    }

    /**
     * 该用户是否持有**平台超管角色**。
     *
     * <p>2026-09-28 起身份判定只认角色（用户裁定「都应该是角色，不是标记」）：
     * 判据集中在 {@link AdminRoleGuard}，全仓一处口径，避免
     * "能删的人进不去、进不去的人能删"这类错位。</p>
     */
    private boolean holdsSuperAdminRole(Long userId) {
        return adminRoleGuard.isPlatformSuperAdmin(userId);
    }

    /**
     * 该用户是否持有**租户超管角色**（见 {@link TenantAdminConfig}，默认 {@code TENANT_ADMIN}）。
     *
     * <p>替代原先的 {@code sys_user.is_tenant_admin} 字段判定 —— 用字段判会导致
     * 「在角色页摘掉 TENANT_ADMIN 并不降权」，而这几个守卫（不可删/不可禁用）也会随之失效。</p>
     */
    private boolean holdsTenantAdminRole(Long userId) {
        return adminRoleGuard.isTenantAdmin(userId);
    }

    /**
     * 更新用户状态。
     *
     * <p>状态口径 **1 = 启用，0 = 停用/禁用**（见 {@code SysUser#status}）。本方法原先按旧约定
     * 「0=正常」写守卫（{@code status != 0} 才算"被禁用"），方向与登录门 {@code status != 1} 相反 ——
     * 后果是超级管理员/租户管理员**能被真正禁用**（传 status=0，登录随即被拒），
     * 而"停用普通用户"这个正当操作反而被误拒（防御装反了）。现改为：请求值不是 1（启用）
     * 即视为停用/禁用。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateUserStatus(Long userId, Integer status) {
        SysUser existing = getById(userId);
        if (existing == null) {
            throw BusinessException.notFound("用户不存在");
        }
        if (status == null) {
            // 传 null 时 updateById 会忽略该字段：既不报错也不生效，却回一句"状态更新成功"，
            // 调用方据此以为停用/启用已完成，实际什么都没发生。
            throw BusinessException.badRequest("状态不能为空");
        }
        boolean disabling = status != 1;
        if (holdsSuperAdminRole(userId) && disabling) {
            throw BusinessException.badRequest("超级管理员不可禁用");
        }
        if (holdsTenantAdminRole(userId) && disabling) {
            throw BusinessException.badRequest("租户管理员不可禁用，请先转移管理员权限");
        }
        SysUser user = new SysUser();
        user.setId(userId);
        user.setStatus(status);
        user.setUpdateTime(LocalDateTime.now());
        updateById(user);
        if (disabling) {
            // 停用后立即踢下线：否则已有 token 仍可继续调用到过期
            StpUtil.kickout(userId);
            log.info("用户已停用并踢下线: userId={}", userId);
        }
        log.info("更新用户状态成功: userId={}, status={}", userId, status);
    }
}
