package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleContextFactory;
import cn.aiedge.erp.pricing.engine.PricingRuleEngine;
import cn.aiedge.erp.pricing.engine.PricingRulePreview;
import cn.aiedge.erp.pricing.service.PricingRulePreviewService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 取价预览实现（B-1 设计书 §4.4）。
 *
 * <p>基准价与真实取价链路第 4 段同口径，见 {@code PricingServiceImpl#archivePriceOf}：
 * SALE=标准售价、RETAIL=零售价、PURCHASE=预设进价。命中链解释完全交给
 * {@link PricingRuleEngine#preview}，本类只负责装配商品/客户上下文。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingRulePreviewServiceImpl implements PricingRulePreviewService {

    private final PricingRuleEngine pricingRuleEngine;
    private final PricingRuleContextFactory pricingRuleContextFactory;
    private final ProductMapper productMapper;
    /** 取值策略（预览总结文案需与实际配置一致，避免恒报 LOWEST） */
    private final PricingRuleProperties pricingRuleProperties;

    @Override
    public PricingRulePreview preview(Long tenantId, Long productId, Long customerId,
                                      String bizType, BigDecimal quantity) {
        String biz = normalizeBizType(bizType);
        if (productId == null) {
            return new PricingRulePreview(biz, null, customerId, quantity, null, null, null, null, null,
                    pickStrategyName(), "未指定商品，无法预览", List.of());
        }
        Product product = productMapper.selectById(productId);
        if (product == null) {
            return new PricingRulePreview(biz, productId, customerId, quantity, null, null, null, null, null,
                    pickStrategyName(), "商品不存在：" + productId, List.of());
        }
        BigDecimal basePrice = archivePriceOf(product, biz);
        PricingRuleContext ctx = pricingRuleContextFactory.build(
                tenantId, product, customerId, biz, quantity, basePrice, LocalDate.now());
        return pricingRuleEngine.preview(ctx, basePrice, LocalDateTime.now());
    }

    private String pickStrategyName() {
        return pricingRuleProperties.getPickStrategy().name();
    }

    /** 业务类型归一化：与 PricingServiceImpl 保持同一口径（空/未知按 SALE）。 */
    private String normalizeBizType(String bizType) {
        if (bizType == null || bizType.isBlank()) {
            return "SALE";
        }
        String upper = bizType.trim().toUpperCase();
        return switch (upper) {
            case "RETAIL", "POS" -> "RETAIL";
            case "PURCHASE", "BUY" -> "PURCHASE";
            default -> "SALE";
        };
    }

    /** 业务类型默认商品价（规则动作基准价）：与 PricingServiceImpl#archivePriceOf 同口径。 */
    private BigDecimal archivePriceOf(Product product, String biz) {
        return switch (biz) {
            case "RETAIL" -> product.getRetailPrice();
            case "PURCHASE" -> product.getPurchasePrice();
            default -> product.getStandardPrice();
        };
    }
}
