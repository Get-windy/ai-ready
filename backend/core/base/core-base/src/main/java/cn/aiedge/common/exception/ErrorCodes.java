package cn.aiedge.common.exception;

/**
 * 对外稳定错误码（字符串）。
 *
 * <p>调用方只按 errorCode 分支，不解析中文 message。人类前端与外部系统共用同一套码。</p>
 */
public final class ErrorCodes {

    private ErrorCodes() {
    }

    public static final String PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND";
    public static final String STOCK_EMPTY = "STOCK_EMPTY";
    public static final String PRICE_NOT_FOUND = "PRICE_NOT_FOUND";
    public static final String CUSTOMER_NOT_FOUND = "CUSTOMER_NOT_FOUND";
    public static final String ORDER_STATE_INVALID = "ORDER_STATE_INVALID";
    public static final String DUPLICATE_ORDER = "DUPLICATE_ORDER";
    public static final String TENANT_REQUIRED = "TENANT_REQUIRED";
    public static final String RATE_LIMITED = "RATE_LIMITED";

    // 通用兜底码
    public static final String BAD_REQUEST = "BAD_REQUEST";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";
}
