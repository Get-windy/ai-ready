package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.base.entity.SysUserTenant;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.base.security.StpInterfaceImpl;
import cn.aiedge.base.util.PasswordPolicy;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.aiedge.tenant.dto.TenantRegisterDTO;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 租户注册审批服务
 * <p>
 * 处理租户自助注册、系统管理员审批、租户初始化等业务流程。
 * </p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantRegistrationService {

    /** 租户管理员角色编码：审批通过时挂到注册账号身上（角色由 {@link TenantRoleInitializer} 建）。 */
    private static final String ROLE_CODE_TENANT_ADMIN = "TENANT_ADMIN";

    private final TenantMapper tenantMapper;
    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysUserTenantMapper sysUserTenantMapper;
    private final StpInterfaceImpl stpInterface;
    /** 租户级预置角色的落地器（复制系统租户的模板一整套）。 */
    private final TenantRoleInitializer tenantRoleInitializer;
    private final TenantDeptInitializer tenantDeptInitializer;
    /** 租户模块调用权（开通默认模块）。 */
    private final TenantModuleService tenantModuleService;
    /**
     * 模块 entitlement 门 —— **只用来在开通后立刻失效缓存**。
     * 注意方向：{@code ModuleEntitlementService → TenantModuleService}，本类在最外层，不存在循环依赖。
     */
    private final ModuleEntitlementService entitlementService;
    /** 平台内置打印模板种子（租户初始化即预置各业务单据模板）。 */
    private final PrintTemplateSeedService printTemplateSeedService;
    /** 商城订阅：开通即初始化（企业版无限免费 / 其它免费 100 SKU）。 */
    private final cn.aiedge.erp.b2b.service.MallSubscriptionService mallSubscriptionService;
    /** 套餐配额：开通即按档位写入操作员席位。 */
    private final TenantPlanService tenantPlanService;
    /** 平台配置：试用月数等。 */
    private final PlatformSettingService platformSettingService;
    /** 推广伙伴：审批通过后按注册推广码建立归属。 */
    private final cn.aiedge.partner.service.PartnerBindingService partnerBindingService;

    /**
     * 租户审核状态常量
     */
    public static class AuditStatus {
        /** 待审核 */
        public static final Integer PENDING = 1;
        /** 已通过 */
        public static final Integer APPROVED = 2;
        /** 已驳回 */
        public static final Integer REJECTED = 3;

        private AuditStatus() {}
    }

    /**
     * 租户自助注册
     * <p>
     * 创建租户记录（待审核状态），同时创建管理员用户（禁用状态），
     * 待审批通过后自动启用。
     * </p>
     */
    @Transactional(rollbackFor = Exception.class)
    public SysTenant register(TenantRegisterDTO.Register dto) {
        // 1. 校验租户编码唯一性
        SysTenant existing = tenantMapper.selectByTenantCode(dto.tenantCode());
        if (existing != null) {
            throw BusinessException.badRequest("租户编码已被占用");
        }

        // 2. 校验租户名称唯一性
        existing = tenantMapper.selectByTenantName(dto.tenantName());
        if (existing != null) {
            throw BusinessException.badRequest("租户名称已被占用");
        }

        // 3. 校验管理员用户名唯一性（全局）
        SysUser adminUser = sysUserMapper.selectByUsername(dto.adminUsername(), null);
        if (adminUser != null) {
            throw BusinessException.badRequest("管理员用户名已被占用");
        }

        // 4. 校验管理员手机号唯一性（全局）
        //    手机号是国内登录的首选标识，必须能唯一定位账号。sys_user.phone 目前**无唯一索引**，
        //    此处先做应用层查重；并发下仍可能撞号，登录侧 findByPhoneForLogin 遇到歧义会明确
        //    报错让用户改用用户名登录，而不是随机挑一个账号把人登错。
        List<SysUser> phoneUsers = sysUserMapper.selectListByPhoneForLogin(dto.adminPhone());
        if (!phoneUsers.isEmpty()) {
            throw BusinessException.badRequest("管理员手机号已被占用");
        }

        // 5. 校验管理员邮箱唯一性（全局）—— 邮箱已改为选填，仅在填写时校验
        if (dto.adminEmail() != null && !dto.adminEmail().isBlank()) {
            List<SysUser> emailUsers = sysUserMapper.selectList(
                    new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getEmail, dto.adminEmail())
                            .last("LIMIT 1")
            );
            if (!emailUsers.isEmpty()) {
                throw BusinessException.badRequest("管理员邮箱已被占用");
            }
        }

        // 6. 校验管理员密码复杂度
        String passwordError = PasswordPolicy.validate(dto.adminPassword());
        if (passwordError != null) {
            throw BusinessException.badRequest("管理员" + passwordError
                    + "（" + PasswordPolicy.getStrengthDescription() + "）");
        }

        // 7. 创建租户（待审核，status=0 表示未启用，待审批后置为 1）
        SysTenant tenant = new SysTenant()
                .setTenantName(dto.tenantName())
                .setTenantCode(dto.tenantCode())
                .setContactPerson(dto.contactPerson())
                .setContactPhone(dto.contactPhone())
                .setContactEmail(dto.contactEmail())
                .setLevel("basic")                            // 默认基础版
                .setReferralCode(dto.referralCode() == null || dto.referralCode().isBlank()
                        ? null : dto.referralCode().trim())
                .setStatus(0)                                  // 暂未启用（待审批）
                .setDeleted(0);
        tenantMapper.insert(tenant);

        // 8. 创建管理员用户（禁用状态，审批后启用）
        SysUser user = new SysUser()
                .setTenantId(tenant.getId())
                .setUsername(dto.adminUsername())
                .setPassword(BCrypt.hashpw(dto.adminPassword(), BCrypt.gensalt()))
                .setNickname(dto.contactPerson())
                .setPhone(dto.adminPhone())                    // 登录首选标识
                .setEmail(dto.adminEmail())
                .setUserType(1)                                // 企业用户
                .setStatus(0)                                  // 禁用（待审批后启用）
                .setDeleted(0)
                .setLoginCount(0)
                .setCreateTime(LocalDateTime.now())
                .setUpdateTime(LocalDateTime.now());
        sysUserMapper.insert(user);

        // 9. 关联用户与租户
        SysUserTenant userTenant = new SysUserTenant()
                .setUserId(user.getId())
                .setTenantId(tenant.getId())
                .setIsDefault(true)
                .setStatus(1)
                .setCreateTime(LocalDateTime.now())
                .setUpdateTime(LocalDateTime.now());
        sysUserTenantMapper.insert(userTenant);

        // 10. 更新 tenant.adminUserId
        tenant.setAdminUserId(user.getId());
        tenantMapper.updateById(tenant);

        log.info("租户注册成功: tenantId={}, tenantName={}, adminUserId={}",
                tenant.getId(), dto.tenantName(), user.getId());

        return tenant;
    }

    /**
     * 审批通过租户：<b>这是租户「初始化」的唯一入口</b>。
     * <p>
     * 依次做四件事：启用租户 → 启用注册账号 → <b>落一整套租户级预置角色</b>
     * （{@link TenantRoleInitializer}，含角色定义与权限授予）→ 把 {@code TENANT_ADMIN} 挂到该账号。
     * </p>
     * <p>
     * 2026-09-27 变更：原第 3~5 步只建一个 {@code TENANT_ADMIN}（{@code roleType=1} 自定义角色、
     * 无预置保护），再套用一次「权限模板（{@code sys_permission_template}）」。
     * 结果是新租户里**只有一个角色**，业务岗责角色（销售员/会计/仓管员…）一个都没有，
     * 与「开通账套即落一套标准角色」的业界口径不符。现改为复制系统租户的预置角色模板一整套，
     * 权限随角色一并复制，故不再套用权限模板（两套机制并存只会互相覆盖）。
     * </p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void approve(Long tenantId, TenantRegisterDTO.Approve dto) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || tenant.getDeleted() == 1) {
            throw BusinessException.notFound("租户不存在");
        }

        // 1. 启用租户
        tenant.setStatus(1);
        if (dto != null && dto.remark() != null) {
            tenant.setRemark(dto.remark());
        }
        // 新租户免费试用：默认 3 个月，平台可配；按注册时间对齐。
        // 试用期内 expire_time = 试用结束时间，复用现有到期拦截；付费开通后覆盖为付费周期。
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        java.time.LocalDateTime trialStart = tenant.getCreateTime() != null
                ? tenant.getCreateTime() : now;
        int trialMonths = platformSettingService.getTrialMonths();
        java.time.LocalDateTime trialEnd = trialStart.plusMonths(trialMonths);
        if (!trialEnd.isAfter(now)) {
            // 审批距注册过久，试用期已过：从审批时刻重新给足试用期
            trialStart = now;
            trialEnd = now.plusMonths(trialMonths);
        }
        tenant.setTrialStartTime(trialStart);
        tenant.setTrialEndTime(trialEnd);
        if (tenant.getExpireTime() == null || tenant.getExpireTime().isBefore(trialEnd)) {
            tenant.setExpireTime(trialEnd);
        }
        tenantMapper.updateById(tenant);

        // 1.5 推广伙伴归属：注册时填了有效推广码 → 审批通过即绑定（一个租户只能归属一个伙伴）。
        //     失败不阻断开通（归属可事后由平台手工补绑），但必须留下错误日志。
        try {
            partnerBindingService.bindFromReferral(tenantId, tenant.getReferralCode());
        } catch (Exception e) {
            log.error("租户审批后伙伴归属绑定失败（不阻断开通，可手工补绑）: tenantId={}, code={}",
                    tenantId, tenant.getReferralCode(), e);
        }

        // 2. 启用管理员用户并标记为租户管理员
        //    ⚠️ 必须走 IgnoreTenant 的 Mapper 方法（2026-12-04 实踩）：审批发生在审批人自己的
        //       租户上下文里（超管回退到 tenant 1），普通 selectById 会被注入该租户条件，查不到
        //       新租户的管理员 ⇒ 整段被静默跳过；updateById 同样会被过滤成 0 行。
        //       表现为「租户已通过、密码正确，登录仍报用户已禁用」。
        if (tenant.getAdminUserId() != null) {
            SysUser admin = sysUserMapper.selectByIdIgnoreTenant(tenant.getAdminUserId());
            if (admin != null) {
                sysUserMapper.enableTenantAdminIgnoreTenant(admin.getId());
            } else {
                log.error("租户审批后未找到管理员账号：tenantId={}, adminUserId={}",
                        tenantId, tenant.getAdminUserId());
            }
        }

        // 3. 初始化本租户的一整套**租户级预置角色**（销售员/会计/仓管员…），
        //    模板取自系统租户（见 TenantRoleInitializer 的类注释）。
        //    旧实现只建一个 TENANT_ADMIN（且 roleType=自定义、无预置保护），
        //    新租户因此没有任何岗责角色可用 —— 现在与业界同口径：开通即落一套标准角色。
        int createdRoles = tenantRoleInitializer.initializePresetRoles(tenantId);

        // 3.2 初始化本租户的**默认组织架构**（总经办 + 财务/销售/采购/仓储/人力/行政/信息技术），
        //     模板同样取自系统租户（见 TenantDeptInitializer 的类注释）。
        //     与预置角色同属「开通即落一套标准配置」：部门树是数据权限里「本部门 / 本部门及以下」
        //     判定的基础（靠 sys_department.ancestors），没有它，部门级隔离对谁都不成立。
        int createdDepts = tenantDeptInitializer.initializePresetDepartments(tenantId);

        // 3.5 按**租户档位**开通模块（用户口径 2026-12-04：企业版是最高档，业务菜单应与
        //     全量业务租户一致）。基础档走默认白名单；企业档额外包含客户服务/配送/营销管理。
        //     清单是显式白名单（TenantModuleService），新增模块不会自动给。
        //     ⚠️ 这一步不能少：entitlement 门对「未开通」是 fail-closed（403 模块未开通），
        //        没有模块的租户除了登录什么也做不了 —— 连本租户的员工/角色都管不了。
        int openedModules = tenantModuleService.assignModulesForLevel(tenantId, tenant.getLevel());
        // entitlement 的租户开通集合有 30 秒进程内缓存；本类是"刚开通就要能用"的场景，必须主动失效
        entitlementService.evictTenant(tenantId);

        // 3.5.1 初始化商城订阅（三档都能用商城；企业版无限免费，其它免费 100 SKU/1 年）
        try {
            cn.aiedge.base.config.MyBatisPlusConfig.setTempTenantId(tenantId);
            mallSubscriptionService.getOrCreate(tenantId);
            // 3.5.2 初始化操作员席位配额（基础 5 / 专业 10 / 企业 30）
            tenantPlanService.ensureQuota(tenantId);
        } catch (Exception e) {
            log.error("租户商城订阅/席位配额初始化失败（不阻断租户开通）: tenantId={}", tenantId, e);
        } finally {
            cn.aiedge.base.config.MyBatisPlusConfig.clearTempTenantId();
        }

        // 3.6 预置本租户的**打印模板**（用户口径 2026-10-20：租户初始化时平台给各业务单据
        //     预置模板；同一租户内 PC/PDA/移动端/打印客户端共用这一套租户级模板）。
        //     · 种子服务自身 REQUIRES_NEW + 幂等，重复审批/补跑不会重复插入；
        //     · 必须 try-catch：模板只是「开箱可打印」的便利能力，缺失可后补
        //       （POST /api/v2/print/templates/seed），不能因为它阻断租户开通；
        //     · 资源缺失/解析失败时种子服务会打 error 日志，这里再兜一层带租户号的日志。
        try {
            PrintTemplateSeedService.SeedReport seedReport =
                    printTemplateSeedService.seedForTenant(tenantId);
            log.info("租户打印模板初始化完成: tenantId={}, 新增 {} 个, 跳过 {} 个, 覆盖 {} 个",
                    tenantId, seedReport.inserted(), seedReport.skipped(), seedReport.updated());
        } catch (Exception e) {
            log.error("租户打印模板初始化失败（不阻断租户开通，可调用 "
                    + "POST /api/v2/print/templates/seed 补跑）: tenantId={}", tenantId, e);
        }

        // 4. 取出租户管理员角色（TENANT_ADMIN）挂到审批通过的账号身上。
        //    ⚠️ 必须用 TenantRoleInitializer#findRole（跨租户读）而不是 SysRoleMapper#selectByRoleCode：
        //       后者是普通查询，会被租户拦截器追加 `AND tenant_id = <会话租户>`，
        //       当审批人不在该租户时会话里时（非超管的平台员工）这句会恒不命中 ⇒ 管理员账号一个角色都没有。
        SysRole adminRole = tenantRoleInitializer.findRole(tenantId, ROLE_CODE_TENANT_ADMIN).orElse(null);
        if (adminRole == null) {
            log.error("租户审批后未找到租户管理员角色：tenantId={}, roleCode={}（预置角色模板可能缺失）",
                    tenantId, ROLE_CODE_TENANT_ADMIN);
        } else {
            // 权限已随角色一并从模板复制（见 TenantRoleInitializer#copyPermissions），
            // 不再走「权限模板（sys_permission_template）」二次套用 —— 两套机制并存会互相覆盖。
            log.info("租户初始化完成: tenantId={}, 预置角色新建 {} 个, 预置部门新建 {} 个, "
                            + "管理员角色 roleId={}, 默认模块 {} 个",
                    tenantId, createdRoles, createdDepts, adminRole.getId(), openedModules);
        }

        // 5. 为管理员用户分配角色（**幂等**：重复审批 / 补跑不能重复插）
        //    ⚠️ 2026-09-27 实测：本方法其余步骤（角色按 code 判重、部门按 code 判重）都幂等，
        //    唯独这一步是裸 insert ⇒ 补跑审批时撞 `uk_sys_user_role_user_role`（V11.525.0 加的唯一约束），
        //    整个事务回滚 ⇒ 想「补部门」却把角色/模块初始化也一起回滚掉。
        if (tenant.getAdminUserId() != null && adminRole != null) {
            Long bound = sysUserRoleMapper.selectCount(
                    new LambdaQueryWrapper<SysUserRole>()
                            .eq(SysUserRole::getUserId, tenant.getAdminUserId())
                            .eq(SysUserRole::getRoleId, adminRole.getId()));
            if (bound == null || bound == 0) {
                SysUserRole userRole = new SysUserRole()
                        .setUserId(tenant.getAdminUserId())
                        .setRoleId(adminRole.getId())
                        .setTenantId(tenantId);
                sysUserRoleMapper.insert(userRole);
            }
        }

        // 6. 清除管理员用户的权限缓存
        if (tenant.getAdminUserId() != null) {
            stpInterface.clearUserPermissionCache(tenant.getAdminUserId());
        }

        log.info("租户审批通过: tenantId={}, tenantName={}", tenantId, tenant.getTenantName());
    }

    /**
     * 驳回租户注册
     */
    @Transactional(rollbackFor = Exception.class)
    public void reject(Long tenantId, TenantRegisterDTO.Reject dto) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || tenant.getDeleted() == 1) {
            throw BusinessException.notFound("租户不存在");
        }

        tenant.setRemark(dto.reason());
        tenantMapper.updateById(tenant);

        // 删除关联的管理员用户（同样必须忽略租户：驳回发生在审批人的租户上下文里，
        // 普通 deleteById 会被过滤成 0 行，账号残留会导致该用户名永远报「已被占用」）
        if (tenant.getAdminUserId() != null) {
            sysUserMapper.logicDeleteByIdIgnoreTenant(tenant.getAdminUserId());
            // 删除用户-租户关联
            sysUserTenantMapper.delete(
                    new LambdaQueryWrapper<SysUserTenant>()
                            .eq(SysUserTenant::getUserId, tenant.getAdminUserId())
            );
            tenant.setAdminUserId(null);
            tenantMapper.updateById(tenant);
        }

        // 物理删除租户记录（注册未通过不保留）
        tenantMapper.deleteById(tenantId);

        log.info("租户注册已驳回: tenantId={}, tenantName={}, reason={}",
                tenantId, tenant.getTenantName(), dto.reason());
    }

    /**
     * 查询待审核租户列表
     */
    public List<SysTenant> getPendingTenants() {
        return tenantMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SysTenant>()
                        .eq(SysTenant::getStatus, 0)
                        .eq(SysTenant::getDeleted, 0)
                        .isNotNull(SysTenant::getAdminUserId)
                        .orderByDesc(SysTenant::getCreateTime).orderByDesc(SysTenant::getId)
        );
    }

    // ========== 内部辅助方法 ==========

    /**
     * 检查租户是否存在且已通过审批
     */
    public boolean isTenantApproved(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        return tenant != null && tenant.getDeleted() == 0 && tenant.getStatus() == 1;
    }
}
