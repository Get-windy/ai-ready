package cn.aiedge.base.config.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.time.Duration;

/**
 * HTTP 业务指标埋点过滤器（待办 #37 安全半部分）。
 *
 * <p>背景：{@link ApiMetricsConfig} 定义了 {@code ai_ready_api_request_total} /
 * {@code ai_ready_api_response_time} / {@code ai_ready_api_error_total} 三个指标，
 * 但此前**没有任何代码 incr/record**，Prometheus 抓不到任何业务指标。
 * 本过滤器把它们真正接上（复用 {@link ApiMetricsConfig} 里的 builder，不另起指标名）。</p>
 *
 * <p>口径：</p>
 * <ul>
 *   <li>{@code ai_ready_api_request_total{method,uri,status}}：每个请求 +1；</li>
 *   <li>{@code ai_ready_api_response_time{method,uri,status}}：每个请求的耗时；</li>
 *   <li>{@code ai_ready_api_error_total{method,uri,status}}：**仅 5xx**（服务端故障才是告警口径；
 *       4xx 是客户端问题，可按 {@code request_total} 的 status 标签另行聚合，不重复计入 error）。</li>
 * </ul>
 *
 * <p><b>基数（cardinality）风险 —— Prometheus 最常见的自伤</b>：</p>
 * <ol>
 *   <li>{@code uri} 必须用**路由模板**（{@code /order/{id}}），不能是原始路径。
 *       若用原始路径，每个订单号都会生成一条时序，{@code /order/123}、{@code /order/124} …
 *       会把 Prometheus 的时序数打爆（内存与查询双双劣化）。</li>
 *   <li>取不到路由模板时（404、非 DispatcherServlet 处理的请求）**回退为固定值
 *       {@value #URI_UNMATCHED}，绝不用 {@code request.getRequestURI()}** ——
 *       否则随机路径扫描流量（扫描器刷 {@code /admin.php}、{@code /.env} 等）会直接把标签基数打爆。</li>
 *   <li>探针/静态资源请求（{@code /actuator/**}、{@code /static/**}、Swagger 等）整体排除：
 *       这类流量高频且无业务含义，计入会淹没业务指标并推高基数。</li>
 * </ol>
 *
 * <p>本过滤器只做埋点，**不做鉴权**：不拦截、不拒绝任何请求，
 * 鉴权链路由 {@code SaTokenConfig} 与既有的 SaInterceptor 负责，两者互不耦合。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ApiMetricsFilter extends OncePerRequestFilter {

    /**
     * 无路由匹配时的 uri 兜底值。
     * <p>固定常量是刻意的：见类注释第 2 条，用原始路径会打爆标签基数。</p>
     */
    private static final String URI_UNMATCHED = "unmatched";

    /**
     * 排除的路径前缀（探针 / 静态资源 / 接口文档 / 内部调度）。
     * <p>匹配规则：{@code equals(prefix)} 或 {@code startsWith(prefix + "/")}，
     * 避免 {@code /error} 误伤以 {@code /error} 开头的业务路径。</p>
     */
    private static final String[] EXCLUDED_PREFIXES = {
            // 探针：Prometheus 每抓一次 /actuator/prometheus 就是一次请求，计入会自我放大
            "/actuator",
            // 容器错误页转发（OncePerRequestFilter 默认已跳过 error dispatch，此处再兜一层直连）
            "/error",
            // 静态资源与接口文档
            "/static",
            "/webjars",
            "/swagger-ui",
            "/swagger-resources",
            "/v3/api-docs",
            "/doc.html",
            "/favicon.ico",
            // XXL-Job 执行器注册/心跳：未部署 admin 时持续 404，纯噪音（RequestLoggingFilter 亦已跳过）
            "/xxl-job-admin"
    };

    private final Counter.Builder requestCounterBuilder;
    private final Timer.Builder responseTimerBuilder;
    private final Counter.Builder errorCounterBuilder;
    private final MeterRegistry meterRegistry;

    public ApiMetricsFilter(
            @Qualifier("apiRequestCounterBuilder") Counter.Builder requestCounterBuilder,
            @Qualifier("apiResponseTimerBuilder") Timer.Builder responseTimerBuilder,
            @Qualifier("apiErrorCounterBuilder") Counter.Builder errorCounterBuilder,
            MeterRegistry meterRegistry) {
        this.requestCounterBuilder = requestCounterBuilder;
        this.responseTimerBuilder = responseTimerBuilder;
        this.errorCounterBuilder = errorCounterBuilder;
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        for (String prefix : EXCLUDED_PREFIXES) {
            if (uri.equals(prefix) || uri.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        long startNanos = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
            record(request, response.getStatus(), System.nanoTime() - startNanos);
        } catch (ServletException | IOException | RuntimeException e) {
            // 异常穿过本过滤器时，响应状态可能尚未落到 500（交给容器错误页兜底），
            // 此处显式按 5xx 记账，否则错误率会漏统计。异常继续向上抛出，不改变原有语义。
            record(request, 500, System.nanoTime() - startNanos);
            throw e;
        }
    }

    /**
     * 记录一次请求的三个指标。**任何异常都不得影响业务请求**，故整体兜底。
     */
    private void record(HttpServletRequest request, int status, long elapsedNanos) {
        try {
            String method = request.getMethod();
            String uri = resolveUri(request);
            String statusTag = String.valueOf(status);

            requestCounterBuilder.tag("method", method).tag("uri", uri).tag("status", statusTag)
                    .register(meterRegistry).increment();

            responseTimerBuilder.tag("method", method).tag("uri", uri).tag("status", statusTag)
                    .register(meterRegistry).record(Duration.ofNanos(elapsedNanos));

            if (status >= 500) {
                errorCounterBuilder.tag("method", method).tag("uri", uri).tag("status", statusTag)
                        .register(meterRegistry).increment();
            }
        } catch (Throwable t) {
            // 埋点失败绝不能反噬业务：只记警告，不抛出
            log.warn("API 指标埋点失败: {} {}", request.getMethod(), request.getRequestURI(), t);
        }
    }

    /**
     * 解析用于标签的 URI：优先路由模板，取不到回退固定值。
     *
     * <p>{@link HandlerMapping#BEST_MATCHING_PATTERN_ATTRIBUTE} 由 DispatcherServlet
     * 在 handler mapping 阶段写入请求属性；本过滤器位于 DispatcherServlet 之外，
     * 在 {@code filterChain.doFilter} 返回后读取，此时属性已就绪
     * （同仓 {@code ApiCallLogInterceptor} 已用此法）。</p>
     */
    private String resolveUri(HttpServletRequest request) {
        Object best = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (best != null && !best.toString().isBlank()) {
            return best.toString();
        }
        // 见类注释第 2 条：绝不用原始路径回退
        return URI_UNMATCHED;
    }
}
