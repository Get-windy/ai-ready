package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * AI Token 预存订单。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tenant_ai_token_order")
public class AiTokenOrder extends BaseEntity {

    private String orderNo;

    /** 金额（分） */
    private Long amount;

    /** 折算 token 数 */
    private Long tokens;

    private Long pricePer1kFen;

    private String payMode;

    private String channel;

    private Long paymentRequestId;

    /** 0待支付 1已到账 3已拒绝 4退款中 5已退款 */
    private Integer status;

    private Long requestedBy;

    private Long confirmedBy;

    private LocalDateTime confirmedTime;

    private String remark;
}
