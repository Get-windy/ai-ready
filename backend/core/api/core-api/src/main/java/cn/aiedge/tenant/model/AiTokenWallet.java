package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 租户 AI Token 预付费钱包。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tenant_ai_token_wallet")
public class AiTokenWallet extends BaseEntity {

    private Long balanceTokens;

    /** 余额估值（分，按最近一次结算单价） */
    private Long balanceAmount;

    /** 预警阈值（tokens） */
    private Long alertThresholdTokens;

    private Long lastRechargeTokens;

    private LocalDateTime lastAlertAt;

    private Integer status;
}
