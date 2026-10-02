package cn.aiedge.erp.sale.service.impl;

import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import cn.aiedge.erp.sale.dto.SaleOrderItemDTO;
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
import static org.mockito.Mockito.when;

/**
 * 审计 D1：销售订单金额必须用服务端权威价，前端传的 calculatedPrice/unitPrice 不得作为依据。
 */
@ExtendWith(MockitoExtension.class)
class SaleOrderServiceImplPricingTest {

    @Mock
    private PricingService pricingService;

    @InjectMocks
    private SaleOrderServiceImpl saleOrderService;

    @Test
    @DisplayName("前端传了错误单价(999)，服务端仍按权威价(100)计算行金额与单据金额")
    void shouldUseServerPriceInsteadOfFrontendPrice() {
        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setOrderNo("SO-D1-TEST");
        dto.setCustomerId(9L);

        SaleOrderItemDTO item = new SaleOrderItemDTO();
        item.setLineNo(1);
        item.setProductId(5L);
        item.setQuantity(new BigDecimal("2"));
        item.setUnitPrice(new BigDecimal("999.00"));        // 前端错误的单价
        item.setCalculatedPrice(new BigDecimal("999.00"));  // 前端错误的计算价
        dto.setItems(List.of(item));

        when(pricingService.resolve(eq(5L), eq(9L), eq("SALE"), any(), any()))
                .thenReturn(new PricingResult(5L, 9L, "SALE", new BigDecimal("100.00"),
                        "CUSTOMER", "客户指定价", true, List.of()));

        saleOrderService.calculateAmount(dto);

        // 前端值被服务端权威价覆盖
        assertThat(item.getUnitPrice()).isEqualByComparingTo("100.00");
        assertThat(item.getCalculatedPrice()).isEqualByComparingTo("100.00");
        assertThat(item.getPriceSource()).isEqualTo("CUSTOMER");
        // 行金额 = 2 × 100 = 200（而不是 2 × 999）
        assertThat(item.getAmount()).isEqualByComparingTo("200.00");
        assertThat(dto.getProductAmount()).isEqualByComparingTo("200.00");
        assertThat(dto.getBillAmount()).isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("服务端解析不到权威价时不猜价：保留前端值并告警（不把订单金额清零）")
    void shouldKeepFrontendPriceWhenUnresolved() {
        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setOrderNo("SO-D1-UNRESOLVED");
        dto.setCustomerId(9L);

        SaleOrderItemDTO item = new SaleOrderItemDTO();
        item.setLineNo(1);
        item.setProductId(5L);
        item.setQuantity(new BigDecimal("2"));
        item.setUnitPrice(new BigDecimal("999.00"));
        dto.setItems(List.of(item));

        when(pricingService.resolve(eq(5L), eq(9L), eq("SALE"), any(), any()))
                .thenReturn(PricingResult.unresolved(5L, 9L, "SALE", List.of()));

        saleOrderService.calculateAmount(dto);

        // 保留前端值，不做任何猜测性改价
        assertThat(item.getUnitPrice()).isEqualByComparingTo("999.00");
        assertThat(dto.getBillAmount()).isEqualByComparingTo("1998.00");
    }
}
