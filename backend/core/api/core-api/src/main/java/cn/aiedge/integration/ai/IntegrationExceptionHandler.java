package cn.aiedge.integration.ai;

import cn.aiedge.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 只作用于 {@code cn.aiedge.integration.ai} 的异常转换，避免影响既有业务端点的响应格式。
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "cn.aiedge.integration.ai")
public class IntegrationExceptionHandler {

    @ExceptionHandler(IntegrationApiException.class)
    public ResponseEntity<IntegrationApiResponse> handle(IntegrationApiException e) {
        return ResponseEntity.status(e.getHttpStatus())
                .body(IntegrationApiResponse.error(e.getCode(), e.getMessage(),
                        AiRequestContext.requestId()));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<IntegrationApiResponse> handle(BusinessException e) {
        int status = e.getCode() >= 400 && e.getCode() <= 599 ? e.getCode() : 500;
        String code = status == 400 ? IntegrationErrorCode.INVALID_REQUEST.code()
                : status == 401 ? IntegrationErrorCode.UNAUTHORIZED.code()
                : status == 403 ? IntegrationErrorCode.FORBIDDEN.code()
                : status == 404 ? IntegrationErrorCode.NOT_FOUND.code()
                : IntegrationErrorCode.INTERNAL_ERROR.code();
        return ResponseEntity.status(status)
                .body(IntegrationApiResponse.error(code, e.getMessage(),
                        AiRequestContext.requestId()));
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MissingPathVariableException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<IntegrationApiResponse> handleBadRequest(Exception e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(IntegrationApiResponse.error(IntegrationErrorCode.INVALID_REQUEST.code(),
                        "请求参数格式不正确: " + e.getMessage(),
                        AiRequestContext.requestId()));
    }

    /**
     * Sa-Token 鉴权异常：未登录 → 401，无权限/无角色 → 403。
     *
     * <p>此前这三类异常落到 {@link #handleUnexpected}，被包装成 500 INTERNAL_ERROR，
     * 调用方看到“服务内部错误”，误以为 ERP 故障；实际是账号角色没配对应权限。
     * 按 401/403 返回，并保留原始权限码，便于管理员直接定位。</p>
     */
    @ExceptionHandler({
            cn.dev33.satoken.exception.NotLoginException.class,
            cn.dev33.satoken.exception.NotPermissionException.class,
            cn.dev33.satoken.exception.NotRoleException.class
    })
    public ResponseEntity<IntegrationApiResponse> handleSaToken(Exception e) {
        boolean notLogin = e instanceof cn.dev33.satoken.exception.NotLoginException;
        int status = notLogin ? HttpStatus.UNAUTHORIZED.value() : HttpStatus.FORBIDDEN.value();
        String code = notLogin ? IntegrationErrorCode.UNAUTHORIZED.code()
                : IntegrationErrorCode.FORBIDDEN.code();
        String message = notLogin ? "未登录或登录已过期，请重新登录" : e.getMessage();
        log.warn("[外部 AI集成] 鉴权失败: {} -> {}", e.getClass().getSimpleName(), message);
        return ResponseEntity.status(status)
                .body(IntegrationApiResponse.error(code, message, AiRequestContext.requestId()));
    }

    /**
     * 客户端在响应写出前断开连接。
     *
     * <p>2026-11-18 事件日志：外部 AI 客户端连续请求 {@code /.well-known/agent-card.json}
     * 后立刻断开，17 条 {@code AsyncRequestNotUsableException} 被当成 500 记了完整堆栈。
     * 连接已经没了，既不能再写响应体，也不是服务端故障 —— 记 DEBUG 后直接结束。</p>
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientAbort(AsyncRequestNotUsableException e) {
        log.debug("[外部 AI集成] 客户端提前断开: {}", e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<IntegrationApiResponse> handleUnexpected(Exception e, HttpServletRequest request) {
        String requestId = AiRequestContext.requestId();
        log.error("[外部 AI集成] 请求处理失败: method={}, uri={}, requestId={}",
                request.getMethod(), request.getRequestURI(), requestId, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(IntegrationApiResponse.error(IntegrationErrorCode.INTERNAL_ERROR.code(),
                        "服务内部错误，请携带 request_id 联系 ERP 管理员", requestId));
    }
}
