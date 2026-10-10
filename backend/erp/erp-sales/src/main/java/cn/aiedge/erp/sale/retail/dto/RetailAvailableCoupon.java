package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 可用优惠查询结果：客户名下的一张券（含可用与不可用两种状态）。
 *
 * <p>「是否可用 / 可减多少」**不是**本服务自行判断的，而是把该券放进真实促销引擎试算后
 * 回读引擎结论（与结算时同一段 {@code PromotionEngine.validateCoupon} 逻辑）。因此同一张券
 * 在查询侧与结算侧的结论必然一致（例如过期券两侧都不通过）。</p>
 */
@Data
@Accessors(chain = true)
public class RetailAvailableCoupon {

    /** 券 id（erp_loyalty_coupon.id） */
    private Long couponId;
    /** 券码（唯一） */
    private String couponCode;
    /** 券模板名称（mkt_coupon_template.coupon_name） */
    private String couponName;
    /** 券类型：CASH 现金券 / DISCOUNT 折扣券 / FULL_CUT 满减券 */
    private String couponType;
    /** 使用门槛金额（模板 useRule 解析；0 = 无门槛，仅展示用，判定在引擎内） */
    private BigDecimal thresholdAmount;
    /** 可用时可减金额（引擎试算结果）；不可用时为 0 */
    private BigDecimal discountAmount;
    /** 是否可用（引擎试算是否采纳该券） */
    private boolean usable;
    /** 说明：可用时为规则说明（如「满 100 元可用」），不可用时为引擎给出的原因（如「已过期」） */
    private String reason;
    /** 有效期（展示用，判定在引擎内） */
    private LocalDateTime expirationDate;
}
