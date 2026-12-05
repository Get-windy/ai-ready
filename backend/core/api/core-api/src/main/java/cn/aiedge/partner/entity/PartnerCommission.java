package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 伙伴佣金台账。
 *
 * <p>口径（2026-12-05 用户确认）：</p>
 * <ul>
 *   <li>基数 = 含税实收金额（{@code tenant_plan_order.price}，单位分）；</li>
 *   <li>首年 50%、续费 10%，比例落快照（{@code rate}），后续改规则不影响历史；</li>
 *   <li>退款时：未结算的置「已冲回」，已结算的追加一条负数 {@code REVERSAL} 冲抵下期；</li>
 *   <li>状态：0 待审核、1 可结算、2 已结算、3 已冲回、4 已驳回。</li>
 * </ul>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_commission")
public class PartnerCommission extends PartnerBaseEntity {

    public static final String TYPE_FIRST_YEAR = "FIRST_YEAR";
    public static final String TYPE_RENEWAL = "RENEWAL";
    public static final String TYPE_REVERSAL = "REVERSAL";

    public static final int STATUS_PENDING = 0;
    public static final int STATUS_SETTLEABLE = 1;
    public static final int STATUS_SETTLED = 2;
    public static final int STATUS_REVERSED = 3;
    public static final int STATUS_REJECTED = 4;

    private Long partnerId;

    private Long tenantId;

    private String tenantName;

    private Long orderId;

    private String orderNo;

    /** FIRST_YEAR / RENEWAL / REVERSAL */
    private String commissionType;

    /** 计费基数（分）：按 baseMode 口径已经换算后的金额 */
    private Long baseAmount;

    /** 基数口径快照：INCLUSIVE 含税实收 / EXCLUSIVE 不含税实收 */
    private String baseMode;

    private BigDecimal rate;

    /** 佣金金额（分），冲回行为负数 */
    private Long commissionAmount;

    /** 0 待审核、1 可结算、2 已结算、3 已冲回、4 已驳回 */
    private Integer status;

    private Long settlementId;

    private LocalDateTime settledTime;

    private String remark;
}
