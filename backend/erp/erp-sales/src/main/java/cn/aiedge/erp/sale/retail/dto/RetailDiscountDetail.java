package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;

/**
 * 一条零售优惠明细（服务端产出的优惠快照单元，落 erp_retail_order_promo_detail）。
 *
 * <p>溯源口径：ruleType + ruleId + ruleName 指明「命中了哪条规则」，amount 是本次优惠额，
 * sourceText 是服务端给出的计算/命中说明，供收银小票与对账回溯。</p>
 */
@Data
@Accessors(chain = true)
public class RetailDiscountDetail {

    /** 规则类别：PROMOTION 促销活动 / COUPON 优惠券 / MANUAL 手动折扣 */
    private String ruleType;
    /** 规则 id：活动 id 或券 id；手动折扣为空 */
    private Long ruleId;
    /** 规则名称：活动名 / 券码；手动折扣为「手动折扣」 */
    private String ruleName;
    /** 促销模式（满减/打折/特价/优惠券…），便于分析域归类 */
    private String promoMode;
    /** ORDER 整单级 / ITEM 商品行级 */
    private String scopeType;
    /** 分摊到哪一行（整单级优惠按行金额占比摊到每一行） */
    private Integer lineNo;
    private Long productId;
    /** 本条优惠额 */
    private BigDecimal amount;

    private Long couponId;
    private String couponCode;
    /** 命中/计算说明（溯源文案） */
    private String sourceText;
    private String remark;
}
