package cn.aiedge.erp.b2b.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 商城许可拦截器注册。
 *
 * <p>只覆盖商城管理端与 C 端接口；订阅自身的接口（/api/mall-subscription）不拦，
 * 保证到期后仍可续订/购买。</p>
 */
@Configuration
@RequiredArgsConstructor
public class MallWebConfig implements WebMvcConfigurer {

    private final MallLicenseInterceptor mallLicenseInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(mallLicenseInterceptor)
                .addPathPatterns("/api/erp/mall/**", "/api/v1/mall/**")
                .excludePathPatterns("/api/erp/mall/subscription/**",
                        "/api/v1/mall/subscription/**");
    }
}
