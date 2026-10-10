package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 结构化规则的匹配判定（B-1）：有效期窗口 + 适用范围 + 条件行。
 *
 * <p><b>不引入任何表达式/脚本求值</b>：字段与运算符都是闭集，无法解析时一律按
 * <b>不匹配</b>处理（fail-closed），宁可回落默认价，也不猜。</p>
 */
@Slf4j
public final class PricingRuleMatcher {

    private PricingRuleMatcher() {
    }

    /** 有效期窗口：起止均可为空（不设边界），含端点。 */
    public static boolean windowActive(PricingRule rule, LocalDateTime now) {
        if (rule.getEffectiveFrom() != null && now.isBefore(rule.getEffectiveFrom())) {
            return false;
        }
        return rule.getEffectiveTo() == null || !now.isAfter(rule.getEffectiveTo());
    }

    /** 适用范围：规则无目标行 = 通用；否则任一行命中即匹配（OR 语义）。 */
    public static boolean targetsMatch(List<PricingRuleTarget> targets, PricingRuleContext ctx) {
        if (targets == null || targets.isEmpty()) {
            return true;
        }
        for (PricingRuleTarget target : targets) {
            if (targetMatches(target, ctx)) {
                return true;
            }
        }
        return false;
    }

    private static boolean targetMatches(PricingRuleTarget target, PricingRuleContext ctx) {
        String expected = trimToNull(target.getTargetValue());
        if (expected == null || target.getTargetType() == null) {
            return false;
        }
        return switch (target.getTargetType()) {
            case "CUSTOMER" -> equalsId(ctx.customerId(), expected);
            case "CUSTOMER_GRADE" -> equalsText(ctx.customerGrade(), expected);
            case "CUSTOMER_GROUP" -> equalsText(ctx.customerGroup(), expected);
            case "PRODUCT" -> equalsId(ctx.productId(), expected);
            case "PRODUCT_CATEGORY" -> equalsId(ctx.categoryId(), expected);
            case "BRAND" -> equalsText(ctx.brand(), expected);
            case "CHANNEL" -> equalsText(ctx.channel(), expected);
            case "REGION" -> equalsText(ctx.region(), expected);
            default -> false;
        };
    }

    /** 条件行：全部满足才命中（AND 语义）；无条件行 = 无条件。 */
    public static boolean conditionsMatch(List<PricingRuleCondition> conditions, PricingRuleContext ctx) {
        if (conditions == null || conditions.isEmpty()) {
            return true;
        }
        for (PricingRuleCondition condition : conditions) {
            if (!conditionMatches(condition, ctx)) {
                return false;
            }
        }
        return true;
    }

    private static boolean conditionMatches(PricingRuleCondition condition, PricingRuleContext ctx) {
        String field = condition.getField();
        String operator = condition.getOperator();
        if (field == null || operator == null) {
            return false;
        }
        return switch (field) {
            case "QTY" -> compareNumbers(ctx.quantity(), operator, condition.getValue(), condition.getValue2(), condition);
            case "AMOUNT" -> compareNumbers(ctx.amount(), operator, condition.getValue(), condition.getValue2(), condition);
            case "WEEKDAY" -> ctx.weekday() < 1
                    ? false
                    : compareNumbers(BigDecimal.valueOf(ctx.weekday()), operator,
                            condition.getValue(), condition.getValue2(), condition);
            case "DATE" -> compareDates(ctx.bizDate(), operator, condition);
            default -> {
                log.debug("定价规则条件字段未知，按不匹配处理: field={}", field);
                yield false;
            }
        };
    }

    // ── 数值比较（QTY / AMOUNT / WEEKDAY）──

    private static boolean compareNumbers(BigDecimal actual, String operator, String value, String value2,
                                          PricingRuleCondition condition) {
        if (actual == null) {
            return false;
        }
        try {
            if ("IN".equals(operator)) {
                for (String item : splitList(value)) {
                    if (actual.compareTo(new BigDecimal(item)) == 0) {
                        return true;
                    }
                }
                return false;
            }
            BigDecimal left = new BigDecimal(trimRequired(value, condition));
            if ("BETWEEN".equals(operator)) {
                BigDecimal right = new BigDecimal(trimRequired(value2, condition));
                BigDecimal low = left.min(right);
                BigDecimal high = left.max(right);
                return actual.compareTo(low) >= 0 && actual.compareTo(high) <= 0;
            }
            return switch (operator) {
                case ">=" -> actual.compareTo(left) >= 0;
                case "<=" -> actual.compareTo(left) <= 0;
                case ">" -> actual.compareTo(left) > 0;
                case "<" -> actual.compareTo(left) < 0;
                case "=" -> actual.compareTo(left) == 0;
                default -> {
                    log.debug("定价规则运算符未知，按不匹配处理: operator={}", operator);
                    yield false;
                }
            };
        } catch (RuntimeException e) {
            log.debug("定价规则条件值不可解析，按不匹配处理: op={}, value={}, value2={}", operator, value, value2);
            return false;
        }
    }

    // ── 日期比较（DATE）──

    private static boolean compareDates(LocalDate actual, String operator, PricingRuleCondition condition) {
        if (actual == null) {
            return false;
        }
        try {
            if ("IN".equals(operator)) {
                for (String item : splitList(condition.getValue())) {
                    if (actual.isEqual(LocalDate.parse(item))) {
                        return true;
                    }
                }
                return false;
            }
            LocalDate left = LocalDate.parse(trimRequired(condition.getValue(), condition));
            if ("BETWEEN".equals(operator)) {
                LocalDate right = LocalDate.parse(trimRequired(condition.getValue2(), condition));
                LocalDate low = left.isAfter(right) ? right : left;
                LocalDate high = left.isAfter(right) ? left : right;
                return !actual.isBefore(low) && !actual.isAfter(high);
            }
            return switch (operator) {
                case ">=" -> !actual.isBefore(left);
                case "<=" -> !actual.isAfter(left);
                case ">" -> actual.isAfter(left);
                case "<" -> actual.isBefore(left);
                case "=" -> actual.isEqual(left);
                default -> {
                    log.debug("定价规则日期运算符未知，按不匹配处理: operator={}", operator);
                    yield false;
                }
            };
        } catch (DateTimeParseException e) {
            log.debug("定价规则日期不可解析，按不匹配处理: op={}, value={}", operator, condition.getValue());
            return false;
        }
    }

    // ── 工具 ──

    private static String[] splitList(String value) {
        String v = trimToNull(value);
        if (v == null) {
            return new String[0];
        }
        String[] parts = v.split(",");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].trim();
        }
        return parts;
    }

    private static String trimRequired(String value, PricingRuleCondition condition) {
        String v = trimToNull(value);
        if (v == null) {
            throw new IllegalArgumentException("条件值缺失: ruleId=" + condition.getRuleId());
        }
        return v;
    }

    private static boolean equalsId(Long actual, String expected) {
        return actual != null && expected.equals(String.valueOf(actual));
    }

    private static boolean equalsText(String actual, String expected) {
        return actual != null && actual.trim().equals(expected);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }
}
