package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;

import java.util.List;

/**
 * 一条完整规则（规则头 + 适用范围 + 条件），缓存与求值的原子单位。
 */
public record PricingRuleBundle(
        PricingRule rule,
        List<PricingRuleTarget> targets,
        List<PricingRuleCondition> conditions) {
}
