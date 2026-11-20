package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 买家提交售后申请的请求体。
 * 订单号、金额、买家、租户均由服务端从会话与订单推断，前端传值不被采信。
 */
@Data
@Schema(description = "售后申请提交参数")
public class AfterSaleCreateRequest {

    @Schema(description = "商城订单ID（必须属于当前买家）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long orderId;

    @Schema(description = "售后类型：RETURN=退货，EXCHANGE=换货", requiredMode = Schema.RequiredMode.REQUIRED)
    private String type;

    @Schema(description = "售后原因", requiredMode = Schema.RequiredMode.REQUIRED)
    private String reason;

    @Schema(description = "问题描述（可选）")
    private String description;
}
