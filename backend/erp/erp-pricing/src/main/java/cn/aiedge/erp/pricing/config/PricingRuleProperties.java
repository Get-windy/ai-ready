package cn.aiedge.erp.pricing.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 结构化定价规则引擎开关与策略（B-1）。
 *
 * <ul>
 *   <li>{@code erp.pricing.rule-engine.enabled}：总开关，<b>默认 true</b>。关闭时
 *       {@code PricingService.resolve()} 走与引入引擎前<b>逐字一致</b>的四段链路。</li>
 *   <li>{@code erp.pricing.rule-engine.pick-strategy}：多条规则同时命中的取值策略，
 *       {@code LOWEST}=取最低价（默认，对客户最有利）/ {@code HIGHEST}=取最高价。
 *       另有规则级 {@code stop_on_match} 命中即短路（最先命中），优先级更高。</li>
 *   <li>{@code erp.pricing.rule-engine.log-sample-rate}：命中审计采样率 {@code [0,1]}，
 *       <b>默认 0（不落库）</b>；取价在销售热路径上，默认关闭以避免写放大。</li>
 * </ul>
 *
 * <p>构造器显式接收值，便于单测直接 new 出不同配置，无需启动 Spring。</p>
 */
@Component
public class PricingRuleProperties {

    /** 取值策略：取最低价 / 取最高价。 */
    public enum PickStrategy {
        LOWEST,
        HIGHEST
    }

    private final boolean enabled;
    private final PickStrategy pickStrategy;
    private final double logSampleRate;

    public PricingRuleProperties(
            @Value("${erp.pricing.rule-engine.enabled:true}") boolean enabled,
            @Value("${erp.pricing.rule-engine.pick-strategy:LOWEST}") String pickStrategy,
            @Value("${erp.pricing.rule-engine.log-sample-rate:0.0}") double logSampleRate) {
        this.enabled = enabled;
        this.pickStrategy = parseStrategy(pickStrategy);
        this.logSampleRate = Math.max(0.0, Math.min(1.0, logSampleRate));
    }

    private static PickStrategy parseStrategy(String raw) {
        if (raw != null && "HIGHEST".equalsIgnoreCase(raw.trim())) {
            return PickStrategy.HIGHEST;
        }
        return PickStrategy.LOWEST;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public PickStrategy getPickStrategy() {
        return pickStrategy;
    }

    public double getLogSampleRate() {
        return logSampleRate;
    }
}
