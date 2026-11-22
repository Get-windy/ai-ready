package cn.aiedge.identity.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.ratelimit.RateLimit;
import cn.aiedge.identity.mapper.IdentityDiscoveryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一登录入口：身份发现（HRD 的第一步）。
 *
 * <p>只返回「有几个员工身份 / 几个买家身份」，不返回租户名与店铺名 ——
 * 匿名接口暴露归属关系会被用来枚举手机号。用户选定归属域并**认证通过后**，
 * 再由各自的登录流程展示租户/店铺列表。</p>
 *
 * <p>限流 1 qps（按 IP），防止批量探测。</p>
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class IdentityDiscoveryController {

    private final IdentityDiscoveryMapper identityDiscoveryMapper;

    public record DiscoverRequest(String identifier) {
    }

    @RateLimit(key = "auth:discover", type = RateLimit.LimitType.IP, qps = 1, capacity = 5,
            message = "查询过于频繁，请稍后再试")
    @PostMapping("/discover")
    public Result<Map<String, Object>> discover(@RequestBody DiscoverRequest request) {
        String phone = normalize(request == null ? null : request.identifier());
        if (phone == null) {
            throw BusinessException.badRequest("请输入手机号");
        }
        int staff = identityDiscoveryMapper.countStaff(phone);
        int mall = identityDiscoveryMapper.countMall(phone);
        String recommended = staff > 0 && mall > 0 ? "both"
                : staff > 0 ? "staff"
                : mall > 0 ? "mall"
                : "none";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("staffCount", staff);
        data.put("mallCount", mall);
        data.put("recommended", recommended);
        return Result.ok(data);
    }

    private String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String digits = raw.replaceAll("[^0-9]", "");
        return digits.length() >= 7 && digits.length() <= 20 ? digits : null;
    }
}
