package cn.aiedge.erp.pricing.service;

import cn.aiedge.erp.pricing.strategy.entity.PriceCalculationRequest;
import cn.aiedge.erp.pricing.strategy.entity.PriceCalculationResult;

import java.util.List;
import java.util.Map;

/**
 * 价格规则引擎（旧实现，审计 D1 起标记废弃，**不再作为业务取价入口**）。
 *
 * @deprecated 本引擎的规则表（{@code erp_pricing_rule} / {@code erp_pricing_rule_config} /
 *         {@code erp_pricing_strategy} / {@code erp_price_calculation_*}）真实行数均为 0，
 *         且 {@code IPriceRuleEngine.loadRules} 全仓无调用方 ⇒ 规则从未装载；其「折扣」
 *         是按请求里的 customerLevel 字符串与数量**硬编码编造**的。业务统一改用
 *         {@link PricingService}（真实客户/级别规则 + 商品档案价）。
 *         保留本类仅为兼容 {@code /api/v1/price-engine} 只读管理接口，请勿在新链路中调用。
 */
@Deprecated
public interface PriceEngineService {

    PriceCalculationResult calculatePrice(PriceCalculationRequest request);

    List<PriceCalculationResult> calculateBatchPrices(List<PriceCalculationRequest> requests);

    PriceCalculationResult simulatePrice(PriceCalculationRequest request, String strategyId);

    Map<String, Object> getPriceHistory(String productId, String customerId, int days);

    List<String> getApplicableStrategies(PriceCalculationRequest request);

    boolean validatePriceConfiguration(String strategyId);

    Map<String, Object> getPriceStatistics(String productId);

    PriceCalculationResult getOptimalPrice(PriceCalculationRequest request);

    void refreshPriceCache();

    Map<String, Object> getEngineHealth();
}