package cn.aiedge.erp.pricing.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 服务端权威取价结果（审计 D1：统一取价入口）。
 *
 * <p>约定：{@code resolved=true} 表示服务端解析到了可用价格（&gt;0），调用方必须以
 * {@code price} 作为金额计算依据；{@code resolved=false} 表示服务端没有可用的权威价，
 * 调用方**不得**凭空猜价（宁缺勿猜），应保留原值并记录告警。</p>
 *
 * @param productId  商品 ID
 * @param customerId 客户 ID（POS 散客可为 null）
 * @param bizType    业务类型：SALE / RETAIL / PURCHASE
 * @param price      权威单价（scale=2；resolved=false 时为 null）
 * @param source     命中来源编码：PRICE_MEMORY / CUSTOMER / GRADE_PRICE / GRADE_DISCOUNT / PRICING_RULE / STANDARD_PRICE / RETAIL_PRICE / PURCHASE_PRICE / COST_PRICE
 * @param sourceText 命中来源中文文案（展示用）
 * @param resolved   是否解析到可用价格
 * @param priceChain 完整价格链（按优先级排列，首条即最终取值来源）
 */
public record PricingResult(
        Long productId,
        Long customerId,
        String bizType,
        BigDecimal price,
        String source,
        String sourceText,
        boolean resolved,
        List<Map<String, Object>> priceChain) {

    /** 无可用权威价时的空结果 */
    public static PricingResult unresolved(Long productId, Long customerId, String bizType,
                                           List<Map<String, Object>> priceChain) {
        return new PricingResult(productId, customerId, bizType, null, null, null, false, priceChain);
    }
}
