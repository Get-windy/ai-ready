package cn.aiedge.erp.b2b.config;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.erp.b2b.service.MallSubscriptionService;
import cn.dev33.satoken.stp.StpUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 商城许可闸门：基础版/专业版订阅到期后，/api/erp/mall/** 与 /api/v1/mall/** 一律 403。
 *
 * <p>订阅页路径 /api/mall-subscription 不在拦截范围，到期后用户仍能续订/购买。
 * 平台超管与系统租户跳过；C 端游客由 {@code MallGuestAccess#requireShop} 另行校验。</p>
 */
@Component
@RequiredArgsConstructor
public class MallLicenseInterceptor implements HandlerInterceptor {

    private final MallSubscriptionService subscriptionService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId == null) {
            // C 端游客：TenantHeaderInterceptor 不写会话，由 MallGuestAccess#requireShop 校验
            return true;
        }
        // 系统租户（平台自己）不做商城许可限制；不依赖 core-api 的 PlatformModules，
        // 避免 erp-mall → core-api 的反向依赖。
        if (Long.valueOf(1L).equals(tenantId)) {
            return true;
        }
        try {
            if (StpUtil.isLogin() && StpUtil.hasRole("SUPER_ADMIN")) {
                return true;
            }
        } catch (Exception ignored) {
            // 无登录态按普通租户处理
        }
        subscriptionService.assertActive(tenantId);
        return true;
    }
}
