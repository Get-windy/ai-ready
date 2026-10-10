package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.retail.entity.RetailOrder;
import cn.aiedge.erp.sale.retail.entity.RetailOrderItem;
import cn.aiedge.erp.sale.retail.mapper.RetailOrderItemMapper;
import cn.aiedge.erp.sale.retail.mapper.RetailOrderMapper;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * 审计 D2：POS（零售单）应付金额必须服务端重算，前端传的单价/应收金额一律不作数。
 */
@ExtendWith(MockitoExtension.class)
class RetailOrderServiceImplPricingTest {

    /** 名称必须与 MyBatis-Plus ServiceImpl 的 baseMapper 字段一致，否则 Mockito 注入不进去 */
    @Mock
    private RetailOrderMapper baseMapper;
    @Mock
    private RetailOrderItemMapper retailOrderItemMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private BizNumberGeneratorService bizNumberGeneratorService;
    @Mock
    private PricingService pricingService;
    /** D2：优惠由服务端 RetailPromotionService 计算；本测试只关心取价，故返回「无优惠」 */
    @Mock
    private cn.aiedge.erp.sale.retail.service.RetailPromotionService retailPromotionService;
    @Mock
    private cn.aiedge.erp.sale.retail.mapper.RetailOrderPromoDetailMapper retailOrderPromoDetailMapper;

    @InjectMocks
    private RetailOrderServiceImpl retailOrderService;

    /**
     * MyBatis-Plus 的 {@code baseMapper} 声明在 ServiceImpl 父类上，Mockito 的 @InjectMocks
     * 注入不到，这里显式反射注入，避免 save() 抛「baseMapper can not be null」。
     */
    @org.junit.jupiter.api.BeforeEach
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

    /** 无优惠意向：服务端优惠结果为空，且快照清理正常返回 */
    @org.junit.jupiter.api.BeforeEach
    void stubNoPromotion() {
        when(retailPromotionService.apply(any()))
                .thenReturn(new cn.aiedge.erp.sale.retail.dto.RetailPromotionResult());
        when(retailOrderPromoDetailMapper.delete(any())).thenReturn(0);
    }

    @Test
    @DisplayName("POS：前端传错单价(999)与应收(1元)，服务端按权威价(5元×3件)重算应付=15元")
    void shouldRecomputePayableFromServerPrice() {
        RetailOrder order = new RetailOrder();
        order.setCustomerId(null);                       // 散客
        order.setStatus(0);
        order.setPayableAmount(new BigDecimal("1.00"));  // 前端错误的应收金额

        RetailOrderItem item = new RetailOrderItem();
        item.setProductId(10L);
        item.setQuantity(new BigDecimal("3"));
        item.setUnitPrice(new BigDecimal("999.00"));     // 前端错误的单价
        List<RetailOrderItem> items = List.of(item);

        when(bizNumberGeneratorService.nextNumber("LSD")).thenReturn("LS-D2-TEST");
        when(pricingService.resolve(eq(10L), isNull(), eq("RETAIL"), any(), any()))
                .thenReturn(new PricingResult(10L, null, "RETAIL", new BigDecimal("5.00"),
                        "RETAIL_PRICE", "商品零售价", true, List.of()));
        when(baseMapper.insert(any(RetailOrder.class))).thenReturn(1);
        when(retailOrderItemMapper.insert(any(RetailOrderItem.class))).thenReturn(1);

        retailOrderService.saveWithItems(order, items);

        // 单价被服务端权威价覆盖
        assertThat(item.getUnitPrice()).isEqualByComparingTo("5.00");
        assertThat(item.getAmount()).isEqualByComparingTo("15.00");
        // 商品总额与应付金额均由服务端重算，前端 1.00 元被拒绝
        assertThat(order.getAmount()).isEqualByComparingTo("15.00");
        assertThat(order.getPayableAmount()).isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("POS：解析不到权威价时保留前端单价，但应收仍按服务端公式（此处=0）重算")
    void shouldNotGuessWhenUnresolved() {
        RetailOrder order = new RetailOrder();
        order.setCustomerId(null);
        order.setStatus(0);
        order.setPayableAmount(new BigDecimal("888.00")); // 前端错误的应收

        RetailOrderItem item = new RetailOrderItem();
        item.setProductId(10L);
        item.setQuantity(new BigDecimal("3"));
        item.setUnitPrice(BigDecimal.ZERO);              // 无价
        List<RetailOrderItem> items = List.of(item);

        when(bizNumberGeneratorService.nextNumber("LSD")).thenReturn("LS-D2-TEST2");
        when(pricingService.resolve(eq(10L), isNull(), eq("RETAIL"), any(), any()))
                .thenReturn(PricingResult.unresolved(10L, null, "RETAIL", List.of()));
        when(baseMapper.insert(any(RetailOrder.class))).thenReturn(1);
        when(retailOrderItemMapper.insert(any(RetailOrderItem.class))).thenReturn(1);

        retailOrderService.saveWithItems(order, items);

        assertThat(order.getAmount()).isEqualByComparingTo("0.00");
        // 应付由服务端公式得到 0，前端传的 888.00 未被采信
        assertThat(order.getPayableAmount()).isEqualByComparingTo("0.00");
    }
}
