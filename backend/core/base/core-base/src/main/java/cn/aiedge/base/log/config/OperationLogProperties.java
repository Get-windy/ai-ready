package cn.aiedge.base.log.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * 操作日志自动留痕配置
 *
 * <p>前缀 {@code app.oper-log}。两个清单都有安全默认值 —— 不配置也能以
 * 「记全量写操作、遮蔽敏感字段」的方式运行。
 *
 * <p>设计取舍：**不提供**「是否自动留痕」的总开关。审计留痕的完整性本身就是需求，
 * 一个能被随手关掉的开关只会让日志出现无法解释的空洞，事后无法自证清白。
 * 需要排除的应落到 {@link #excludePaths} 的精确路径上，而不是整片关掉。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.oper-log")
public class OperationLogProperties {

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /**
     * 不记录操作日志的请求路径（Ant 风格，匹配 requestURI）。
     *
     * <p>默认排除「无登录态的高频机器调用」：Windows 打印客户端的心跳/轮询、
     * Agent 心跳。这些接口用 authKey / agentCode 鉴权，不属任何登录用户，
     * 量大且审计价值为零，纳入只会把 sys_oper_log 冲成噪音（且拿不到 userId，无法归属）。
     *
     * <p>注意：只读轮询（GET）已被切面的「非 GET」规则挡掉，这里只针对
     * **用 POST 做的高频无审计价值调用**。
     */
    private List<String> excludePaths = new ArrayList<>(List.of(
            "/api/v2/print/client/**",
            "/api/agent/heartbeat"
    ));

    /**
     * 需要遮蔽的字段名（大小写不敏感、**包含**匹配）。序列化请求参数前，
     * 这些键的值会被替换为 {@code ***}。
     *
     * <p>为什么必须做：自动留痕会覆盖登录、改密、客户端鉴权等接口，其入参
     * 含明文口令 / authKey / token —— 不遮蔽就等于把凭据写进 sys_oper_log，
     * 而该表是按天全量落库、可被运维导出的。
     */
    private List<String> sensitiveKeys = new ArrayList<>(List.of(
            "password", "passwd", "pwd", "token", "secret",
            "authkey", "apikey", "accesskey", "privatekey",
            "authorization", "credential"
    ));

    /** 请求路径是否在排除清单内 */
    public boolean isExcluded(String requestUri) {
        if (requestUri == null || excludePaths == null || excludePaths.isEmpty()) {
            return false;
        }
        for (String pattern : excludePaths) {
            if (pattern != null && MATCHER.match(pattern, requestUri)) {
                return true;
            }
        }
        return false;
    }

    /** 字段名是否为敏感字段（大小写不敏感的包含匹配） */
    public boolean isSensitiveKey(String key) {
        if (key == null || sensitiveKeys == null || sensitiveKeys.isEmpty()) {
            return false;
        }
        String lower = key.toLowerCase();
        for (String sensitive : sensitiveKeys) {
            if (sensitive != null && !sensitive.isEmpty() && lower.contains(sensitive.toLowerCase())) {
                return true;
            }
        }
        return false;
    }
}
