package cn.aiedge.erp.pricing.engine.impl;

import cn.aiedge.erp.pricing.config.PricingRuleProperties;
import cn.aiedge.erp.pricing.engine.PricingRuleActionCalculator;
import cn.aiedge.erp.pricing.engine.PricingRuleBundle;
import cn.aiedge.erp.pricing.engine.PricingRuleCache;
import cn.aiedge.erp.pricing.engine.PricingRuleContext;
import cn.aiedge.erp.pricing.engine.PricingRuleEngine;
import cn.aiedge.erp.pricing.engine.PricingRuleHit;
import cn.aiedge.erp.pricing.engine.PricingRuleLogRecorder;
import cn.aiedge.erp.pricing.engine.PricingRuleMatcher;
import cn.aiedge.erp.pricing.engine.RuleSpecificity;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 结构化定价规则引擎实现（B-1）。
 *
 * <p><b>排序口径</b>（自高到低）：具体度（{@link RuleSpecificity}）→ {@code priority} →
 * {@code effective_from} 最新 → {@code sort_no} → id。</p>
 *
 * <p><b>取值口径</b>：排序后，最先出现的 {@code stop_on_match=1} 规则立即短路；
 * 否则按 {@code pick-strategy} 取最低价（默认，对客户最有利）或最高价；
 * 同价时保留排序更靠前的规则。</p>
 *
 * <p>命中审计按 {@code log-sample-rate} 采样，写入失败只告警、不影响取价。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructuredPricingRuleEngine implements PricingRuleEngine {

    private final PricingRuleCache cache;
    private final PricingRuleProperties properties;
    private final PricingRuleLogRecorder logRecorder;

    /** 候选排序：具体度降序 → priority 降序 → 生效期最新 → sort_no 升序 → id 升序。 */
    private static final Comparator<Candidate> RANK =
            Comparator.comparingInt(Candidate::specificity).reversed()
                    .thenComparing((Candidate c) -> c.rule().getPriority() == null ? 0 : c.rule().getPriority(),
                            Comparator.reverseOrder())
                    .thenComparing((Candidate c) -> c.rule().getEffectiveFrom(),
                            Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
                    .thenComparing((Candidate c) -> c.rule().getSortNo() == null ? Integer.MAX_VALUE : c.rule().getSortNo())
                    .thenComparing((Candidate c) -> c.rule().getId() == null ? Long.MAX_VALUE : c.rule().getId());

    @Override
    public boolean hasRules(Long tenantId, String bizType) {
        return cache.hasRules(tenantId, bizType);
    }

    @Override
    public Optional<PricingRuleHit> evaluate(PricingRuleContext ctx, BigDecimal basePrice, LocalDateTime now) {
        List<PricingRuleBundle> bundles = cache.getRules(ctx.tenantId(), ctx.bizType());
        if (bundles.isEmpty()) {
            return Optional.empty();
        }

        List<Candidate> matched = new java.util.ArrayList<>();
        for (PricingRuleBundle bundle : bundles) {
            PricingRule rule = bundle.rule();
            if (rule.getStatus() != null && rule.getStatus() != 1) {
                continue;
            }
            if (!PricingRuleMatcher.windowActive(rule, now)) {
                continue;
            }
            if (!PricingRuleMatcher.targetsMatch(bundle.targets(), ctx)) {
                continue;
            }
            if (!PricingRuleMatcher.conditionsMatch(bundle.conditions(), ctx)) {
                continue;
            }
            BigDecimal price = PricingRuleActionCalculator.apply(rule.getActionType(), rule.getActionValue(), basePrice);
            if (price == null) {
                continue;
            }
            matched.add(new Candidate(rule, RuleSpecificity.scoreOfRule(bundle.targets()), price));
        }

        if (matched.isEmpty()) {
            record(ctx, basePrice, null, "MISS", "无命中规则");
            return Optional.empty();
        }

        matched.sort(RANK);

        // 1) 命中即短路：排序后最先出现的 stop_on_match 规则
        for (Candidate candidate : matched) {
            if (candidate.rule().getStopOnMatch() != null && candidate.rule().getStopOnMatch() == 1) {
                record(ctx, basePrice, candidate, "HIT", candidate.rule().getName());
                return Optional.of(toHit(candidate));
            }
        }

        // 2) 取值策略：默认取最低价；同价保留排序更靠前者
        Candidate chosen = matched.get(0);
        boolean highest = properties.getPickStrategy() == PricingRuleProperties.PickStrategy.HIGHEST;
        for (Candidate candidate : matched) {
            int cmp = candidate.price().compareTo(chosen.price());
            if (highest ? cmp > 0 : cmp < 0) {
                chosen = candidate;
            }
        }
        record(ctx, basePrice, chosen, "HIT", chosen.rule().getName());
        return Optional.of(toHit(chosen));
    }

    private PricingRuleHit toHit(Candidate candidate) {
        PricingRule rule = candidate.rule();
        return new PricingRuleHit(rule.getId(), rule.getCode(), rule.getName(),
                rule.getActionType(), rule.getActionValue(), candidate.price());
    }

    /** 命中审计（采样），失败只告警，绝不影响取价。 */
    private void record(PricingRuleContext ctx, BigDecimal basePrice, Candidate candidate,
                        String result, String sourceText) {
        double rate = properties.getLogSampleRate();
        if (rate <= 0.0) {
            return;
        }
        if (rate < 1.0 && Math.random() >= rate) {
            return;
        }
        try {
            PricingRuleLog row = new PricingRuleLog()
                    .setTenantId(ctx.tenantId())
                    .setProductId(ctx.productId())
                    .setCustomerId(ctx.customerId())
                    .setBizType(ctx.bizType())
                    .setQuantity(ctx.quantity())
                    .setBasePrice(basePrice)
                    .setHitResult(result)
                    .setSourceText(sourceText);
            if (candidate != null) {
                PricingRule rule = candidate.rule();
                row.setRuleId(rule.getId())
                        .setRuleCode(rule.getCode())
                        .setActionType(rule.getActionType())
                        .setActionValue(rule.getActionValue())
                        .setFinalPrice(candidate.price());
            }
            logRecorder.record(row);
        } catch (Exception e) {
            log.warn("定价规则命中审计写入失败（不影响取价）: result={}", result, e);
        }
    }

    /** 参与排序与取值的一个候选命中。 */
    private record Candidate(PricingRule rule, int specificity, BigDecimal price) {
    }
}
