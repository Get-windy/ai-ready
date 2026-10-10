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
import cn.aiedge.erp.pricing.engine.PricingRulePreview;
import cn.aiedge.erp.pricing.engine.RuleSpecificity;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

        List<Candidate> matched = collectMatched(bundles, ctx, basePrice, now);
        if (matched.isEmpty()) {
            record(ctx, basePrice, null, "MISS", "无命中规则");
            return Optional.empty();
        }

        Candidate chosen = chooseWinner(matched);
        record(ctx, basePrice, chosen, "HIT", chosen.rule().getName());
        return Optional.of(toHit(chosen));
    }

    @Override
    public PricingRulePreview preview(PricingRuleContext ctx, BigDecimal basePrice, LocalDateTime now) {
        List<PricingRuleBundle> bundles = cache.getRules(ctx.tenantId(), ctx.bizType());
        String strategy = properties.getPickStrategy().name();
        List<PricingRulePreview.Entry> entries = new ArrayList<>(bundles.size());
        List<Candidate> matched = new ArrayList<>();

        for (PricingRuleBundle bundle : bundles) {
            PricingRule rule = bundle.rule();
            boolean enabled = rule.getStatus() == null || rule.getStatus() == 1;
            boolean windowActive = PricingRuleMatcher.windowActive(rule, now);
            boolean targetMatched = PricingRuleMatcher.targetsMatch(bundle.targets(), ctx);
            boolean conditionMatched = PricingRuleMatcher.conditionsMatch(bundle.conditions(), ctx);
            boolean passed = enabled && windowActive && targetMatched && conditionMatched;
            BigDecimal price = passed
                    ? PricingRuleActionCalculator.apply(rule.getActionType(), rule.getActionValue(), basePrice)
                    : null;
            boolean hit = passed && price != null;
            int specificity = RuleSpecificity.scoreOfRule(bundle.targets());
            if (hit) {
                matched.add(new Candidate(rule, specificity, price));
            }
            entries.add(new PricingRulePreview.Entry(
                    rule.getId(), rule.getCode(), rule.getName(), rule.getActionType(), rule.getActionValue(),
                    specificity, rule.getPriority(), rule.getStopOnMatch(),
                    windowActive, targetMatched, conditionMatched, hit, price, false,
                    explain(enabled, windowActive, targetMatched, conditionMatched, price)));
        }

        if (matched.isEmpty()) {
            return new PricingRulePreview(ctx.bizType(), ctx.productId(), ctx.customerId(), ctx.quantity(),
                    basePrice, null, null, null, null, strategy,
                    "无规则构成有效命中，取价将回落默认商品价", entries);
        }

        matched.sort(RANK);
        Candidate chosen = chooseWinner(matched);
        boolean shortCircuit = isStopOnMatch(chosen);

        // 已命中规则的名次（排序后）用于解释落败原因；未命中项原样保留。
        Map<Long, Integer> rankByRule = new HashMap<>();
        for (int i = 0; i < matched.size(); i++) {
            rankByRule.put(matched.get(i).rule().getId(), i);
        }
        List<PricingRulePreview.Entry> explained = new ArrayList<>(entries.size());
        for (PricingRulePreview.Entry entry : entries) {
            if (!entry.matched()) {
                explained.add(entry);
                continue;
            }
            boolean isChosen = entry.ruleId() != null && entry.ruleId().equals(chosen.rule().getId());
            String note;
            if (isChosen) {
                note = shortCircuit ? "命中即短路，最终取值" : "命中并胜出（取值策略：" + strategy + "）";
            } else if (shortCircuit) {
                note = "已命中，但被更优先规则[" + chosen.rule().getCode() + "]命中即短路";
            } else {
                Integer rank = rankByRule.get(entry.ruleId());
                note = "已命中，但排序更靠后、且价格未胜出（取值策略：" + strategy + "）"
                        + (rank == null ? "" : "（名次 " + (rank + 1) + "）");
            }
            explained.add(new PricingRulePreview.Entry(
                    entry.ruleId(), entry.ruleCode(), entry.ruleName(), entry.actionType(), entry.actionValue(),
                    entry.specificity(), entry.priority(), entry.stopOnMatch(),
                    entry.windowActive(), entry.targetMatched(), entry.conditionMatched(),
                    entry.matched(), entry.price(), isChosen, note));
        }

        return new PricingRulePreview(ctx.bizType(), ctx.productId(), ctx.customerId(), ctx.quantity(),
                basePrice, chosen.price(), chosen.rule().getId(), chosen.rule().getCode(), chosen.rule().getName(),
                strategy,
                "命中规则[" + chosen.rule().getCode() + "]" + chosen.rule().getName() + "，单价 " + chosen.price(),
                explained);
    }

    /** 收集「有效命中」并按排序口径排好序（与重构前 evaluate 的候选循环逐字一致）。 */
    private List<Candidate> collectMatched(List<PricingRuleBundle> bundles, PricingRuleContext ctx,
                                           BigDecimal basePrice, LocalDateTime now) {
        List<Candidate> matched = new ArrayList<>();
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
        matched.sort(RANK);
        return matched;
    }

    /** 取值口径：先看「命中即短路」，否则按 pick-strategy 取最低/最高价（同价保留排序靠前者）。 */
    private Candidate chooseWinner(List<Candidate> matched) {
        // 1) 命中即短路：排序后最先出现的 stop_on_match 规则
        for (Candidate candidate : matched) {
            if (isStopOnMatch(candidate)) {
                return candidate;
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
        return chosen;
    }

    private boolean isStopOnMatch(Candidate candidate) {
        return candidate.rule().getStopOnMatch() != null && candidate.rule().getStopOnMatch() == 1;
    }

    /** 未命中原因文案（按最先触发的拦截条件归因）。 */
    private String explain(boolean enabled, boolean windowActive, boolean targetMatched,
                           boolean conditionMatched, BigDecimal price) {
        if (!enabled) {
            return "规则已停用";
        }
        if (!windowActive) {
            return "不在生效期";
        }
        if (!targetMatched) {
            return "适用范围不匹配";
        }
        if (!conditionMatched) {
            return "条件不满足";
        }
        if (price == null) {
            return "动作无法计算出正价（基准价缺失或动作参数非法）";
        }
        return "命中";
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
