package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.stock.entity.Product;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 装配规则求值上下文（B-1）。
 *
 * <p>商品属性取自商品档案；客户属性（等级/区域）取自客户档案；金额由「数量 × 基准价」推导。
 * 取不到的属性为 null，对应范围/条件不匹配（fail-closed）。</p>
 */
public interface PricingRuleContextFactory {

    PricingRuleContext build(Long tenantId, Product product, Long customerId, String bizType,
                             BigDecimal quantity, BigDecimal basePrice, LocalDate bizDate);
}
