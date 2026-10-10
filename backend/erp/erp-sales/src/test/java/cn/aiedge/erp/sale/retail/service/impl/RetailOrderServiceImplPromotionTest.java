package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.retail.dto.RetailDiscountDetail;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionContext;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionResult;
import cn.aiedge.erp.sale.retail.entity.RetailOrder;
import cn.aiedge.erp.sale.retail.entity.RetailOrderItem;
import cn.aiedge.erp.sale.retail.entity.RetailOrderPromoDetail;
import cn.aiedge.erp.sale.retail.mapper.RetailOrderItemMapper;
import cn.aiedge.erp.sale.retail.mapper.RetailOrderMapper;
import cn.aiedge.erp.sale.retail.mapper.RetailOrderPromoDetailMapper;
import cn.aiedge.erp.sale.retail.service.RetailPromotionService;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * D2：零售单落库时，优惠金额必须**以服务端 RetailPromotionService 的结果为准**，
 * 前端传来的 directDiscount/couponDiscount/promoDiscount 只当意向，不一致时被覆盖并留快照。
 */
@ExtendWith(MockitoExtension.class)
class RetailOrderServiceImplPromotionTest {

    @Mock
    private RetailOrderMapper baseMapper;
    @Mock
    private RetailOrderItemMapper retailOrderItemMapper;
    @Mock
    private RetailOrderPromoDetailMapper retailOrderPromoDetailMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private BizNumberGeneratorService bizNumberGeneratorService;
    @Mock
    private PricingService pricingService;
    @Mock
    private RetailPromotionService retailPromotionService;

    @InjectMocks
    private RetailOrderServiceImpl retailOrderService;

    @BeforeEach
    void injectBaseMapper() throws Exception {
        Class<?> type = retailOrderService.getClass();
        while (type != null) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField("baseMapper");
                field.setAccessible(true);
                field.set(retailOrderService, baseMapper);
                return;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        throw new IllegalStateException("未找到 baseMapper 字段");
    }

    @Test
    @DisplayName("优惠服务端为准：前端传 999/888/777，服务端算出 20/10/5 → 落库以服务端为准")
    void serverDiscountShouldOverrideFrontendAmounts() {
        RetailOrder order = new RetailOrder();
        order.setStatus(0);
        order.setPromoDiscount(new BigDecimal("999.00"));   // 前端瞎传的促销优惠
        order.setCouponDiscount(new BigDecimal("888.00"));  // 前端瞎传的券抵扣
        order.setDirectDiscount(new BigDecimal("777.00"));  // 前端瞎传的手动折扣
        order.setPayableAmount(new BigDecimal("1.00"));     // 前端瞎传的应收

        RetailOrderItem item = new RetailOrderItem();
        item.setProductId(10L);
        item.setQuantity(new BigDecimal("10"));
        item.setUnitPrice(new BigDecimal("999.00"));        // 前端瞎传的单价
        List<RetailOrderItem> items = List.of(item);

        when(bizNumberGeneratorService.nextNumber("LSD")).thenReturn("LS-D2-PROMO");
        when(pricingService.resolve(eq(10L), isNull(), eq("RETAIL"), any(), any()))
                .thenReturn(new PricingResult(10L, null, "RETAIL", new BigDecimal("10.00"),
                        "RETAIL_PRICE", "商品零售价", true, List.of()));
        when(retailPromotionService.apply(any())).thenReturn(serverResult());
        when(baseMapper.insert(any(RetailOrder.class))).thenReturn(1);
        when(retailOrderItemMapper.insert(any(RetailOrderItem.class))).thenReturn(1);
        when(retailOrderPromoDetailMapper.delete(any())).thenReturn(0);
        when(retailOrderPromoDetailMapper.insert(any(RetailOrderPromoDetail.class))).thenReturn(1);

        retailOrderService.saveWithItems(order, items);

        // 商品总额由服务端权威价重算：10 × 10 = 100
        assertThat(order.getAmount()).isEqualByComparingTo("100.00");
        // 三类优惠一律以服务端结果覆盖前端
        assertThat(order.getPromoDiscount()).isEqualByComparingTo("20.00");
        assertThat(order.getCouponDiscount()).isEqualByComparingTo("10.00");
        assertThat(order.getDirectDiscount()).isEqualByComparingTo("5.00");
        // 应收 = 100 − 35 = 65（不是前端传的 1）
        assertThat(order.getPayableAmount()).isEqualByComparingTo("65.00");
        // 前端金额只是「意向」被原样带进上下文，并未当作结果
        ArgumentCaptor<RetailPromotionContext> captor = ArgumentCaptor.forClass(RetailPromotionContext.class);
        verify(retailPromotionService).apply(captor.capture());
        assertThat(captor.getValue().getDirectDiscountIntent()).isEqualByComparingTo("777.00");
        // 优惠快照按服务端明细落库（2 条）
        verify(retailOrderPromoDetailMapper, times(2)).insert(any(RetailOrderPromoDetail.class));
    }

    @Test
    @DisplayName("优惠合计超过商品金额 → 拒绝落单（不静默截断）")
    void totalDiscountOverAmountShouldBeRejected() {
        RetailOrder order = new RetailOrder();
        order.setStatus(0);

        RetailOrderItem item = new RetailOrderItem();
        item.setProductId(10L);
        item.setQuantity(BigDecimal.ONE);
        List<RetailOrderItem> items = List.of(item);

        RetailPromotionResult bad = new RetailPromotionResult();
        bad.setPromoDiscount(new BigDecimal("150.00"));

        when(bizNumberGeneratorService.nextNumber("LSD")).thenReturn("LS-D2-OVER");
        when(pricingService.resolve(eq(10L), isNull(), eq("RETAIL"), any(), any()))
                .thenReturn(new PricingResult(10L, null, "RETAIL", new BigDecimal("100.00"),
                        "RETAIL_PRICE", "商品零售价", true, List.of()));
        when(retailPromotionService.apply(any())).thenReturn(bad);

        assertThatThrownBy(() -> retailOrderService.saveWithItems(order, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("超过商品金额");
    }

    private RetailPromotionResult serverResult() {
        RetailPromotionResult r = new RetailPromotionResult();
        r.setPromoDiscount(new BigDecimal("20.00"));
        r.setCouponDiscount(new BigDecimal("10.00"));
        r.setDirectDiscount(new BigDecimal("5.00"));
        r.getDetails().add(new RetailDiscountDetail()
                .setRuleType("PROMOTION").setRuleId(1L).setRuleName("满100减20")
                .setPromoMode("满减").setScopeType("ORDER").setLineNo(1).setProductId(10L)
                .setAmount(new BigDecimal("20.00")).setSourceText("满减命中"));
        r.getDetails().add(new RetailDiscountDetail()
                .setRuleType("COUPON").setRuleId(9L).setRuleName("CPN-9")
                .setPromoMode("优惠券").setScopeType("ORDER").setLineNo(1).setProductId(10L)
                .setAmount(new BigDecimal("10.00")).setCouponId(9L).setCouponCode("CPN-9").setSourceText("优惠券核销"));
        return r;
    }
}
