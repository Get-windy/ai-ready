package cn.aiedge.base.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * `/api/wms/erp/**` 服务间鉴权拦截器的装配（待办 #32）。
 *
 * <p><b>只挂 `/api/wms/erp/**`</b>，且该路径已进 `SaTokenConfig` 白名单 —— 放行的是**可达性**，
 * 准入由本拦截器**唯一**承担（上游是机器调用，没有登录会话可依）。</p>
 *
 * <p>顺序 {@code order = 3}：本仓现有注册为 {@code 0}=SecurityInterceptor、{@code 1}=Sa-Token、
 * {@code 2}=租户头校验，{@code 3} 空闲 —— 取紧邻的空槽（**不要用 2**，会与租户头校验撞号）。
 * 位置效果：令牌门排在 Sa-Token 与租户头之后、业务层之前，未过门者不进入控制器。</p>
 */
@Configuration
@RequiredArgsConstructor
public class WmsErpSharedTokenWebConfig implements WebMvcConfigurer {

    private final WmsErpSharedTokenInterceptor wmsErpSharedTokenInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(wmsErpSharedTokenInterceptor)
                .addPathPatterns("/api/wms/erp/**")
                .order(3);
    }
}
