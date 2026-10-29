package cn.aiedge.integration.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * 集成接口统一响应体。
 *
 * <p>成功：{@code code=OK}；失败：{@code code} 为 {@link IntegrationErrorCode#code()} 中的稳定值。
 * {@code request_id} 与响应头 {@code X-Request-Id} 一致，便于双方对账与排障。</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record IntegrationApiResponse(String code, String message, Object data, String requestId) {

    public static IntegrationApiResponse ok(Object data, String requestId) {
        return new IntegrationApiResponse("OK", "ok", data, requestId);
    }

    public static IntegrationApiResponse error(String code, String message, String requestId) {
        return new IntegrationApiResponse(code, message, null, requestId);
    }
}
