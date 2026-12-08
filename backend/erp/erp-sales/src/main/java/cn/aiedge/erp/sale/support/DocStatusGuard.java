package cn.aiedge.erp.sale.support;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.exception.ErrorCodes;

/**
 * 销售订单状态迁移守卫。
 *
 * <p>只做一件事：把「当前状态 → 目标状态」的合法性收敛到一处，避免每个 Service 方法各写一套
 * {@code if (status != X)}。错误码统一用 {@link ErrorCodes#ORDER_STATE_INVALID}（409）。</p>
 */
public final class DocStatusGuard {

    private DocStatusGuard() {
    }

    public static SaleOrderStatus of(Integer status) {
        try {
            return SaleOrderStatus.of(status);
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(ErrorCodes.ORDER_STATE_INVALID, 409, e.getMessage());
        }
    }

    /**
     * 断言允许从 {@code from} 迁移到 {@code to}；不合法直接抛 409。
     */
    public static void assertTransit(Integer from, SaleOrderStatus to) {
        SaleOrderStatus current = of(from);
        if (!current.canTransitTo(to)) {
            throw BusinessException.of(ErrorCodes.ORDER_STATE_INVALID, 409,
                    "订单状态不允许从「" + current.label() + "」变为「" + to.label() + "」");
        }
    }
}
