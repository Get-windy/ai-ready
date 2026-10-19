package cn.aiedge.erp.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
@TableName("erp_receipt")
public class Receipt {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private String receiptNo;

    private Integer receiptType;

    private Long customerId;

    private String customerName;

    private Long orderId;

    private String orderNo;

    private Long invoiceId;

    private String invoiceNo;

    private LocalDate receiptDate;

    private Integer status;

    private BigDecimal receiptAmount;

    private BigDecimal verifiedAmount;

    private BigDecimal pendingAmount;

    /** 优惠金额 */
    private BigDecimal discountAmount;

    /** 使用预收款 */
    private BigDecimal usePrepaidAmount;

    /** 多收金额（收款超应收转客户预收） */
    private BigDecimal overpayAmount;

    /** 此前应收 */
    private BigDecimal prevReceivable;

    /** 应收余额 */
    private BigDecimal receivableBalance;

    /** 预收余额（可用预收） */
    private BigDecimal prepaidBalance;

    /** 收款账户1 */
    private String receiptAccount1;

    private BigDecimal receiptAmount1;

    /** 收款账户2 */
    private String receiptAccount2;

    private BigDecimal receiptAmount2;

    /** 收款账户3 */
    private String receiptAccount3;

    private BigDecimal receiptAmount3;

    /** 收款账户4 */
    private String receiptAccount4;

    private BigDecimal receiptAmount4;

    private String paymentMethod;

    private String bankAccount;

    private String bankName;

    private String checkNo;

    private String transactionNo;

    private Long salesPersonId;

    private String salesPersonName;

    private Long departmentId;

    private String departmentName;

    private Long approvedBy;

    private LocalDateTime approvedTime;

    private String approvedNote;

    private Long verifiedBy;

    private LocalDateTime verifiedTime;

    private Long completedBy;

    private LocalDateTime completedTime;

    /** 摘要 */
    private String summary;

    /** 附件 */
    private String attachment;

    /** 打印次数 */
    private Integer printCount;

    private String remark;

    private String internalNote;

    /** 业务来源类型: sale/deposit/asset_disposal/other */
    private String sourceType;

    /** 来源业务ID */
    private Long sourceId;

    /** 来源业务编号 */
    private String sourceNo;

    /** 关联预收款ID(预收冲抵时) */
    private Long preReceiptId;

    /** 是否定金冲抵: 0-否 1-是 */
    private Integer depositFlag;

    @TableField(typeHandler = com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler.class)
    private String extInfo;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    @Version
    private Integer versionNo;
}