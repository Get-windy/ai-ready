package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleContextFactory;
import cn.aiedge.erp.pricing.engine.PricingRuleEngine;
import cn.aiedge.erp.pricing.engine.PricingRuleHit;
import cn.aiedge.erp.pricing.entity.PriceMemory;
import cn.aiedge.erp.pricing.mapper.PriceMemoryMapper;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.service.ProductPriceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 服务端唯一取价入口实现（审计 D1）。
 *
 * <p>取价链路（自高到低）：</p>
 * <ol>
 *   <li>最近交易价（价格记忆，仅 SALE）</li>
 *   <li>客户指定价 / 级别指定价 / 级别折扣（{@code ProductPriceService.resolvePrice}，仅 SALE）</li>
 *   <li><b>结构化定价规则引擎（B-1，可开关）</b>：成熟顺序「手工/合同价 &gt; 规则引擎 &gt; 默认价 &gt; 成本兜底」</li>
 *   <li>业务类型默认商品价（SALE 标准售价 / RETAIL 零售价 / PURCHASE 预设进价）</li>
 *   <li>成本价兜底</li>
 * </ol>
 *
 * <p><b>规则引擎开关</b>（{@code erp.pricing.rule-engine.enabled}，默认 ON）：关闭时第 3 段整体跳过，
 * 链路与引入引擎前<b>逐字一致</b>；开启但规则表为空时同样对现价零影响（无命中即回落默认价）。
 * 规则动作的相对基准价 = 第 4 段的「业务默认商品价」，口径与 {@link #archivePriceOf} 一致。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingServiceImpl implements PricingService {

    /** 业务类型：销售（默认） */
    public static final String BIZ_SALE = "SALE";
    /** 业务类型：零售 POS */
    public static final String BIZ_RETAIL = "RETAIL";
    /** 业务类型：采购 */
    public static final String BIZ_PURCHASE = "PURCHASE";

    private final PriceMemoryMapper priceMemoryMapper;
    private final ProductMapper productMapper;
    /** 真实规则数据口径：客户指定价 → 级别指定价 → 级别折扣 → 商品单位价 */
    private final ProductPriceService productPriceService;
    /** 结构化定价规则引擎（B-1） */
    private final PricingRuleEngine pricingRuleEngine;
    /** 规则求值上下文装配 */
    private final PricingRuleContextFactory pricingRuleContextFactory;
    /** 规则引擎开关与取值策略 */
    private final PricingRuleProperties pricingRuleProperties;

    @Override
    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public PricingResult resolve(Long productId, Long customerId, String bizType, BigDecimal quantity, Long unitId) {
        String biz = normalizeBizType(bizType);
        List<Map<String, Object>> chain = new ArrayList<>();
        Product product = null;

        if (productId == null) {
            // 无商品无从取价：返回未解析，调用方保留原值（宁缺勿猜）
            log.warn("取价跳过：productId 为空, customerId={}, bizType={}", customerId, biz);
            return PricingResult.unresolved(productId, customerId, biz, chain);
        }

        // ── 1) 最近交易价（价格记忆）：沿用原 PricingController /resolve 的最高优先级口径，仅销售类 ──
        if (isSale(biz) && customerId != null) {
            try {
                PriceMemory latest = priceMemoryMapper.selectLatest(productId, customerId, biz);
                if (latest != null && isPositive(latest.getUnitPrice())) {
                    addEntry(chain, "PRICE_MEMORY", "最近交易价", latest.getUnitPrice());
                }
            } catch (Exception e) {
                log.warn("取价-最近交易价查询失败: productId={}, customerId={}", productId, customerId, e);
            }
        }

        // ── 2) 客户/级别规则价：真实规则数据（erp_customer_product_price / erp_customer_grade_price /
        //       erp_customer_grade_discount）。仅当返回的是「规则命中」才采信；
        //       其商品单位价兜底（source=PRODUCT）不作为权威价，理由见接口 javadoc。 ──
        if (chain.isEmpty() && isSale(biz)) {
            try {
                Map<String, Object> ruleHit = productPriceService.resolvePrice(customerId, productId, unitId, quantity);
                BigDecimal rulePrice = toDecimal(ruleHit.get("price"));
                String ruleSource = str(ruleHit.get("source"));
                if (isPositive(rulePrice) && isRuleSource(ruleSource)) {
                    addEntry(chain, ruleSource, str(ruleHit.get("sourceText")), rulePrice);
                }
            } catch (Exception e) {
                log.warn("取价-规则价查询失败, 回退默认商品价: productId={}, customerId={}", productId, customerId, e);
            }
        }

        // ── 3) 结构化定价规则引擎（B-1）：仅在未命中更高优先级来源且开关开启时求值。
        //       规则的动作基准价 = 第 4 段的业务默认商品价（见 archivePriceOf）。 ──
        if (chain.isEmpty() && pricingRuleProperties.isEnabled()) {
            try {
                Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
                if (pricingRuleEngine.hasRules(tenantId, biz)) {
                    product = productMapper.selectById(productId);
                    if (product != null) {
                        BigDecimal basePrice = archivePriceOf(product, biz);
                        LocalDate bizDate = LocalDate.now();
                        PricingRuleContext ctx = pricingRuleContextFactory.build(
                                tenantId, product, customerId, biz, quantity, basePrice, bizDate);
                        Optional<PricingRuleHit> hit = pricingRuleEngine.evaluate(ctx, basePrice, LocalDateTime.now());
                        if (hit.isPresent() && isPositive(hit.get().price())) {
                            addEntry(chain, "PRICING_RULE", hit.get().sourceText(), hit.get().price());
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("取价-定价规则引擎失败, 回退默认商品价: productId={}, customerId={}", productId, customerId, e);
            }
        }

        // ── 4) 业务类型默认商品价 ──
        if (chain.isEmpty()) {
            if (product == null) {
                product = productMapper.selectById(productId);
            }
            if (product == null) {
                log.warn("取价跳过：商品不存在, productId={}", productId);
                return PricingResult.unresolved(productId, customerId, biz, chain);
            }
            BigDecimal archivePrice = archivePriceOf(product, biz);
            if (isPositive(archivePrice)) {
                addEntry(chain, archiveSourceOf(biz), archiveSourceTextOf(biz), archivePrice);
            }
        }

        // ── 5) 成本价兜底 ──
        if (chain.isEmpty()) {
            if (product == null) {
                product = productMapper.selectById(productId);
            }
            if (product != null && isPositive(product.getCostPrice())) {
                addEntry(chain, "COST_PRICE", "成本价", product.getCostPrice());
            }
        }

        if (chain.isEmpty()) {
            // 无任何可用价格：不猜价，交由调用方处理（保留原值并记录告警）
            log.warn("取价未命中任何来源: productId={}, customerId={}, bizType={}", productId, customerId, biz);
            return PricingResult.unresolved(productId, customerId, biz, chain);
        }

        Map<String, Object> first = chain.get(0);
        BigDecimal price = toDecimal(first.get("price"));
        return new PricingResult(productId, customerId, biz, scale(price),
                str(first.get("source")), str(first.get("label")), true, chain);
    }

    /** 业务类型归一化：空/未知一律按 SALE 处理（保持既有行为） */
    private String normalizeBizType(String bizType) {
        if (bizType == null || bizType.isBlank()) {
            return BIZ_SALE;
        }
        String upper = bizType.trim().toUpperCase();
        return switch (upper) {
            case BIZ_RETAIL, "POS" -> BIZ_RETAIL;
            case BIZ_PURCHASE, "BUY" -> BIZ_PURCHASE;
            default -> BIZ_SALE;
        };
    }

    private boolean isSale(String biz) {
        return BIZ_SALE.equals(biz);
    }

    /** 只有规则来源才作为权威价；PRODUCT（商品单位价兜底）不采信，避免与档案口径静默漂移 */
    private boolean isRuleSource(String source) {
        return "CUSTOMER".equals(source) || "GRADE_PRICE".equals(source) || "GRADE_DISCOUNT".equals(source);
    }

    /** 业务类型默认商品价：销售→标准售价；零售→零售价；采购→预设进价（也是规则动作的基准价） */
    private BigDecimal archivePriceOf(Product product, String biz) {
        return switch (biz) {
            case BIZ_RETAIL -> product.getRetailPrice();
            case BIZ_PURCHASE -> product.getPurchasePrice();
            default -> product.getStandardPrice();
        };
    }

    private String archiveSourceOf(String biz) {
        return switch (biz) {
            case BIZ_RETAIL -> "RETAIL_PRICE";
            case BIZ_PURCHASE -> "PURCHASE_PRICE";
            default -> "STANDARD_PRICE";
        };
    }

    private String archiveSourceTextOf(String biz) {
        return switch (biz) {
            case BIZ_RETAIL -> "商品零售价";
            case BIZ_PURCHASE -> "预设进价";
            default -> "标准售价";
        };
    }

    private void addEntry(List<Map<String, Object>> chain, String source, String label, BigDecimal price) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("source", source);
        entry.put("label", label);
        entry.put("price", price);
        chain.add(entry);
    }

    private boolean isPositive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    private BigDecimal toDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private BigDecimal scale(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }
}
