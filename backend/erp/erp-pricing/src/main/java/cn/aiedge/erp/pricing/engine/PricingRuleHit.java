package cn.aiedge.erp.pricing.engine;

import java.math.BigDecimal;

/**
 * 规则命中结果（B-1）。
 *
 * @param ruleId      命中规则 id
 * @param ruleCode    命中规则编码
 * @param ruleName    命中规则名称
 * @param actionType  动作类型
 * @param actionValue 动作参数
 * @param price       规则计算出的单价（scale=2，&gt;0）
 */
public record PricingRuleHit(
        Long ruleId,
        String ruleCode,
        String ruleName,
        String actionType,
        BigDecimal actionValue,
        BigDecimal price) {

    /** 命中来源展示文案：优先规则名，其次编码。 */
    public String sourceText() {
        return ruleName != null && !ruleName.isBlank() ? ruleName : ruleCode;
    }
}
