package cn.aiedge.partner.config;

import cn.aiedge.partner.security.PartnerDomainInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 伙伴门户 Web 配置：注册伙伴身份域拦截器。
 */
@Configuration
@RequiredArgsConstructor
public class PartnerWebConfig implements WebMvcConfigurer {

    private final PartnerDomainInterceptor partnerDomainInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(partnerDomainInterceptor)
                .addPathPatterns("/**")
                .order(2);
    }
}
