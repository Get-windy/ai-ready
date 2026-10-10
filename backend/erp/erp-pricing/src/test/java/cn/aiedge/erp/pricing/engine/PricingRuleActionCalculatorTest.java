package cn.aiedge.erp.pricing.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 动作计算与「基准价」口径（B-1）。基准价 = 业务默认商品价，相对动作都作用在它上面。
 */
class PricingRuleActionCalculatorTest {

    private BigDecimal apply(String type, String value, String base) {
        return PricingRuleActionCalculator.apply(type,
                value == null ? null : new BigDecimal(value),
                base == null ? null : new BigDecimal(base));
    }

    @Test
    @DisplayName("FIXED_PRICE 直接用动作值，不依赖基准价")
    void shouldApplyFixedPrice() {
        assertThat(apply("FIXED_PRICE", "88", null)).isEqualByComparingTo("88.00");
        assertThat(apply("FIXED_PRICE", "0", "100")).isNull();
        assertThat(apply("FIXED_PRICE", null, "100")).isNull();
    }

    @Test
    @DisplayName("DISCOUNT_RATE 按基准价打折；100% 或越界视为不可算")
    void shouldApplyDiscountRate() {
        assertThat(apply("DISCOUNT_RATE", "10", "100")).isEqualByComparingTo("90.00");
        assertThat(apply("DISCOUNT_RATE", "100", "100")).isNull();
        assertThat(apply("DISCOUNT_RATE", "120", "100")).isNull();
        assertThat(apply("DISCOUNT_RATE", "10", null)).isNull();
    }

    @Test
    @DisplayName("DISCOUNT_AMOUNT 直减，减到非正视为不可算")
    void shouldApplyDiscountAmount() {
        assertThat(apply("DISCOUNT_AMOUNT", "30", "100")).isEqualByComparingTo("70.00");
        assertThat(apply("DISCOUNT_AMOUNT", "100", "100")).isNull();
        assertThat(apply("DISCOUNT_AMOUNT", "150", "100")).isNull();
    }

    @Test
    @DisplayName("MARKUP 按基准价加价")
    void shouldApplyMarkup() {
        assertThat(apply("MARKUP", "10", "100")).isEqualByComparingTo("110.00");
        assertThat(apply("MARKUP", null, "100")).isNull();
    }

    @Test
    @DisplayName("ROUND 四舍五入到步长倍数，缺省步长 1")
    void shouldApplyRound() {
        assertThat(apply("ROUND", "0.5", "99.30")).isEqualByComparingTo("99.50");
        assertThat(apply("ROUND", null, "99.30")).isEqualByComparingTo("99.00");
        assertThat(apply("ROUND", "0", "99.30")).isNull();
    }

    @Test
    @DisplayName("未知动作返回 null，由引擎跳过该规则")
    void shouldReturnNullForUnknownAction() {
        assertThat(apply("EXPRESSION", "1", "100")).isNull();
        assertThat(PricingRuleActionCalculator.apply(null, BigDecimal.ONE, BigDecimal.TEN)).isNull();
    }
}
