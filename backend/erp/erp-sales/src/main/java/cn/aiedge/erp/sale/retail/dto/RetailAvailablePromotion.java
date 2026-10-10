package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;

/**
 * 可用优惠查询结果：一条**当前明细已命中**的促销活动。
 *
 * <p>促销活动由营销促销引擎按「生效中 + 使用范围 + 优先级 + 叠加/互斥 + 封顶」自动匹配，
 * 收银员无需（也不能）指定金额；本对象只是把引擎已命中的结果回显给前端，供收银员核对。</p>
 */
@Data
@Accessors(chain = true)
public class RetailAvailablePromotion {

    /** 促销活动 id（erp_promotion_activity.id） */
    private Long promotionId;
    /** 活动名称 */
    private String promotionName;
    /** 促销模式：满减 / 打折 / 特价 / 满赠 */
    private String promoMode;
    /** 门槛金额（满减的 minAmount；无门槛为 0，仅展示用，判定在引擎内） */
    private BigDecimal thresholdAmount;
    /** 该活动在当前明细下可减金额（引擎计得，已按封顶收敛） */
    private BigDecimal discountAmount;
    /** 来源说明：命中/计算说明文案（展示用） */
    private String sourceText;
}
