package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 买家发起线下付款的请求体（{@code POST /api/v1/mall/payments/offline}）。
 */
@Data
@Schema(description = "线下付款发起请求")
public class OfflinePaymentCreateRequest {

    @Schema(description = "商城订单ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long orderId;

    @Schema(description = "买家备注（如转账流水号、付款说明），可空")
    private String remark;
}
