package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 结构化条件/范围的匹配边界（B-1）。直接断言布尔结果，改坏运算符边界即红。
 */
class PricingRuleMatcherTest {

    private PricingRuleContext ctx(BigDecimal qty, BigDecimal amount, LocalDate date) {
        return new PricingRuleContext(1L, "SALE", 1L, 7L, "金卡", "G1", 3L, "品牌A", "CH1", "华东",
                qty, amount, date);
    }

    private PricingRuleCondition cond(String field, String op, String value, String value2) {
        return new PricingRuleCondition().setRuleId(1L).setField(field).setOperator(op)
                .setValue(value).setValue2(value2);
    }

    @Test
    @DisplayName("数值运算符边界：>= / <= / > / < / = 各自在端点的取舍")
    void shouldRespectNumericOperatorBoundaries() {
        PricingRuleContext at10 = ctx(new BigDecimal("10"), null, LocalDate.of(2026, 1, 1));

        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", ">=", "10", null)), at10)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", ">", "10", null)), at10)).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", "<=", "10", null)), at10)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", "<", "10", null)), at10)).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", "=", "10", null)), at10)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", "=", "10.0", null)), at10)).isTrue();
    }

    @Test
    @DisplayName("BETWEEN 含端点，且上下界写反也按区间处理")
    void shouldRespectBetweenInclusive() {
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "BETWEEN", "5", "10")), ctx(new BigDecimal("5"), null, null))).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "BETWEEN", "5", "10")), ctx(new BigDecimal("10"), null, null))).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "BETWEEN", "5", "10")), ctx(new BigDecimal("10.01"), null, null))).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "BETWEEN", "10", "5")), ctx(new BigDecimal("7"), null, null))).isTrue();
    }

    @Test
    @DisplayName("IN 逗号列表命中")
    void shouldMatchInList() {
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "IN", "1,3,5", null)), ctx(new BigDecimal("3"), null, null))).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "IN", "1,3,5", null)), ctx(new BigDecimal("4"), null, null))).isFalse();
    }

    @Test
    @DisplayName("DATE 与 WEEKDAY 条件：2026-01-01 为周四（4）")
    void shouldMatchDateAndWeekday() {
        PricingRuleContext c = ctx(null, null, LocalDate.of(2026, 1, 1));
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("DATE", "BETWEEN", "2026-01-01", "2026-01-31")), c)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("DATE", "=", "2026-01-01", null)), c)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("WEEKDAY", "=", "4", null)), c)).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("WEEKDAY", "=", "5", null)), c)).isFalse();
    }

    @Test
    @DisplayName("上下文缺失 / 运算符未知 / 值不可解析：一律按不匹配（fail-closed）")
    void shouldFailClosedOnUnresolvable() {
        PricingRuleContext nullQty = ctx(null, null, null);
        assertThat(PricingRuleMatcher.conditionsMatch(List.of(cond("QTY", ">=", "1", null)), nullQty)).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", "LIKE", "1", null)), ctx(BigDecimal.ONE, null, null))).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("QTY", ">=", "abc", null)), ctx(BigDecimal.ONE, null, null))).isFalse();
        assertThat(PricingRuleMatcher.conditionsMatch(
                List.of(cond("UNKNOWN", "=", "1", null)), ctx(BigDecimal.ONE, null, null))).isFalse();
    }

    @Test
    @DisplayName("多条件为 AND 语义")
    void shouldRequireAllConditions() {
        List<PricingRuleCondition> both = List.of(cond("QTY", ">=", "5", null), cond("AMOUNT", ">=", "100", null));
        assertThat(PricingRuleMatcher.conditionsMatch(both, ctx(new BigDecimal("6"), new BigDecimal("120"), null))).isTrue();
        assertThat(PricingRuleMatcher.conditionsMatch(both, ctx(new BigDecimal("6"), new BigDecimal("80"), null))).isFalse();
    }

    @Test
    @DisplayName("范围匹配：无目标=通用；多目标 OR；未知类型不匹配")
    void shouldMatchTargets() {
        PricingRuleContext c = ctx(BigDecimal.ONE, null, null);
        assertThat(PricingRuleMatcher.targetsMatch(List.of(), c)).isTrue();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("CUSTOMER_GROUP").setTargetValue("G1")), c)).isTrue();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("BRAND").setTargetValue("品牌A")), c)).isTrue();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("REGION").setTargetValue("华东")), c)).isTrue();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("PRODUCT_CATEGORY").setTargetValue("3")), c)).isTrue();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("CUSTOMER_GRADE").setTargetValue("银卡")), c)).isFalse();
        assertThat(PricingRuleMatcher.targetsMatch(List.of(
                new PricingRuleTarget().setTargetType("UNKNOWN").setTargetValue("x")), c)).isFalse();
    }
}
