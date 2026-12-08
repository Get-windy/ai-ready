package cn.aiedge.erp.sale.support;

/**
 * 销售订单状态（与既有 0~6 数字**一一对应**，不得新增/重排，前端按数字判断）。
 *
 * <p>0 草稿 / 1 待审核 / 2 待发货 / 3 部分发货 / 4 发货完成 / 5 交易完成 / 6 已取消。</p>
 */
public enum SaleOrderStatus {

    DRAFT(0, "草稿"),
    SUBMITTED(1, "待审核"),
    CONFIRMED(2, "待发货"),
    PARTIALLY_SHIPPED(3, "部分发货"),
    SHIPPED(4, "发货完成"),
    COMPLETED(5, "交易完成"),
    CANCELLED(6, "已取消");

    private final int code;
    private final String label;

    SaleOrderStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int code() {
        return code;
    }

    public String label() {
        return label;
    }

    public static SaleOrderStatus of(Integer code) {
        if (code == null) {
            throw new IllegalArgumentException("订单状态为空");
        }
        for (SaleOrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的订单状态: " + code);
    }

    /**
     * 合法迁移表。
     *
     * <p>核心约束：已发货完成/交易完成/已取消是终态，不能回退；取消只允许发生在发货完成之前。
     * 修正已提交单据应走红冲/新单，而不是把状态改回去。</p>
     */
    public boolean canTransitTo(SaleOrderStatus target) {
        if (target == null) {
            return false;
        }
        return switch (this) {
            case DRAFT -> target == SUBMITTED || target == CANCELLED;
            case SUBMITTED -> target == DRAFT || target == CONFIRMED || target == CANCELLED;
            case CONFIRMED -> target == PARTIALLY_SHIPPED || target == SHIPPED || target == CANCELLED;
            // 部分发货后仍可继续发货（3→3 是拣货/发货推进的正常路径），或取消剩余部分
            case PARTIALLY_SHIPPED -> target == PARTIALLY_SHIPPED || target == SHIPPED || target == CANCELLED;
            case SHIPPED -> target == COMPLETED;
            case COMPLETED, CANCELLED -> false;
        };
    }
}
