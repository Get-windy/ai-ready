package cn.aiedge.common.config;

import cn.aiedge.common.ratelimit.AiReadyRateLimitConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 限流配置属性注册。
 *
 * <p>只负责把 {@link AiReadyRateLimitConfig} 注册进容器；限流器与 MVC 拦截器
 * 分别由 {@code RateLimitInterceptor}（@Component）和 {@code RateLimitWebMvcConfig} 装配。
 *
 * <p>注意：这里**不能**加 {@code @ConditionalOnBean(StringRedisTemplate.class)}。
 * 该类是被组件扫描的普通配置类，条件在配置类解析阶段求值，此时 Redis 自动配置
 * 尚未注册 {@code StringRedisTemplate} 的 BeanDefinition，条件恒为 false ⇒ 整个类被跳过
 * ⇒ {@code AiReadyRateLimitConfig} 从未注册，依赖它的 Bean 启动即失败。
 */
@Configuration
@EnableConfigurationProperties(AiReadyRateLimitConfig.class)
@ConditionalOnProperty(prefix = "ai-ready.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = false)
public class RateLimitAutoConfiguration {
}
