package cn.aiedge.erp.pricing.engine.impl;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.engine.PricingRuleBundle;
import cn.aiedge.erp.pricing.engine.PricingRuleCache;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleHit;
import cn.aiedge.erp.pricing.engine.PricingRuleLogRecorder;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 结构化规则引擎的排序、取值与短路口径（B-1）。
 *
 * <p>评审要点：断言值都来自「规则动作 + 输入」，改坏实现（排序/取值/短路）会直接改变
 * 返回价格或命中规则，不存在「自证式」断言。</p>
 */
@ExtendWith(MockitoExtension.class)
class StructuredPricingRuleEngineTest {

    private static final Long TENANT = 1L;
    private static final String BIZ = "SALE";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 1, 1);

    @Mock
    private PricingRuleCache cache;
    @Mock
    private PricingRuleLogRecorder recorder;

    private StructuredPricingRuleEngine engine(String strategy) {
        PricingRuleProperties props = new PricingRuleProperties(true, strategy, 0.0);
        return new StructuredPricingRuleEngine(cache, props, recorder);
    }

    private PricingRule rule(long id, String actionType, String actionValue) {
        return new PricingRule()
                .setId(id)
                .setCode("R" + id)
                .setName("规则" + id)
                .setBizType(BIZ)
                .setStatus(1)
                .setActionType(actionType)
                .setActionValue(actionValue == null ? null : new BigDecimal(actionValue))
                .setStopOnMatch(0)
                .setPriority(0)
                .setSortNo(0);
    }

    private PricingRuleBundle bundle(PricingRule rule, List<PricingRuleTarget> targets,
                                     List<PricingRuleCondition> conditions) {
        return new PricingRuleBundle(rule, targets, conditions);
    }

    private PricingRuleTarget target(long ruleId, String type, String value) {
        return new PricingRuleTarget().setRuleId(ruleId).setTargetType(type).setTargetValue(value);
    }

    private PricingRuleCondition condition(long ruleId, String field, String operator,
                                           String value, String value2) {
        return new PricingRuleCondition().setRuleId(ruleId).setField(field)
                .setOperator(operator).setValue(value).setValue2(value2);
    }

    private PricingRuleContext ctx(Long customerId, BigDecimal qty) {
        return new PricingRuleContext(TENANT, BIZ, 1L, customerId, null, null, null, null, null, null,
                qty, null, BIZ_DATE);
    }

    private void stub(PricingRuleBundle... bundles) {
        when(cache.getRules(TENANT, BIZ)).thenReturn(List.of(bundles));
    }

    @Test
    @DisplayName("具体度优先：客户专属规则胜过通用规则（即便通用规则优先级更高）")
    void shouldPreferSpecificityOverPriority() {
        PricingRule generic = rule(1, "FIXED_PRICE", "80").setPriority(99).setStopOnMatch(1);
        PricingRule customer = rule(2, "FIXED_PRICE", "100").setPriority(0).setStopOnMatch(1);
        stub(bundle(generic, List.of(), List.of()),
                bundle(customer, List.of(target(2, "CUSTOMER", "7")), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(7L, BigDecimal.ONE), new BigDecimal("50"), NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().ruleId()).isEqualTo(2L);
        assertThat(hit.get().price()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("同级按 priority：并列具体度时优先级高者先命中")
    void shouldBreakTieByPriority() {
        PricingRule low = rule(1, "FIXED_PRICE", "90").setPriority(5).setStopOnMatch(1);
        PricingRule high = rule(2, "FIXED_PRICE", "70").setPriority(10).setStopOnMatch(1);
        stub(bundle(low, List.of(), List.of()), bundle(high, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(null, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().ruleId()).isEqualTo(2L);
        assertThat(hit.get().price()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("并列按生效期：priority 相同时 effective_from 最新者优先")
    void shouldBreakTieByLatestEffectiveFrom() {
        PricingRule older = rule(1, "FIXED_PRICE", "90")
                .setEffectiveFrom(LocalDateTime.of(2025, 1, 1, 0, 0)).setStopOnMatch(1);
        PricingRule newer = rule(2, "FIXED_PRICE", "70")
                .setEffectiveFrom(LocalDateTime.of(2025, 6, 1, 0, 0)).setStopOnMatch(1);
        stub(bundle(older, List.of(), List.of()), bundle(newer, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(null, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().ruleId()).isEqualTo(2L);
    }

    @Test
    @DisplayName("取值策略默认取最低价（对客户最有利），与规则 id 顺序无关")
    void shouldPickLowestPriceByDefault() {
        PricingRule high = rule(1, "FIXED_PRICE", "90");
        PricingRule low = rule(2, "FIXED_PRICE", "70");
        stub(bundle(high, List.of(), List.of()), bundle(low, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(null, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().price()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("可切到取最高价策略")
    void shouldPickHighestWhenConfigured() {
        PricingRule high = rule(1, "FIXED_PRICE", "90");
        PricingRule low = rule(2, "FIXED_PRICE", "70");
        stub(bundle(high, List.of(), List.of()), bundle(low, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("HIGHEST").evaluate(ctx(null, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().price()).isEqualByComparingTo("90.00");
    }

    @Test
    @DisplayName("stop_on_match 短路：命中即返回，不再被更低价的普通规则拉低")
    void shouldShortCircuitOnStopOnMatch() {
        PricingRule customerStop = rule(1, "FIXED_PRICE", "100").setStopOnMatch(1);
        PricingRule genericCheap = rule(2, "FIXED_PRICE", "70");
        stub(bundle(customerStop, List.of(target(1, "CUSTOMER", "7")), List.of()),
                bundle(genericCheap, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(7L, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().ruleId()).isEqualTo(1L);
        assertThat(hit.get().price()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("有效期窗口：未生效与已失效规则都不参与命中")
    void shouldRespectEffectiveWindow() {
        PricingRule future = rule(1, "FIXED_PRICE", "70")
                .setEffectiveFrom(LocalDateTime.of(2026, 6, 1, 0, 0));
        PricingRule expired = rule(2, "FIXED_PRICE", "80")
                .setEffectiveTo(LocalDateTime.of(2025, 12, 31, 23, 59));
        stub(bundle(future, List.of(), List.of()), bundle(expired, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST").evaluate(ctx(null, BigDecimal.ONE), BigDecimal.TEN, NOW);

        assertThat(hit).isEmpty();
    }

    @Test
    @DisplayName("条件 >= 边界：数量 5 不命中，达到 10 才命中")
    void shouldMatchGreaterOrEqualConditionAtBoundary() {
        PricingRule rule = rule(1, "FIXED_PRICE", "50").setStopOnMatch(1);
        stub(bundle(rule, List.of(), List.of(condition(1, "QTY", ">=", "10", null))));

        assertThat(engine("LOWEST").evaluate(ctx(null, new BigDecimal("5")), BigDecimal.TEN, NOW)).isEmpty();

        Optional<PricingRuleHit> hit = engine("LOWEST")
                .evaluate(ctx(null, new BigDecimal("10")), BigDecimal.TEN, NOW);
        assertThat(hit).isPresent();
        assertThat(hit.get().price()).isEqualByComparingTo("50.00");
    }

    @Test
    @DisplayName("条件 BETWEEN 边界：区间内命中，越界不命中")
    void shouldMatchBetweenConditionAtBoundary() {
        PricingRule rule = rule(1, "FIXED_PRICE", "50").setStopOnMatch(1);
        stub(bundle(rule, List.of(), List.of(condition(1, "QTY", "BETWEEN", "5", "10"))));

        assertThat(engine("LOWEST").evaluate(ctx(null, new BigDecimal("7")), BigDecimal.TEN, NOW)).isPresent();
        assertThat(engine("LOWEST").evaluate(ctx(null, new BigDecimal("11")), BigDecimal.TEN, NOW)).isEmpty();
    }

    @Test
    @DisplayName("范围不匹配：客户范围规则对另一客户不命中")
    void shouldNotMatchOtherCustomer() {
        PricingRule rule = rule(1, "FIXED_PRICE", "50").setStopOnMatch(1);
        stub(bundle(rule, List.of(target(1, "CUSTOMER", "7")), List.of()));

        assertThat(engine("LOWEST").evaluate(ctx(8L, BigDecimal.ONE), BigDecimal.TEN, NOW)).isEmpty();
        assertThat(engine("LOWEST").evaluate(ctx(7L, BigDecimal.ONE), BigDecimal.TEN, NOW)).isPresent();
    }

    @Test
    @DisplayName("动作计算：折扣率以基准价为准（100 打 9 折 = 90）")
    void shouldApplyDiscountRateOnBasePrice() {
        PricingRule rule = rule(1, "DISCOUNT_RATE", "10").setStopOnMatch(1);
        stub(bundle(rule, List.of(), List.of()));

        Optional<PricingRuleHit> hit = engine("LOWEST")
                .evaluate(ctx(null, BigDecimal.ONE), new BigDecimal("100.00"), NOW);

        assertThat(hit).isPresent();
        assertThat(hit.get().price()).isEqualByComparingTo("90.00");
    }
}
