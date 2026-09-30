package cn.aiedge.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;
import java.util.List;

/**
 * CORS 跨域配置
 *
 * <p>白名单驱动，来源清单来自 {@code app.cors.allowed-origins}（逗号分隔）。</p>
 *
 * <p>2026-09-30 改造：原先固定 {@code addAllowedOriginPattern("*")} 同时
 * {@code setAllowCredentials(true)}，等于任意站点都能持用户凭证调用本 API。
 * 现改为只放行清单内的来源，<b>没有通配兜底</b>：清单为空或不匹配时不放行（fail-close）。</p>
 *
 * <p>生产环境前端与后端同源（由 nginx 反代 /api），因此通常无需配置；
 * 若前端独立域名部署，用环境变量 {@code CORS_ALLOWED_ORIGINS} 显式列出。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Configuration
public class CorsConfig {

    /** 允许的跨域来源白名单（逗号分隔）。留空 = 不放行任何跨域来源。 */
    @Value("${app.cors.allowed-origins:}")
    private String allowedOrigins;

    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();

        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .toList();
        if (!origins.isEmpty()) {
            config.setAllowedOrigins(origins);
        }

        // 允许所有请求头
        config.addAllowedHeader("*");

        // 允许所有请求方法
        config.addAllowedMethod("*");

        // 允许携带凭证（仅在白名单来源下有意义）
        config.setAllowCredentials(true);

        // 预检请求缓存时间（秒）
        config.setMaxAge(3600L);

        // 暴露的响应头
        config.addExposedHeader("Authorization");
        config.addExposedHeader("Content-Type");
        config.addExposedHeader("X-Requested-With");

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);

        return new CorsFilter(source);
    }
}
