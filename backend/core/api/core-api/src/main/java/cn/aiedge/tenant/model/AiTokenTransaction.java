package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * AI Token 钱包流水：充值、消费、平台赠送、退款。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tenant_ai_token_transaction")
public class AiTokenTransaction extends BaseEntity {

    private String txNo;

    /** RECHARGE / CONSUME / GRANT / REFUND */
    private String txType;

    private Long tokens;

    /** 金额（分） */
    private Long amount;

    private Long balanceTokensAfter;

    /** 消费幂等号（AI 网关传入） */
    private String requestId;

    private String remark;
}
