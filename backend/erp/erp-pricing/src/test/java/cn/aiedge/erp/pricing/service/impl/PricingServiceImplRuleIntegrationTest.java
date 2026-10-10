package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleContextFactory;
import cn.aiedge.erp.pricing.engine.PricingRuleEngine;
import cn.aiedge.erp.pricing.engine.PricingRuleHit;
import cn.aiedge.erp.pricing.entity.PriceMemory;
import cn.aiedge.erp.pricing.mapper.PriceMemoryMapper;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.service.ProductPriceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 规则引擎接入唯一取价入口的行为（B-1）：命中优先、未命中回落、空规则零影响、
 * 高优先级来源短路、引擎异常韧性。
 */
@ExtendWith(MockitoExtension.class)
class PricingServiceImplRuleIntegrationTest {

    @Mock
    private PriceMemoryMapper priceMemoryMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private ProductPriceService productPriceService;
    @Mock
    private PricingRuleEngine pricingRuleEngine;
    @Mock
    private PricingRuleContextFactory pricingRuleContextFactory;

    private PricingServiceImpl service;

    @BeforeEach
    void setUp() {
        PricingRuleProperties enabled = new PricingRuleProperties(true, "LOWEST", 0.0);
        service = new PricingServiceImpl(priceMemoryMapper, productMapper, productPriceService,
                pricingRuleEngine, pricingRuleContextFactory, enabled);
    }

    private Product product() {
        return new Product().setId(1L).setStandardPrice(new BigDecimal("200.00"));
    }

    private PricingRuleContext context() {
        return new PricingRuleContext(1L, "SALE", 1L, 7L, null, null, null, null, null, null,
                BigDecimal.ONE, new BigDecimal("200.00"), LocalDate.of(2026, 1, 1));
    }

    private PricingRuleHit hit(String price) {
        return new PricingRuleHit(5L, "R5", "规则五", "FIXED_PRICE",
                new BigDecimal(price), new BigDecimal(price));
    }

    @Test
    @DisplayName("规则命中：权威价取规则价，来源 PRICING_RULE")
    void shouldUseRulePriceWhenHit() {
        when(pricingRuleEngine.hasRules(any(), eq("SALE"))).thenReturn(true);
        when(productMapper.selectById(1L)).thenReturn(product());
        when(pricingRuleContextFactory.build(any(), any(), any(), any(), any(), any(), any())).thenReturn(context());
        when(pricingRuleEngine.evaluate(any(), any(), any())).thenReturn(Optional.of(hit("150")));

        PricingResult result = service.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("150.00");
        assertThat(result.source()).isEqualTo("PRICING_RULE");
        assertThat(result.sourceText()).isEqualTo("规则五");
        // 商品档案只查一次（规则段加载后在默认价段复用）
        verify(productMapper, times(1)).selectById(1L);
    }

    @Test
    @DisplayName("规则未命中：回落业务默认价（标准售价）")
    void shouldFallBackToStandardPriceWhenNoRuleHit() {
        when(pricingRuleEngine.hasRules(any(), eq("SALE"))).thenReturn(true);
        when(productMapper.selectById(1L)).thenReturn(product());
        when(pricingRuleContextFactory.build(any(), any(), any(), any(), any(), any(), any())).thenReturn(context());
        when(pricingRuleEngine.evaluate(any(), any(), any())).thenReturn(Optional.empty());

        PricingResult result = service.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.price()).isEqualByComparingTo("200.00");
        assertThat(result.source()).isEqualTo("STANDARD_PRICE");
    }

    @Test
    @DisplayName("规则表为空：对现价零影响（不装配上下文、不调用求值）")
    void shouldBeZeroImpactWhenNoRules() {
        when(pricingRuleEngine.hasRules(any(), eq("SALE"))).thenReturn(false);
        when(productMapper.selectById(1L)).thenReturn(product());

        PricingResult result = service.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.price()).isEqualByComparingTo("200.00");
        assertThat(result.source()).isEqualTo("STANDARD_PRICE");
        verifyNoInteractions(pricingRuleContextFactory);
        verify(pricingRuleEngine, never()).evaluate(any(), any(), any());
    }

    @Test
    @DisplayName("价格记忆优先于规则：命中最近交易价时引擎完全不参与")
    void shouldPreferPriceMemoryOverRuleEngine() {
        PriceMemory memory = new PriceMemory();
        memory.setUnitPrice(new BigDecimal("66.60"));
        when(priceMemoryMapper.selectLatest(1L, 7L, "SALE")).thenReturn(memory);

        PricingResult result = service.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.price()).isEqualByComparingTo("66.60");
        assertThat(result.source()).isEqualTo("PRICE_MEMORY");
        verifyNoInteractions(pricingRuleEngine, pricingRuleContextFactory);
    }

    @Test
    @DisplayName("引擎异常：吞掉异常并回落默认价，不影响取价")
    void shouldFallBackWhenEngineFails() {
        when(pricingRuleEngine.hasRules(any(), eq("SALE"))).thenReturn(true);
        when(productMapper.selectById(1L)).thenReturn(product());
        when(pricingRuleContextFactory.build(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("模拟规则引擎故障"));

        PricingResult result = service.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("200.00");
        assertThat(result.source()).isEqualTo("STANDARD_PRICE");
    }
}
