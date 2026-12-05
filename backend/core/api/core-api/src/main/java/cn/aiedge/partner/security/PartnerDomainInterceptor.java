package cn.aiedge.partner.security;

import cn.aiedge.base.security.PrincipalType;
import cn.aiedge.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 伙伴身份域隔离：
 * <ul>
 *   <li>伙伴 token 只能访问 {@code /api/partner/**}；</li>
 *   <li>{@code /api/partner/**}（登录接口除外）只接受伙伴 token，员工/商城 token 一律拒绝。</li>
 * </ul>
 *
 * <p>这是「伙伴看不到客户业务数据」的第一道闸门。第二道是租户插件：伙伴会话没有
 * {@code tenantId}，对任何非忽略表都会注入 {@code tenant_id = null}（fail-closed）。
 * 两道叠加以防单点失效。</p>
 */
@Slf4j
@Component
public class PartnerDomainInterceptor implements HandlerInterceptor {

    public static final String LOGIN_PATH = "/api/partner/auth/login";
    private static final String PARTNER_PREFIX = "/api/partner/";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        String path = normalizePath(request);
        boolean partnerPath = path.startsWith(PARTNER_PREFIX);
        String principal = PrincipalType.current();
        boolean partnerLogin = PrincipalType.PARTNER.equals(principal);

        if (!partnerPath) {
            if (partnerLogin) {
                log.warn("伙伴身份域拒绝：伙伴账号访问非伙伴接口 path={}", path);
                throw BusinessException.forbidden("推广伙伴账号只能访问伙伴门户接口");
            }
            return true;
        }

        // 登录接口发生在认证前，必须匿名可达
        if (LOGIN_PATH.equals(path)) {
            return true;
        }
        if (!cn.dev33.satoken.stp.StpUtil.isLogin()) {
            // 交给 Sa-Token 拦截器拒绝
            return true;
        }
        if (!partnerLogin) {
            log.warn("伙伴身份域拒绝：非伙伴账号访问伙伴接口 path={}, principal={}", path, principal);
            throw BusinessException.forbidden("伙伴门户仅限推广伙伴账号访问");
        }
        return true;
    }

    private static String normalizePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
        }
        return uri;
    }
}
