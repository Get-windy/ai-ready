package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.engine.PricingRuleContextFactory;
import cn.aiedge.erp.pricing.engine.PricingRuleEngine;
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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 审计 D1：服务端唯一取价入口的优先级与兜底行为。
 * 纯 Mockito 单测，不加载 Spring 上下文。
 *
 * <p>本类固定用「规则引擎关闭」的配置，断言引入 B-1 后的原有链路逐字未变；
 * 引擎开启的行为另见 {@code PricingServiceImplRuleIntegrationTest}。</p>
 */
@ExtendWith(MockitoExtension.class)
class PricingServiceImplTest {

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

    private PricingServiceImpl pricingService;

    @BeforeEach
    void setUp() {
        // 规则引擎关闭：验证原四段链路行为、且引擎不被触碰
        PricingRuleProperties disabled = new PricingRuleProperties(false, "LOWEST", 0.0);
        pricingService = new PricingServiceImpl(priceMemoryMapper, productMapper, productPriceService,
                pricingRuleEngine, pricingRuleContextFactory, disabled);
    }

    private Map<String, Object> ruleHit(String price, String source, String sourceText) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("price", new BigDecimal(price));
        hit.put("source", source);
        hit.put("sourceText", sourceText);
        return hit;
    }

    @Test
    @DisplayName("命中客户指定价时，权威价取规则价而不是商品档案价")
    void shouldUseCustomerRulePrice() {
        when(productPriceService.resolvePrice(any(), eq(1L), any(), any()))
                .thenReturn(ruleHit("88.00", "CUSTOMER", "客户指定价"));

        PricingResult result = pricingService.resolve(1L, 7L, "SALE", BigDecimal.TEN, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("88.00");
        assertThat(result.source()).isEqualTo("CUSTOMER");
    }

    @Test
    @DisplayName("规则侧只返回商品单位价兜底(PRODUCT)时不采信，回落业务默认价(标准售价)")
    void shouldFallbackToStandardPriceWhenRuleOnlyProductFallback() {
        when(productPriceService.resolvePrice(any(), eq(1L), any(), any()))
                .thenReturn(ruleHit("6.00", "PRODUCT", "商品零售价"));
        when(productMapper.selectById(1L)).thenReturn(new Product()
                .setId(1L)
                .setStandardPrice(new BigDecimal("290.00"))
                .setCostPrice(new BigDecimal("100.00")));

        PricingResult result = pricingService.resolve(1L, null, "SALE", BigDecimal.ONE, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("290.00");
        assertThat(result.source()).isEqualTo("STANDARD_PRICE");
    }

    @Test
    @DisplayName("零售(RETAIL)口径用商品零售价，不改用单位价")
    void shouldUseRetailPriceForRetailBiz() {
        when(productMapper.selectById(1L)).thenReturn(new Product()
                .setId(1L)
                .setRetailPrice(new BigDecimal("45.50"))
                .setStandardPrice(new BigDecimal("32.80")));

        PricingResult result = pricingService.resolve(1L, null, "RETAIL", BigDecimal.ONE, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("45.50");
        assertThat(result.source()).isEqualTo("RETAIL_PRICE");
    }

    @Test
    @DisplayName("无任何可用价格时不猜价：resolved=false 且 price 为空")
    void shouldReturnUnresolvedWhenNoPriceAvailable() {
        when(productPriceService.resolvePrice(any(), eq(1L), any(), any()))
                .thenThrow(new IllegalArgumentException("未找到商品单位价格行"));
        when(productMapper.selectById(1L)).thenReturn(new Product().setId(1L));

        PricingResult result = pricingService.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.resolved()).isFalse();
        assertThat(result.price()).isNull();
        assertThat(result.source()).isNull();
    }

    @Test
    @DisplayName("优先级最高：最近交易价(PRICE_MEMORY)优先于客户/级别规则价")
    void shouldPreferPriceMemory() {
        cn.aiedge.erp.pricing.entity.PriceMemory memory = new cn.aiedge.erp.pricing.entity.PriceMemory();
        memory.setUnitPrice(new BigDecimal("66.60"));
        when(priceMemoryMapper.selectLatest(1L, 7L, "SALE")).thenReturn(memory);

        PricingResult result = pricingService.resolve(1L, 7L, "SALE", BigDecimal.ONE, null);

        assertThat(result.resolved()).isTrue();
        assertThat(result.price()).isEqualByComparingTo("66.60");
        assertThat(result.source()).isEqualTo("PRICE_MEMORY");
    }

    @Test
    @DisplayName("开关关闭：规则引擎与上下文装配完全不被触碰（逐字回落原链路）")
    void shouldNotTouchEngineWhenDisabled() {
        when(productMapper.selectById(1L)).thenReturn(new Product()
                .setId(1L)
                .setStandardPrice(new BigDecimal("290.00")));

        PricingResult result = pricingService.resolve(1L, null, "SALE", BigDecimal.ONE, null);

        assertThat(result.price()).isEqualByComparingTo("290.00");
        assertThat(result.source()).isEqualTo("STANDARD_PRICE");
        org.mockito.Mockito.verifyNoInteractions(pricingRuleEngine, pricingRuleContextFactory);
    }
}
