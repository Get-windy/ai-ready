package cn.aiedge.erp.pricing.service;

import cn.aiedge.erp.pricing.engine.PricingRulePreview;

import java.math.BigDecimal;

/**
 * 取价预览（B-1 设计书 §4.4）：解释某次取价为什么得到该价。
 *
 * <p>只读、无副作用：不写价格记忆、不落命中审计、不影响真实取价链路。</p>
 */
public interface PricingRulePreviewService {

    /**
     * 预览规则命中链。
     *
     * @param tenantId   租户 id
     * @param productId  商品 id（必填）
     * @param customerId 客户 id（可为空）
     * @param bizType    业务类型：SALE（默认）/ RETAIL / PURCHASE
     * @param quantity   数量（可为空）
     */
    PricingRulePreview preview(Long tenantId, Long productId, Long customerId, String bizType, BigDecimal quantity);
}
