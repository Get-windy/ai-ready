package cn.aiedge.base.config;

import cn.dev33.satoken.strategy.SaStrategy;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

/**
 * 允许 A2A 标准发现路径 {@code /.well-known/agent-card.json} 通过 Sa-Token 的路径校验。
 *
 * <p>Sa-Token 默认会拒绝以 {@code /.} 开头的路径（其路径校验把这类路径视为非法），
 * 导致标准 well-known 发现入口在进入 Controller 之前就被拦成「非法请求」。
 * 这里只在路径以 {@code /.well-known/} 开头且不含 {@code ..} 时跳过校验，
 * 其余路径仍走 Sa-Token 原有规则。</p>
 */
@Configuration
public class SaTokenWellKnownConfig {

    @PostConstruct
    public void allowWellKnownPaths() {
        var original = SaStrategy.instance.checkRequestPath;
        SaStrategy.instance.checkRequestPath = (path, request, response) -> {
            if (path != null && path.startsWith("/.well-known/") && !path.contains("..")) {
                return;
            }
            original.run(path, request, response);
        };
    }
}
