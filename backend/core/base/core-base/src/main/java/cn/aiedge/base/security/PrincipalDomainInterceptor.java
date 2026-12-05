package cn.aiedge.base.security;

import cn.aiedge.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/**
 * 身份域隔离：员工域（staff）与商城域（mall）的 token 不能互相串用。
 *
 * <p><b>为什么不能只靠 URL</b>：商城买家与员工共用 Sa-Token，商城 token 是合法登录态，
 * 「登录即可、无权限码」的员工端点（如反馈提交）本来对它敞开。本拦截器把域判断提前到
 * 权限检查之前，fail-closed。</p>
 *
 * <p><b>判定规则</b>（登录后）：
 * <ol>
 *   <li>商城公开路径（登录/商品/店铺/公告/标签/支付回调）：放行；</li>
 *   <li>其它商城路径：只允许 {@code mall}，员工与历史无标记会话一律拒绝；</li>
 *   <li>其它公开路径（文件、图片、健康检查等）：放行；</li>
 *   <li>其余管理端路径：拒绝 {@code mall}；{@code staff} 或历史无标记放行。</li>
 * </ol></p>
 *
 * <p>⚠️ 公开路径清单要与 {@code SaTokenConfig} 的匿名白名单保持一致；新增匿名端点时两处同时改。</p>
 */
@Slf4j
@Component
public class PrincipalDomainInterceptor implements HandlerInterceptor {

    /** 商城域内无需登录的路径（与 SaTokenConfig 的 mall 白名单对应） */
    static final List<String> MALL_PUBLIC_PREFIXES = List.of(
            "/api/v1/mall/auth/",
            "/api/v1/mall/products/",
            "/api/v1/mall/shop/",
            "/api/v1/mall/notice/",
            "/api/v1/mall/tags",
            "/api/v1/mall/payments/callback/"
    );

    /** 与商城无关、但任何域都可能访问的公开路径（文件/图片/探针等） */
    static final List<String> PUBLIC_PREFIXES = List.of(
            "/auth/",
            "/api/auth/",
            "/api/user/login",
            "/api/user/register",
            "/api/tenant-registration/register",
            // 伙伴门户登录（认证前）；其余 /api/partner/** 由 PartnerDomainInterceptor 判定
            "/api/partner/auth/login",
            "/api/temp/reset-password",
            "/api/v2/print/client/",
            "/api/file/view/",
            "/api/erp/md/image/view/",
            "/api/payment/callback/",
            "/api/wms/erp/",
            "/api/v1/warehouse/auth/login",
            "/api/error-report",
            "/api/sse/",
            "/api/dms/channel/callback",
            "/api/open/",
            "/.well-known/",
            "/api/integration/v1/agent-card",
            "/api/integration/v1/auth/login",
            "/xxl-job-admin/",
            "/doc.html",
            "/webjars/",
            "/swagger-resources/",
            "/v3/api-docs",
            "/favicon.ico",
            "/error",
            "/actuator/health"
    );

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        if (!cn.dev33.satoken.stp.StpUtil.isLogin()) {
            // 未登录交给 Sa-Token 拦截器处理，本拦截器只做「已登录者跨域」判定
            return true;
        }

        String path = normalizePath(request);
        String principal = PrincipalType.current();
        Decision decision = decide(path, principal);

        if (decision == Decision.DENY_MALL_ON_STAFF) {
            log.warn("身份域拒绝：商城账号访问管理端 path={}, loginId={}",
                    path, cn.dev33.satoken.stp.StpUtil.getLoginIdDefaultNull());
            throw BusinessException.forbidden("商城账号不能访问管理端接口，请使用员工账号登录");
        }
        if (decision == Decision.DENY_STAFF_ON_MALL) {
            log.warn("身份域拒绝：非商城账号访问商城接口 path={}, principal={}, loginId={}",
                    path, principal, cn.dev33.satoken.stp.StpUtil.getLoginIdDefaultNull());
            throw BusinessException.forbidden("当前登录身份不是商城用户，请使用商城端登录");
        }
        return true;
    }

    /** 纯函数：便于单测覆盖判定口径，避免测试另写一套规则。 */
    static Decision decide(String path, String principal) {
        if (isMallPath(path)) {
            if (startsWithAny(path, MALL_PUBLIC_PREFIXES)) {
                return Decision.ALLOW;
            }
            return PrincipalType.MALL.equals(principal) ? Decision.ALLOW : Decision.DENY_STAFF_ON_MALL;
        }
        if (startsWithAny(path, PUBLIC_PREFIXES)) {
            return Decision.ALLOW;
        }
        return PrincipalType.MALL.equals(principal) ? Decision.DENY_MALL_ON_STAFF : Decision.ALLOW;
    }

    private static boolean isMallPath(String path) {
        return "/api/v1/mall".equals(path) || path.startsWith("/api/v1/mall/");
    }

    private static boolean startsWithAny(String path, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
        }
        return uri;
    }

    enum Decision {
        ALLOW,
        DENY_MALL_ON_STAFF,
        DENY_STAFF_ON_MALL
    }
}
