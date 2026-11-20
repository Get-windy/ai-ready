package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 线下付款单视图（买家查询 / 财务确认共用）。
 *
 * <p>只下发展示所需字段；订单真实支付状态以 {@code orderPaymentStatus} 为准，
 * 前端<b>不得</b>根据本地状态推测"已支付"。</p>
 */
@Data
@Schema(description = "线下付款单")
public class OfflinePaymentDTO {

    @Schema(description = "支付单ID")
    private Long paymentId;

    private Long orderId;

    private String orderNo;

    @Schema(description = "支付单金额（创建时的订单总额快照）")
    private BigDecimal amount;

    @Schema(description = "支付渠道，当前恒为 OFFLINE")
    private String channel;

    @Schema(description = "PENDING / CONFIRMED / CANCELLED")
    private String status;

    @Schema(description = "状态中文说明")
    private String statusText;

    private String remark;

    private LocalDateTime createdAt;

    private Long confirmedBy;

    private LocalDateTime confirmedAt;

    @Schema(description = "订单商城状态：PENDING_PAYMENT / PAID / APPROVED / SHIPPED / COMPLETED / CANCELLED")
    private String orderStatus;

    @Schema(description = "订单支付状态（erp_sale_order.payment_status）：0待支付 1支付中 2已支付 3部分支付 4已退款")
    private Integer orderPaymentStatus;

    @Schema(description = "本次是否复用了已存在的待确认支付单（创建接口返回）")
    private boolean reused;

    @Schema(description = "付款指引：仅包含话术与订单信息，不含任何伪造的收款账户")
    private Guidance guidance;

    @Data
    @Schema(description = "付款指引")
    public static class Guidance {
        private String title;
        private String channelLabel;
        private BigDecimal amount;
        private String orderNo;
        private String statusText;
        private List<String> tips;
    }
}
