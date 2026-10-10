package cn.aiedge.erp.pricing.dto;

import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import lombok.Data;

import java.util.List;

/**
 * 规则完整视图（规则头 + 适用范围 + 条件行，B-1）。
 *
 * <p>列表页的「适用范围 / 条件」两列需要子表数据，而分页端点只返回规则头；
 * 故新增批量查询端点返回本视图，前端一次取回当前页所有规则的子表，避免逐行 N+1。</p>
 */
@Data
public class PricingRuleView {

    private PricingRule rule;

    /** 适用范围（OR 语义；空列表 = 通用） */
    private List<PricingRuleTarget> targets;

    /** 结构化条件行（AND 语义；空列表 = 无条件） */
    private List<PricingRuleCondition> conditions;
}
