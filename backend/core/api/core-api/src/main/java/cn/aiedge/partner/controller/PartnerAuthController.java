package cn.aiedge.partner.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.common.ratelimit.RateLimit;
import cn.aiedge.partner.service.PartnerAuthService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 伙伴门户认证。独立入口 {@code /api/partner/auth/login}，与员工账号完全隔离。
 */
@Tag(name = "推广伙伴认证", description = "伙伴门户登录、登出、当前账号")
@RestController
@RequestMapping("/api/partner/auth")
@RequiredArgsConstructor
public class PartnerAuthController {

    private final PartnerAuthService partnerAuthService;

    public record LoginRequest(String username, String password) {
    }

    @Operation(summary = "伙伴登录")
    @RateLimit(key = "partner:login", type = RateLimit.LimitType.IP, qps = 1, capacity = 10,
            message = "登录尝试过于频繁，请稍后再试")
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody LoginRequest request) {
        return Result.ok("登录成功",
                partnerAuthService.login(request == null ? null : request.username(),
                        request == null ? null : request.password()));
    }

    @Operation(summary = "伙伴登出")
    @SaCheckLogin
    @PostMapping("/logout")
    public Result<Void> logout() {
        partnerAuthService.logout();
        return Result.ok("已退出登录", null);
    }

    @Operation(summary = "当前伙伴账号信息")
    @SaCheckLogin
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        return Result.ok(partnerAuthService.profile());
    }
}
