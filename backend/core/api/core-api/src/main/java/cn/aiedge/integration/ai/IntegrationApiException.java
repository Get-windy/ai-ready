package cn.aiedge.integration.ai;

/**
 * 集成接口业务异常：携带稳定的对外错误码与 HTTP 状态。
 */
public class IntegrationApiException extends RuntimeException {

    private final IntegrationErrorCode errorCode;

    public IntegrationApiException(IntegrationErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public IntegrationErrorCode getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return errorCode.httpStatus();
    }

    public String getCode() {
        return errorCode.code();
    }
}
