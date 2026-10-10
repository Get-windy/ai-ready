package cn.aiedge.erp.pricing.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 结构化规则动作计算（B-1）。
 *
 * <p><b>基准价（basePrice）的定义</b>：本业务类型的「业务默认商品价」，与取价链路第 3 段
 * 同口径 —— SALE=标准售价({@code standard_price})、RETAIL=零售价({@code retail_price})、
 * PURCHASE=预设进价({@code purchase_price})。相对型动作（折扣率/直减/加价/取整）都作用在
 * 这个基准价上，而不是作用在「价格记忆」或「客户指定价」上；FIXED_PRICE 直接给价、不使用基准价。</p>
 *
 * <p>无法计算 / 结果非正时返回 {@code null}，由引擎跳过该规则（不做 0 元或负价）。</p>
 */
public final class PricingRuleActionCalculator {

    /** 折扣率/加价率的百分数上限（100%），超过视为配置错误。 */
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private PricingRuleActionCalculator() {
    }

    /**
     * 按动作计算单价。
     *
     * @param actionType  FIXED_PRICE / DISCOUNT_RATE / DISCOUNT_AMOUNT / MARKUP / ROUND
     * @param actionValue 动作参数（百分数 / 金额 / 取整步长）
     * @param basePrice   基准价（业务默认商品价），可为 null
     * @return scale=2 的单价；不可计算时 null
     */
    public static BigDecimal apply(String actionType, BigDecimal actionValue, BigDecimal basePrice) {
        if (actionType == null) {
            return null;
        }
        BigDecimal result = switch (actionType) {
            case "FIXED_PRICE" -> {
                if (actionValue == null || actionValue.compareTo(BigDecimal.ZERO) <= 0) {
                    yield null;
                }
                yield actionValue;
            }
            case "DISCOUNT_RATE" -> {
                if (basePrice == null || actionValue == null
                        || actionValue.compareTo(BigDecimal.ZERO) < 0
                        || actionValue.compareTo(HUNDRED) > 0) {
                    yield null;
                }
                BigDecimal factor = BigDecimal.ONE.subtract(actionValue.divide(HUNDRED, 6, RoundingMode.HALF_UP));
                yield basePrice.multiply(factor);
            }
            case "DISCOUNT_AMOUNT" -> {
                if (basePrice == null || actionValue == null || actionValue.compareTo(BigDecimal.ZERO) < 0) {
                    yield null;
                }
                BigDecimal value = basePrice.subtract(actionValue);
                yield value.compareTo(BigDecimal.ZERO) > 0 ? value : null;
            }
            case "MARKUP" -> {
                if (basePrice == null || actionValue == null || actionValue.compareTo(BigDecimal.ZERO) < 0) {
                    yield null;
                }
                BigDecimal factor = BigDecimal.ONE.add(actionValue.divide(HUNDRED, 6, RoundingMode.HALF_UP));
                yield basePrice.multiply(factor);
            }
            case "ROUND" -> {
                if (basePrice == null) {
                    yield null;
                }
                BigDecimal step = actionValue;
                if (step == null) {
                    step = BigDecimal.ONE;
                }
                if (step.compareTo(BigDecimal.ZERO) <= 0) {
                    yield null;
                }
                yield basePrice.divide(step, 0, RoundingMode.HALF_UP).multiply(step);
            }
            default -> null;
        };
        if (result == null || result.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return result.setScale(2, RoundingMode.HALF_UP);
    }
}
