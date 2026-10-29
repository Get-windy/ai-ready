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
