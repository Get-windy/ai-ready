package cn.aiedge.integration.ai;

/**
 * 集成接口的稳定错误码。
 *
 * <p>错误码是**对外契约**，一旦发布不得改名；新增场景只能追加。HTTP 状态与错误码分离，
 * 调用方应优先按 {@code code} 分支，而不是解析中文消息。</p>
 */
public enum IntegrationErrorCode {

    INVALID_REQUEST(400, "INVALID_REQUEST"),
    UNAUTHORIZED(401, "UNAUTHORIZED"),
    FORBIDDEN(403, "FORBIDDEN"),
    NOT_FOUND(404, "NOT_FOUND"),
    SKU_NOT_FOUND(404, "SKU_NOT_FOUND"),
    CUSTOMER_NOT_FOUND(404, "CUSTOMER_NOT_FOUND"),
    WAREHOUSE_NOT_FOUND(404, "WAREHOUSE_NOT_FOUND"),
    ORDER_NOT_FOUND(404, "ORDER_NOT_FOUND"),
    RETURN_NOT_FOUND(404, "RETURN_NOT_FOUND"),
    EXCHANGE_NOT_FOUND(404, "EXCHANGE_NOT_FOUND"),
    AMBIGUOUS_SKU(409, "AMBIGUOUS_SKU"),
    AMBIGUOUS_CUSTOMER(409, "AMBIGUOUS_CUSTOMER"),
    AMBIGUOUS_ORDER(409, "AMBIGUOUS_ORDER"),
    CREDIT_LIMIT_EXCEEDED(409, "CREDIT_LIMIT_EXCEEDED"),
    DUPLICATE_ORDER(409, "DUPLICATE_ORDER"),
    DUPLICATE_REQUEST(409, "DUPLICATE_REQUEST"),
    ORDER_STATE_INVALID(409, "ORDER_STATE_INVALID"),
    PRICE_NOT_FOUND(422, "PRICE_NOT_FOUND"),
    ITEM_NOT_IN_ORDER(422, "ITEM_NOT_IN_ORDER"),
    QUANTITY_EXCEEDS_ORDER(422, "QUANTITY_EXCEEDS_ORDER"),
    RATE_LIMITED(429, "RATE_LIMITED"),
    INTERNAL_ERROR(500, "INTERNAL_ERROR"),
    SERVICE_UNAVAILABLE(503, "SERVICE_UNAVAILABLE");

    private final int httpStatus;
    private final String code;

    IntegrationErrorCode(int httpStatus, String code) {
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String code() {
        return code;
    }
}
