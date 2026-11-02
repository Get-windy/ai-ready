package cn.aiedge.erp.sale.support;

/**
 * 销售订单内部状态（0~6）与对外状态码的唯一映射。
 *
 * <p>人类页面与外部系统共用同一套口径，避免各处在 switch 里各写一份。</p>
 */
public final class SaleOrderStatuses {

    private SaleOrderStatuses() {
    }

    /** 对外稳定状态码。 */
    public static String code(Integer status) {
        int s = status == null ? -1 : status;
        return switch (s) {
            case 0 -> "DRAFT";
            case 1 -> "SUBMITTED";
            case 2 -> "CONFIRMED";
            case 3, 4 -> "SHIPPED";
            case 5 -> "COMPLETED";
            case 6 -> "CANCELLED";
            default -> "UNKNOWN";
        };
    }

    /** 中文状态名。 */
    public static String name(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case 0 -> "草稿";
            case 1 -> "待审核";
            case 2 -> "待发货";
            case 3 -> "部分发货";
            case 4 -> "发货完成";
            case 5 -> "交易完成";
            case 6 -> "已取消";
            default -> "未知";
        };
    }
}
