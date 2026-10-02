package cn.aiedge.erp.b2b.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商城订单退款请求（POST /api/erp/mall/admin/order/{id}/refund）
 *
 * <p>与前端 {@code mallOrderApi.refund(id, { amount, reason, remark })} 一一对应。</p>
 *
 * <p>口径说明（2026-09-30 修正）：{@code erp_sale_order} 仍无独立「退款金额」列，但退款金额
 * **不再只是备注** —— 它会落到 {@code refund_request.amount}（带 biz_type=MALL_ORDER /
 * biz_id=订单ID 的业务关联），与退款原因一起进入《退款管理》并可对账；
 * 订单单头 remark 只留一行摘要，便于在订单页直读。{@code payment_status} 仍置 4（已退款），
 * 退款率统计口径不变。</p>
 */
@Data
public class MallOrderRefundRequest {

    /** 退款金额；为空时按订单已收金额全额退 */
    private BigDecimal amount;

    /** 退款原因 */
    private String reason;

    /** 备注 */
    private String remark;
}
