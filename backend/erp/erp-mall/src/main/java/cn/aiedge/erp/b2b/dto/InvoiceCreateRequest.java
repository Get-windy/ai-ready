package cn.aiedge.erp.b2b.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 买家提交发票申请的请求体。
 *
 * <p>⚠️ 金额（amount）**不在此处**：服务端按订单真实总额写入，
 * 避免前端自行指定开票金额。</p>
 */
@Data
@Schema(description = "发票申请提交参数")
public class InvoiceCreateRequest {

    @Schema(description = "商城订单ID（必须属于当前买家）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long orderId;

    @Schema(description = "发票类型：NORMAL=普通发票，SPECIAL=专用发票", requiredMode = Schema.RequiredMode.REQUIRED)
    private String invoiceType;

    @Schema(description = "发票抬头", requiredMode = Schema.RequiredMode.REQUIRED)
    private String title;

    @Schema(description = "纳税人识别号（专票必填）")
    private String taxNo;

    @Schema(description = "开户行及账号（专票可选）")
    private String bankAccount;

    @Schema(description = "地址电话（专票可选）")
    private String addressPhone;

    @Schema(description = "接收发票的邮箱", requiredMode = Schema.RequiredMode.REQUIRED)
    private String email;
}
