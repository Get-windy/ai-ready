package cn.aiedge.tenant.controller;

import cn.aiedge.base.annotation.OperLog;
import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.base.security.UnifiedPermissionCacheService;
import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台运营的「租户上下文」控制器 —— 超管以**某个租户的身份**查看与排查其数据。
 *
 * <p><b>为什么要它（2026-10-02 改造）</b>：此前平台超管在租户拦截器上被**整体豁免**，
 * 业务查询不带 tenant_id，读出来的列表是所有租户混在一起的。那既答不出「这条属于谁」
 * （没有租户列可归因），也分不清「两个租户各有一条」与「同一条被写了两遍」——
 * 实际排查中就把「同一单位在客户/供应商各一条」误读成了「同步写错了租户」。</p>
 *
 * <p>业界口径（控制平面 / 数据平面分离）是：平台侧先**选定一个租户**（Act-as），
 * 之后的读写与租户用户走完全相同的租户上下文，另配醒目的作用域标识与审计。
 * 本控制器就是那个「选定」入口，配合 {@code MyBatisPlusConfig#setActiveTenantId}。</p>
 *
 * <p><b>安全边界</b>：三个接口都要求登录，写操作另用 {@link #assertPlatformAdmin()}
 * 硬校验调用者是平台超管（口径与 {@code TenantModuleController} 同源）——
 * 权限码只回答「能不能做这件事」，而这里给的是「跨租户视野」，必须由超管身份兜底。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/tenant-context")
@RequiredArgsConstructor
@Tag(name = "平台-租户上下文", description = "平台超管切换 / 退出租户查看上下文")
public class TenantContextController {

    private final TenantMapper tenantMapper;
    /** 模块开通集缓存（按租户键）：切换作用域后必须失效，否则仍按上一个租户判定。 */
    private final ModuleEntitlementService moduleEntitlementService;
    /** 权限/角色解析缓存（按用户键）：同上，切了租户可能拿到旧结果。 */
    private final UnifiedPermissionCacheService permissionCacheService;

    /** 当前上下文状态：前端据此决定是否强制弹租户选择器、是否显示作用域横幅。 */
    @GetMapping
    @SaCheckLogin
    @Operation(summary = "查询当前租户上下文")
    public Result<Map<String, Object>> current() {
        boolean platformAdmin = MyBatisPlusConfig.isTenantScopeExempt();
        Long activeTenantId = MyBatisPlusConfig.getActiveTenantId();
        // 未显式选定时，实际生效的租户是会话租户（见 MyBatisPlusConfig#getCurrentTenantIdValue）——
        // 界面要能把「现在到底按哪个租户在看」显示出来，否则用户以为还在看全部租户。
        Long effectiveTenantId = activeTenantId != null
                ? activeTenantId
                : MyBatisPlusConfig.getCurrentTenantIdValue();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("platformAdmin", platformAdmin);
        data.put("activeTenantId", activeTenantId);
        data.put("activeTenantName", activeTenantId == null ? null : tenantName(activeTenantId));
        data.put("effectiveTenantId", effectiveTenantId);
        data.put("effectiveTenantName", effectiveTenantId == null ? null : tenantName(effectiveTenantId));
        return Result.ok(data);
    }

    /**
     * 以指定租户身份查看。切换后所有业务查询按该租户收敛（与租户用户行为一致）。
     *
     * <p>不做「限时 + 租户侧授权」那一层：本系统是私有部署的单组织场景，平台方即系统所有者，
     * 套用 SaaS 的 impersonation 审批链会凭空增加一道没有对手方的流程。审计（{@link OperLog}）
     * 与界面横幅是保留项。</p>
     */
    @PostMapping("/switch")
    @SaCheckLogin
    @OperLog(module = "租户上下文", action = "切换查看租户")
    @Operation(summary = "以指定租户身份查看")
    public Result<Map<String, Object>> switchTenant(@RequestParam("tenantId") Long tenantId) {
        assertPlatformAdmin();
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw BusinessException.notFound("租户不存在: " + tenantId);
        }
        if (tenant.getStatus() != null && tenant.getStatus() == 0) {
            throw BusinessException.badRequest("租户已停用，无法切换: " + tenantId);
        }
        Long previous = MyBatisPlusConfig.getActiveTenantId();
        MyBatisPlusConfig.setActiveTenantId(tenantId);
        evictScopeCaches(previous, tenantId);
        log.info("平台超管切换租户上下文: operator={}, from={}, tenantId={}, tenantName={}",
                currentOperator(), previous, tenantId, tenant.getTenantName());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("activeTenantId", tenantId);
        data.put("activeTenantName", tenant.getTenantName());
        return Result.ok("已切换到租户", data);
    }

    /**
     * 退出当前租户上下文。
     *
     * <p>⚠️ 口径订正（2026-10-02 复核）：退出后**不是** fail-closed 返回空 ——
     * {@code getCurrentTenantIdValue()} 会回退到超管自己的会话租户（admin 是 tenant 1），
     * 所以业务查询会变成"按租户 1 看"。真正被拦住的是**写业务表**：
     * 未选定租户时 {@code AiReadyTenantLineInnerInterceptor#processInsert} 直接拒绝，
     * 避免业务数据静默落进平台租户。平台管理功能（sys_* 表）不受影响。</p>
     */
    @PostMapping("/exit")
    @SaCheckLogin
    @OperLog(module = "租户上下文", action = "退出租户查看")
    public Result<Void> exit() {
        Long before = MyBatisPlusConfig.getActiveTenantId();
        MyBatisPlusConfig.clearActiveTenantId();
        evictScopeCaches(before, null);
        log.info("平台超管退出租户上下文: operator={}, wasTenantId={}", currentOperator(), before);
        return Result.ok("已退出租户上下文", null);
    }

    /**
     * 切换/退出作用域后失效缓存。
     *
     * <p>为什么必须做：模块开通集（{@code ModuleEntitlementService}）与权限解析
     * （{@code UnifiedPermissionCacheService}）都是**按租户/按用户缓存**的（默认 30 秒 TTL + 显式 evict）。
     * 切了租户却不失效，菜单与接口会继续按上一个租户的判定结果走 —— 症状是"时好时坏"，
     * 属于最难查的一类（2026-10-02 复核发现切换接口此前只有审计、没有任何失效动作）。</p>
     *
     * <p>旧、新两个租户都要失效：旧的可能被别的会话继续用，新的必须重新按当前开通集解析。</p>
     */
    private void evictScopeCaches(Long previousTenantId, Long newTenantId) {
        for (Long tid : new Long[]{previousTenantId, newTenantId}) {
            if (tid == null) {
                continue;
            }
            try {
                moduleEntitlementService.evictTenant(tid);
            } catch (Exception e) {
                log.warn("切换租户后失效模块缓存失败（不影响切换本身）: tenantId={}", tid, e);
            }
        }
        try {
            Long userId = StpUtil.getLoginIdAsLong();
            permissionCacheService.evictUserCache(userId);
        } catch (Exception e) {
            log.warn("切换租户后失效当前用户权限缓存失败（不影响切换本身）", e);
        }
    }

    /** 口径与 TenantModuleController#assertPlatformAdmin 同源：豁免标记即「平台超管」。 */
    private void assertPlatformAdmin() {
        if (!MyBatisPlusConfig.isTenantScopeExempt()) {
            throw BusinessException.forbidden("仅平台管理员可切换租户上下文");
        }
    }

    private String tenantName(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        return tenant == null ? null : tenant.getTenantName();
    }

    private String currentOperator() {
        try {
            return StpUtil.getLoginIdAsString();
        } catch (Exception e) {
            return "(未知)";
        }
    }
}
