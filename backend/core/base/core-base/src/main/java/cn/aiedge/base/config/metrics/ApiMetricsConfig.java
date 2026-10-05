package cn.aiedge.base.config.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;


/**
 * 应用层监控指标配置
 *
 * 指标类型：
 * 1. HTTP请求量 - api_request_total
 * 2. 响应时间 - api_response_time
 * 3. 错误率 - api_error_total
 * 4. 活跃请求 - api_active_requests
 *
 * <p>本类只**定义**指标（名称/描述/公共标签），不负责打点。
 * 三个 builder 由 {@link ApiMetricsFilter} 在每次 HTTP 请求结束时附加
 * {@code method}/{@code uri}/{@code status} 标签后注册并 incr/record ——
 * 打点值因此是动态的，不能在这里预注册（否则标签被写死、无法按接口聚合）。
 * 注意：标签基数风险见 {@link ApiMetricsFilter} 类注释（uri 必须用路由模板）。</p>
 *
 * @author devops-engineer
 * @since 1.0.0
 */
@Configuration
public class ApiMetricsConfig {

    public static final String API_REQUEST_TOTAL = "ai_ready_api_request_total";
    public static final String API_RESPONSE_TIME = "ai_ready_api_response_time";
    public static final String API_ERROR_TOTAL = "ai_ready_api_error_total";
    public static final String API_ACTIVE_REQUESTS = "ai_ready_api_active_requests";

    @Bean
    public Counter.Builder apiRequestCounterBuilder(MeterRegistry registry) {
        return Counter.builder(API_REQUEST_TOTAL)
                .description("Total number of API requests")
                .tags("service", "ai-ready");
    }

    @Bean
    public Timer.Builder apiResponseTimerBuilder(MeterRegistry registry) {
        return Timer.builder(API_RESPONSE_TIME)
                // 单位说明：Micrometer Timer 内部按纳秒记录，Prometheus 导出时**恒为秒**
                // （暴露为 ai_ready_api_response_time_seconds_{count,sum,max}）。
                // 旧描述写 "in milliseconds" 会误导看板换算，故改为不写死单位。
                .description("API response time (Prometheus exports in seconds)")
                .tags("service", "ai-ready");
    }

    @Bean
    public Counter.Builder apiErrorCounterBuilder(MeterRegistry registry) {
        return Counter.builder(API_ERROR_TOTAL)
                .description("Total number of API errors")
                .tags("service", "ai-ready");
    }
}