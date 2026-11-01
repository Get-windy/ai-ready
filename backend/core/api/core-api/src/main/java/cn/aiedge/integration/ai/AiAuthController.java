package cn.aiedge.integration.ai;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.service.LoginFlowService;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.ratelimit.RateLimit;
import cn.aiedge.common.utils.ClientIpUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 操作员登录入口。
 *
 * <p><b>AI 操作员与普通操作员是同一类账号</b>：同一张 {@code sys_user}、同一套密码、
 * 同一套租户与权限。两者唯一的区别只有两点：</p>
 * <ol>
 *   <li>调用方是程序，无法识别图形验证码 ⇒ 本入口免验证码；</li>
 *   <li>账号必须由租户管理员开启 {@code ai_enabled} 才允许从这里登录。</li>
 * </ol>
 *
 * <p>因此登录分流（单企业直接登入 / 多企业返回候选）**完全复用普通登录**的
 * {@link LoginFlowService}，这里不实现任何 AI 专属的租户选择或 Token 逻辑。
 * 多企业账号拿到 {@code need_select_tenant} 后，与普通登录一样使用
 * {@code POST /api/auth/select-tenant} 完成第二步。</p>
 *
 * <p>{@code tenantId} 仅作为旧调用方的兼容入参保留但**不参与判定**：
 * 身份确认后由服务端按账号所属企业自动分流，填错也不会再报「该用户不属于所选企业」。</p>
 */
@RestController
@RequestMapping("/api/integration/v1/auth")
@RequiredArgsConstructor
public class AiAuthController {

    private final SysUserService userService;
    private final LoginFlowService loginFlowService;

    @RateLimit(key = "ai:login", type = RateLimit.LimitType.IP, qps = 1, capacity = 10,
            message = "登录尝试过于频繁，请稍后再试")
    @PostMapping("/login")
    public IntegrationApiResponse login(@RequestBody AiDtos.AiLoginRequest request,
                                        HttpServletRequest httpRequest) {
        if (request == null
                || !StringUtils.hasText(request.username())
                || !StringUtils.hasText(request.password())) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "username、password 不能为空");
        }

        SysUser user;
        try {
            user = userService.verifyCredentials(request.username().trim(), request.password());
        } catch (BusinessException e) {
            // 不区分「用户不存在」与「密码错误」，避免账号枚举
            throw new IntegrationApiException(IntegrationErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }

        if (!Boolean.TRUE.equals(user.getAiEnabled())) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN,
                    "该账号不是 AI 操作员账号，请联系租户管理员在用户管理中开启");
        }

        // 与普通操作员完全相同：身份确认后由 LoginFlowService 决定直接登入还是返回候选企业
        LoginFlowService.Outcome outcome = loginFlowService.proceed(user,
                ClientIpUtils.getClientIp(httpRequest));

        Map<String, Object> data = new LinkedHashMap<>();
        if (outcome.needSelectTenant()) {
            // 多企业：与普通登录同口径，交给调用方走 /api/auth/select-tenant
            data.put("need_select_tenant", true);
            data.put("select_token", outcome.selectToken());
            data.put("tenants", loginFlowService.toTenantOptions(outcome.tenants()));
            data.put("last_login_tenant_id", outcome.lastLoginTenantId());
            data.put("select_tenant_url", "/api/auth/select-tenant");
        } else {
            SysTenant tenant = outcome.tenant();
            data.put("token", outcome.token());
            data.put("token_type", "Bearer");
            data.put("ai", true);
            data.put("tenant_id", tenant.getId());
            data.put("tenant_name", tenant.getTenantName());
            // 业务调用走标准接口，path 为绝对路径；不再需要 base_path 前缀
            data.put("base_path", "");
            // 相对路径：调用方用自己的 base URL 拼接，不在服务端写死域名
            data.put("manifest_url", "/api/integration/v1/ai-manifest");
            data.put("guide_url", "/api/integration/v1/ai-guide");
            // 能力发现（MCP/A2A 风格）：登录后按清单动态生成工具，不要硬编码接口
            data.put("capability_protocol", "mcp-like/v1");
            data.put("agent_card_url", "/.well-known/agent-card.json");
            data.put("capability_manifest_url", "/api/integration/v1/ai-manifest");
            data.put("capability_guide_url", "/api/integration/v1/ai-guide");
        }
        return IntegrationApiResponse.ok(data, AiRequestContext.requestId());
    }
}
