package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发票申请返回体。amount 为提交时订单总额快照。
 */
@Data
@Schema(description = "发票申请")
public class InvoiceDTO {

    private Long id;

    private Long orderId;

    private String orderNo;

    @Schema(description = "NORMAL=普通发票，SPECIAL=专用发票")
    private String invoiceType;

    private String title;

    private String taxNo;

    private String bankAccount;

    private String addressPhone;

    private String email;

    private BigDecimal amount;

    @Schema(description = "PENDING/ISSUED/REJECTED")
    private String status;

    private LocalDateTime createdAt;
}
