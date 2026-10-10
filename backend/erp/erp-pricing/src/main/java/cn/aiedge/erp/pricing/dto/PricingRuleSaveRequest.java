package cn.aiedge.erp.pricing.dto;

import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import lombok.Data;

import java.util.List;

/**
 * 规则保存请求：规则头 + 适用范围 + 条件行（B-1）。
 */
@Data
public class PricingRuleSaveRequest {

    private PricingRule rule;

    private List<PricingRuleTarget> targets;

    private List<PricingRuleCondition> conditions;
}
