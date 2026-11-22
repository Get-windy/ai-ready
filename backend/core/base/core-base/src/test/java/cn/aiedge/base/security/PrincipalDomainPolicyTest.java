package cn.aiedge.base.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 身份域判定口径单测。
 *
 * <p>直接测 {@link PrincipalDomainInterceptor#decide} 这个纯函数，
 * 避免测试里另写一套规则（那样改错清单测试也照样绿）。</p>
 */
class PrincipalDomainPolicyTest {

    @Test
    @DisplayName("商城 token 可以访问需要登录的商城接口")
    void mallAllowsMallEndpoint() {
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/v1/mall/chat/conversation", PrincipalType.MALL));
    }

    @Test
    @DisplayName("员工 token 不能访问需要登录的商城接口")
    void staffDeniedOnMallChat() {
        assertEquals(PrincipalDomainInterceptor.Decision.DENY_STAFF_ON_MALL,
                PrincipalDomainInterceptor.decide("/api/v1/mall/chat/conversation", PrincipalType.STAFF));
        assertEquals(PrincipalDomainInterceptor.Decision.DENY_STAFF_ON_MALL,
                PrincipalDomainInterceptor.decide("/api/v1/mall/messages", null));
    }

    @Test
    @DisplayName("商城公开路径对任何域放行")
    void mallPublicPathsAllowed() {
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/v1/mall/products/1", PrincipalType.STAFF));
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/v1/mall/auth/login", PrincipalType.STAFF));
    }

    @Test
    @DisplayName("商城 token 不能访问管理端接口（含无权限码的登录态端点）")
    void mallDeniedOnStaffEndpoints() {
        assertEquals(PrincipalDomainInterceptor.Decision.DENY_MALL_ON_STAFF,
                PrincipalDomainInterceptor.decide("/api/feedback/submit", PrincipalType.MALL));
        assertEquals(PrincipalDomainInterceptor.Decision.DENY_MALL_ON_STAFF,
                PrincipalDomainInterceptor.decide("/api/integration/v1/handoffs/pending", PrincipalType.MALL));
    }

    @Test
    @DisplayName("员工与历史无标记会话（兼容期）可访问管理端接口")
    void staffEndpointsAllowedForStaffAndLegacy() {
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/feedback/submit", PrincipalType.STAFF));
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/feedback/submit", null));
    }

    @Test
    @DisplayName("跨域公开资源（文件/图片/探针）不受身份域限制")
    void sharedPublicResourcesAllowed() {
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/api/file/view/123", PrincipalType.MALL));
        assertEquals(PrincipalDomainInterceptor.Decision.ALLOW,
                PrincipalDomainInterceptor.decide("/actuator/health", PrincipalType.MALL));
    }
}
