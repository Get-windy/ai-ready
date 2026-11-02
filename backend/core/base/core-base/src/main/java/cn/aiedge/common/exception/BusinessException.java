package cn.aiedge.common.exception;

/**
 * 业务异常基类
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
public class BusinessException extends RuntimeException {

    /**
     * HTTP 语义码
     */
    private final int code;

    /**
     * 对外稳定错误码（字符串，可为空）
     */
    private final String errorCode;

    /**
     * 错误消息
     */
    private final String message;

    public BusinessException(String message) {
        this(null, 500, message, null);
    }

    public BusinessException(int code, String message) {
        this(null, code, message, null);
    }

    public BusinessException(int code, String message, Throwable cause) {
        this(null, code, message, cause);
    }

    public BusinessException(String errorCode, int code, String message) {
        this(errorCode, code, message, null);
    }

    private BusinessException(String errorCode, int code, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getErrorCode() {
        return errorCode;
    }

    /** 带稳定错误码的业务异常。 */
    public static BusinessException of(String errorCode, int code, String message) {
        return new BusinessException(errorCode, code, message);
    }

    @Override
    public String getMessage() {
        return message;
    }

    /**
     * 创建常用异常
     */
    public static BusinessException notFound(String message) {
        return new BusinessException(404, message);
    }

    public static BusinessException unauthorized(String message) {
        return new BusinessException(401, message);
    }

    public static BusinessException forbidden(String message) {
        return new BusinessException(403, message);
    }

    public static BusinessException badRequest(String message) {
        return new BusinessException(400, message);
    }

    public static BusinessException internalError(String message) {
        return new BusinessException(500, message);
    }
}