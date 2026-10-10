package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRuleTarget;

import java.util.List;

/**
 * 规则「具体度」评分（B-1 排序第一关键字）。
 *
 * <p>越具体越优先：客户专属 &gt; 客户等级/分组 &gt; 商品专属 &gt; 商品分类 &gt; 品牌
 * &gt; 渠道/区域 &gt; 通用。同一规则多目标时取最高分；规则无目标 = 通用 = 0。</p>
 *
 * <p>未知范围类型记 0（fail-closed：不会被误当成通用规则而参与排序）。</p>
 */
public final class RuleSpecificity {

    private RuleSpecificity() {
    }

    /** 各范围类型的具体度分值（数值仅用于比较大小，无绝对含义）。 */
    public static int scoreOfTargetType(String targetType) {
        if (targetType == null) {
            return 0;
        }
        return switch (targetType) {
            case "CUSTOMER" -> 100;
            case "CUSTOMER_GRADE" -> 90;
            case "CUSTOMER_GROUP" -> 85;
            case "PRODUCT" -> 80;
            case "PRODUCT_CATEGORY" -> 70;
            case "BRAND" -> 60;
            case "CHANNEL" -> 50;
            case "REGION" -> 40;
            default -> 0;
        };
    }

    /** 规则具体度：其全部目标类型分值的最大值；无目标 = 0（通用）。 */
    public static int scoreOfRule(List<PricingRuleTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return 0;
        }
        int max = 0;
        for (PricingRuleTarget target : targets) {
            max = Math.max(max, scoreOfTargetType(target.getTargetType()));
        }
        return max;
    }
}
