package cn.aiedge.integration.ai;

/**
 * AI 集成请求的 request_id 上下文（仅用于日志与响应回执，不承载身份）。
 *
 * <p>身份与权限完全由 Sa-Token 会话决定：AI 系统用普通账号登录后携带
 * {@code Authorization: Bearer <token>}，与浏览器用户走同一条鉴权链。</p>
 */
public final class AiRequestContext {

    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();

    private AiRequestContext() {
    }

    public static void set(String requestId) {
        REQUEST_ID.set(requestId);
    }

    public static String requestId() {
        String value = REQUEST_ID.get();
        return value == null ? "" : value;
    }

    public static void clear() {
        REQUEST_ID.remove();
    }
}
