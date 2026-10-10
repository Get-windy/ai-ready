package cn.aiedge.erp.pricing.engine.impl;

import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleContextFactory;
import cn.aiedge.erp.stock.entity.Product;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 默认上下文装配（B-1）。
 *
 * <p>字段来源：</p>
 * <ul>
 *   <li>商品：{@code erp_product.category_id} / {@code brand}</li>
 *   <li>客户等级：{@code biz_party.party_level}；区域：{@code biz_party.region}</li>
 *   <li>客户分组 / 渠道：现有档案无对应字段，暂为 null（对应范围类型不匹配，fail-closed）</li>
 *   <li>金额：{@code 数量 × 基准价}；两者缺一则为 null</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DefaultPricingRuleContextFactory implements PricingRuleContextFactory {

    private final PartyMapper partyMapper;

    @Override
    public PricingRuleContext build(Long tenantId, Product product, Long customerId, String bizType,
                                    BigDecimal quantity, BigDecimal basePrice, LocalDate bizDate) {
        Long categoryId = product == null ? null : product.getCategoryId();
        String brand = product == null ? null : product.getBrand();

        String grade = null;
        String region = null;
        if (customerId != null) {
            try {
                Party party = partyMapper.selectById(customerId);
                if (party != null) {
                    grade = party.getPartyLevel();
                    region = party.getRegion();
                }
            } catch (Exception e) {
                // 客户档案读取失败不阻断取价：对应客户维度规则不匹配（fail-closed）
                log.warn("定价规则上下文：客户档案读取失败，客户维度规则将不匹配, customerId={}", customerId, e);
            }
        }

        BigDecimal amount = (quantity != null && basePrice != null) ? quantity.multiply(basePrice) : null;

        return new PricingRuleContext(tenantId, bizType, product == null ? null : product.getId(), customerId,
                grade, null, categoryId, brand, null, region, quantity, amount, bizDate);
    }
}
