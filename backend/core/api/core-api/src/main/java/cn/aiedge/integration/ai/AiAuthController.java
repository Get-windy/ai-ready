package cn.aiedge.integration.ai;

import cn.aiedge.base.entity.SysUser;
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
 * <p>与普通用户登录同一套账号/密码/租户/权限，只多一个前置条件：
 * 账号必须被租户管理员勾选为「AI 操作员」。登录成功后返回 token 以及
 * **相对路径**的能力清单/调用指南入口；调用方只需把相对路径拼到自己配置的 base URL 后面。</p>
 */
@RestController
@RequestMapping("/api/integration/v1/auth")
@RequiredArgsConstructor
public class AiAuthController {

    private final SysUserService userService;

    @RateLimit(key = "ai:login", type = RateLimit.LimitType.IP, qps = 1, capacity = 10,
            message = "登录尝试过于频繁，请稍后再试")
    @PostMapping("/login")
    public IntegrationApiResponse login(@RequestBody AiDtos.AiLoginRequest request,
                                        HttpServletRequest httpRequest) {
        if (request == null
                || !StringUtils.hasText(request.username())
                || !StringUtils.hasText(request.password())
                || request.tenantId() == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "username、password、tenantId 均不能为空");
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

        String token;
        try {
            token = userService.completeLogin(user, request.tenantId(),
                    ClientIpUtils.getClientIp(httpRequest));
        } catch (BusinessException e) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN, e.getMessage());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("token_type", "Bearer");
        data.put("ai", true);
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
        return IntegrationApiResponse.ok(data, AiRequestContext.requestId());
    }
}
