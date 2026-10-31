package cn.aiedge.common.log;

import cn.aiedge.common.utils.ClientIpUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 请求日志过滤器
 * 为每个请求设置追踪上下文，记录请求耗时
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "ai-ready.log", name = "request-logging", havingValue = "true", matchIfMissing = true)
public class RequestLoggingFilter extends OncePerRequestFilter {

    /**
     * 请求开始时间在 request 上的属性名。
     *
     * <p>OperLogAspect 等切面据此计算耗时；此前本过滤器只把 startTime 放在局部变量里，
     * 属性从未设置 → 切面 {@code (Long) request.getAttribute("startTime")} 对 null 拆箱，
     * 每次带 {@code @OperLog} 的请求都抛 NPE，操作日志静默丢失（2026-10-30 结构化日志实证）。</p>
     */
    public static final String ATTR_START_TIME = "startTime";

    /** 慢请求阈值（毫秒） */
    private static final long SLOW_REQUEST_THRESHOLD = 1000;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain filterChain) throws ServletException, IOException {
        long startTime = System.currentTimeMillis();
        request.setAttribute(ATTR_START_TIME, startTime);

        try {
            // 初始化日志上下文
            initLogContext(request);
            
            log.debug("请求开始: {} {}", request.getMethod(), request.getRequestURI());
            
            filterChain.doFilter(request, response);
            
        } finally {
            long duration = System.currentTimeMillis() - startTime;
            int status = response.getStatus();
            
            // 记录请求日志
            recordRequestLog(request, status, duration);
            
            // 清理上下文
            LogContext.clear();
        }
    }

    /**
     * 初始化日志上下文
     */
    private void initLogContext(HttpServletRequest request) {
        // 追踪ID：优先从请求头获取（链路追踪）
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isEmpty()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        LogContext.setTraceId(traceId);
        
        // Span ID
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        LogContext.setSpanId(spanId);
        
        // 请求ID
        String requestId = request.getHeader("X-Request-Id");
        if (requestId == null || requestId.isEmpty()) {
            requestId = UUID.randomUUID().toString().replace("-", "");
        }
        LogContext.setRequestId(requestId);
        
        // 客户端IP
        String clientIp = ClientIpUtils.getClientIp(request);
        LogContext.put("clientIp", clientIp);
        
        // 设置响应头
        // Note: response对象在finally中可用
    }

    /**
     * 记录请求日志
     */
    private void recordRequestLog(HttpServletRequest request, int status, long duration) {
        String method = request.getMethod();
        String uri = request.getRequestURI();
        String query = request.getQueryString();
        String fullUrl = query != null ? uri + "?" + query : uri;

        // XXL-Job执行器注册/心跳流量走内部 admin 路径，未部署 xxl-job-admin 时会产生持续 404 日志噪音，跳过记录
        if (uri.startsWith("/xxl-job-admin")) {
            return;
        }

        // 先判错误、再判慢：原顺序把「又慢又 5xx」的请求只记成 WARN 慢请求，
        // 结构化日志里因此看不到这条 ERROR（5xx 才是需要告警的信号）。
        if (status >= 500) {
            log.error("请求异常: {} {} - status={}, duration={}ms", method, fullUrl, status, duration);
        } else if (status >= 400) {
            log.warn("客户端错误: {} {} - status={}, duration={}ms", method, fullUrl, status, duration);
        } else if (duration > SLOW_REQUEST_THRESHOLD) {
            log.warn("慢请求: {} {} - status={}, duration={}ms", method, fullUrl, status, duration);
        } else {
            log.debug("请求完成: {} {} - status={}, duration={}ms", method, fullUrl, status, duration);
        }
    }

}
