package cn.aiedge.common.utils;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.server.ServerWebExchange;

/**
 * 客户端真实 IP 解析（全站唯一实现）。
 *
 * <p>统一的原因：同一段「读 X-Forwarded-For」的逻辑此前在本仓被复制了 8 份，
 * 且各份的**可信头清单互不相同**（有的漏了 {@code Proxy-Client-IP} / {@code WL-Proxy-Client-IP}），
 * 于是同一个请求在访问日志、限流键、审计记录里可能解析出不同的 IP。
 *
 * <p>本实现取各份的**并集**：头顺序沿用业界惯例
 * {@code X-Forwarded-For → Proxy-Client-IP → WL-Proxy-Client-IP → X-Real-IP → RemoteAddr}，
 * 每个头都按「非空且不是 unknown」判定，多层代理时取逗号分隔的第一个。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class ClientIpUtils {

    private ClientIpUtils() {
    }

    /** 代理头，按可信度从高到低；X-Forwarded-For 由最外层代理写入，故排第一 */
    private static final String[] PROXY_HEADERS = {
            "X-Forwarded-For", "Proxy-Client-IP", "WL-Proxy-Client-IP",
            "X-Real-IP", "HTTP_CLIENT_IP", "HTTP_X_FORWARDED_FOR"
    };

    /**
     * 解析 Servlet 请求的客户端 IP。
     *
     * @param request 当前请求，可为 null（此时返回 null）
     * @return 客户端 IP；无任何可用信息时返回 {@code request.getRemoteAddr()}
     */
    public static String getClientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String ip = null;
        for (String header : PROXY_HEADERS) {
            ip = request.getHeader(header);
            if (isUsable(ip)) {
                break;
            }
        }
        if (!isUsable(ip)) {
            ip = request.getRemoteAddr();
        }
        return firstOf(ip);
    }

    /**
     * 解析 WebFlux 请求的客户端 IP。
     *
     * @param exchange 当前请求上下文，可为 null（此时返回 null）
     * @return 客户端 IP；无任何可用信息时返回远端地址，远端地址也不可用时返回 null
     */
    public static String getClientIp(ServerWebExchange exchange) {
        if (exchange == null) {
            return null;
        }
        for (String header : PROXY_HEADERS) {
            String ip = exchange.getRequest().getHeaders().getFirst(header);
            if (isUsable(ip)) {
                return firstOf(ip);
            }
        }
        var remoteAddress = exchange.getRequest().getRemoteAddress();
        return remoteAddress == null ? null : firstOf(remoteAddress.getAddress().getHostAddress());
    }

    private static boolean isUsable(String ip) {
        return ip != null && !ip.isEmpty() && !"unknown".equalsIgnoreCase(ip);
    }

    /** 多层代理时取第一个 */
    private static String firstOf(String ip) {
        if (ip != null && ip.contains(",")) {
            return ip.split(",")[0].trim();
        }
        return ip;
    }
}
