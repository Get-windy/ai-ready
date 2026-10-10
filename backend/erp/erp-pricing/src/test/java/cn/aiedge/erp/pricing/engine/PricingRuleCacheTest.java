package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.engine.impl.StructuredPricingRuleEngine;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.mapper.PricingRuleConditionMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleTargetMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规则缓存的分片、命中与失效重建（B-1）。
 *
 * <p>「改完规则后取价立即变化」由 {@link #shouldApplyNewPriceImmediatelyAfterEvict()} 直接证明：
 * 改 DB 内容 + 失效缓存后，同一引擎的下一次求值必须给出新价。</p>
 */
@ExtendWith(MockitoExtension.class)
class PricingRuleCacheTest {

    private static final Long TENANT = 1L;
    private static final String BIZ = "SALE";

    @Mock
    private PricingRuleMapper ruleMapper;
    @Mock
    private PricingRuleTargetMapper targetMapper;
    @Mock
    private PricingRuleConditionMapper conditionMapper;
    @Mock
    private PricingRuleLogRecorder recorder;

    private PricingRuleCache cache;
    private StructuredPricingRuleEngine engine;

    @BeforeEach
    void setUp() {
        cache = new PricingRuleCache(ruleMapper, targetMapper, conditionMapper);
        engine = new StructuredPricingRuleEngine(cache,
                new PricingRuleProperties(true, "LOWEST", 0.0), recorder);
    }

    private PricingRule rule(long id, String price) {
        return new PricingRule().setId(id).setCode("R" + id).setName("规则" + id)
                .setBizType(BIZ).setStatus(1).setActionType("FIXED_PRICE")
                .setActionValue(new BigDecimal(price)).setStopOnMatch(1).setPriority(0).setSortNo(0);
    }

    private PricingRuleContext ctx() {
        return new PricingRuleContext(TENANT, BIZ, 1L, null, null, null, null, null, null, null,
                BigDecimal.ONE, null, LocalDate.of(2026, 1, 1));
    }

    @Test
    @DisplayName("同一分片二次读取命中缓存，不再查库")
    void shouldCacheWithinShard() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "70")));

        cache.getRules(TENANT, BIZ);
        cache.getRules(TENANT, BIZ);

        verify(ruleMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("不同业务类型分片互不串用")
    void shouldShardByBizType() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "70")));

        cache.getRules(TENANT, "SALE");
        cache.getRules(TENANT, "RETAIL");

        verify(ruleMapper, times(2)).selectList(any());
    }

    @Test
    @DisplayName("失效后重新加载（缓存击穿而非 TTL）")
    void shouldReloadAfterEvict() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "70")));

        cache.getRules(TENANT, BIZ);
        cache.evict(TENANT, BIZ);
        cache.getRules(TENANT, BIZ);

        verify(ruleMapper, times(2)).selectList(any());
    }

    @Test
    @DisplayName("改完规则后取价立即变化：失效 + 重载得到新价")
    void shouldApplyNewPriceImmediatelyAfterEvict() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "70")));
        java.util.Optional<PricingRuleHit> before =
                engine.evaluate(ctx(), BigDecimal.TEN, LocalDateTime.of(2026, 1, 1, 12, 0));
        assertThat(before).isPresent();
        assertThat(before.get().price()).isEqualByComparingTo("70.00");

        // 模拟运营改规则：DB 内容变为 60，并显式失效
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "60")));
        cache.evict(TENANT, BIZ);

        java.util.Optional<PricingRuleHit> after =
                engine.evaluate(ctx(), BigDecimal.TEN, LocalDateTime.of(2026, 1, 1, 12, 0));
        assertThat(after).isPresent();
        assertThat(after.get().price()).isEqualByComparingTo("60.00");
    }

    @Test
    @DisplayName("hasRules：空规则表返回 false（取价链路据此零影响回落）")
    void shouldReportNoRulesWhenEmpty() {
        when(ruleMapper.selectList(any())).thenReturn(List.of());

        assertThat(cache.hasRules(TENANT, BIZ)).isFalse();
        verify(ruleMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("evictAll 清空全部分片")
    void shouldClearAllShards() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule(1, "70")));

        cache.getRules(TENANT, BIZ);
        cache.getRules(TENANT, "RETAIL");
        cache.evictAll();
        cache.getRules(TENANT, BIZ);

        verify(ruleMapper, times(3)).selectList(any());
    }
}
