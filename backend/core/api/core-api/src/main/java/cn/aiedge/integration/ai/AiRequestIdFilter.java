package cn.aiedge.integration.ai;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 为 {@code /api/integration/v1/**} 生成/透传 {@code X-Request-Id}。
 *
 * <p><b>不做鉴权</b>：AI 账号的登录、租户与权限全部复用 Sa-Token 用户体系。
 * 本过滤器只负责回执链路可追踪。</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class AiRequestIdFilter extends OncePerRequestFilter {

    private static final String PREFIX = "/api/integration/v1";
    private static final String HEADER = "X-Request-Id";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PREFIX + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = request.getHeader(HEADER);
        if (!StringUtils.hasText(requestId)) {
            requestId = UUID.randomUUID().toString();
        }
        response.setHeader(HEADER, requestId);
        AiRequestContext.set(requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            AiRequestContext.clear();
        }
    }
}
