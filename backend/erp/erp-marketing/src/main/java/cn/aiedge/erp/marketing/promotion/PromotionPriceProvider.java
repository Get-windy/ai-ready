package cn.aiedge.erp.marketing.promotion;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.pricing.PricePromotionProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * 促销引擎的取价 SPI 实现：把单商品行交给 {@link PromotionEngine} 计算优惠，
 * 折算成促销后单价。营销活动未命中时返回 {@code null}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PromotionPriceProvider implements PricePromotionProvider {

    private final PromotionEngine promotionEngine;

    @Override
    public BigDecimal promoUnitPrice(BigDecimal baseUnitPrice,
                                     Long customerId,
                                     Long productId,
                                     Long categoryId,
                                     BigDecimal quantity,
                                     LocalDate bizDate) {
        if (baseUnitPrice == null || baseUnitPrice.signum() <= 0
                || quantity == null || quantity.signum() <= 0) {
            return null;
        }
        try {
            CartLine line = new CartLine();
            line.setLineNo(1);
            line.setProductId(productId);
            line.setCategoryId(categoryId);
            line.setQuantity(quantity);
            line.setUnitPrice(baseUnitPrice);

            PromotionRequest request = new PromotionRequest();
            request.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
            request.setCustomerId(customerId);
            request.setOrderDate(bizDate != null ? bizDate : LocalDate.now());
            request.setLines(List.of(line));

            PromotionResult result = promotionEngine.evaluate(request);
            BigDecimal discount = result == null ? null : result.getPromoDiscount();
            if (discount == null || discount.signum() <= 0) {
                return null;
            }
            BigDecimal total = baseUnitPrice.multiply(quantity).subtract(discount);
            if (total.signum() <= 0) {
                total = BigDecimal.ZERO;
            }
            return total.divide(quantity, 4, RoundingMode.HALF_UP);
        } catch (Exception e) {
            // 取价是读路径：促销计算失败不能让整单取价失败
            log.warn("[促销价] 单商品促销计算失败 productId={}, customerId={}: {}",
                    productId, customerId, e.getMessage());
            return null;
        }
    }
}
