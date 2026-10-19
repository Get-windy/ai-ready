package cn.aiedge.erp.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
@TableName("erp_payment")
public class Payment {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private String paymentNo;

    private Integer paymentType;

    private Long supplierId;

    private String supplierName;

    private Long orderId;

    private String orderNo;

    private Long invoiceId;

    private String invoiceNo;

    private LocalDate paymentDate;

    private Integer status;

    private BigDecimal paymentAmount;

    private BigDecimal verifiedAmount;

    private BigDecimal pendingAmount;

    /** 优惠金额 */
    private BigDecimal discountAmount;

    /** 使用预付款 */
    private BigDecimal usePrepaidAmount;

    /** 多付金额（付款超应付转供应商预付） */
    private BigDecimal overpayAmount;

    /** 此前应付 */
    private BigDecimal prevPayable;

    /** 应付余额 */
    private BigDecimal payableBalance;

    /** 预付款余额（可用预付） */
    private BigDecimal prepaidBalance;

    /** 付款账户1 */
    private String paymentAccount1;

    private BigDecimal paymentAmount1;

    /** 付款账户2 */
    private String paymentAccount2;

    private BigDecimal paymentAmount2;

    /** 付款账户3 */
    private String paymentAccount3;

    private BigDecimal paymentAmount3;

    /** 付款账户4 */
    private String paymentAccount4;

    private BigDecimal paymentAmount4;

    private String paymentMethod;

    private String bankAccount;

    private String bankName;

    private String checkNo;

    private String transactionNo;

    private Long purchaserId;

    private String purchaserName;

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

    /** 业务来源类型: purchase/deposit/expense/asset/other */
    private String sourceType;

    /** 来源业务ID */
    private Long sourceId;

    /** 来源业务编号 */
    private String sourceNo;

    /** 关联预付款ID(预付冲抵时) */
    private Long prePaymentId;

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