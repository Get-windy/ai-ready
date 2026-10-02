package cn.aiedge.payment.entity;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款请求实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("refund_request")
public class RefundRequest extends BaseEntity {

    /** 支付请求ID */
    private Long paymentId;

    /** 业务来源类型：MALL_ORDER=商城订单；支付中心自建退款为空（迁移 V11.576.0 补列） */
    private String bizType;

    /** 业务来源单据ID（与 bizType 配套） */
    private Long bizId;

    /** 业务来源单号快照（便于退款管理页直接展示） */
    private String bizNo;

    /** 退款金额 */
    private BigDecimal amount;

    /** 退款原因 */
    private String reason;

    /** 退款状态: 0待处理, 1处理中, 2已退款, 3已拒绝 */
    private Integer status;

    /** 第三方退款号 */
    private String channelRefundNo;

    /** 退款完成时间 */
    private LocalDateTime refundedTime;

    /** 申请人ID */
    private Long applicantId;

    /** 申请人姓名 */
    private String applicantName;

    /** 审批人ID */
    private Long approverId;

    /** 审批人姓名（审批时按 approverId 关联 sys_user 回写；迁移 V11.361.4 补列） */
    private String approverName;

    /** 审批备注 */
    private String approveRemark;

    /** 处理时间（审批/回调完成时间；迁移 V11.361.2 补列） */
    private LocalDateTime processTime;
}