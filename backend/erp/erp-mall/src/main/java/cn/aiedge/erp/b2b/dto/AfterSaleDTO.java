package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 售后申请返回体。status 原样返回库中值，不由前端或服务端臆造。
 */
@Data
@Schema(description = "售后申请")
public class AfterSaleDTO {

    private Long id;

    private Long orderId;

    private String orderNo;

    @Schema(description = "RETURN=退货，EXCHANGE=换货")
    private String type;

    private String reason;

    private String description;

    @Schema(description = "PENDING/PROCESSING/COMPLETED/REJECTED")
    private String status;

    private LocalDateTime createdAt;
}
