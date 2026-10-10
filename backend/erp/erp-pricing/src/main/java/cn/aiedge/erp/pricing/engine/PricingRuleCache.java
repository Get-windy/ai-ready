package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import cn.aiedge.erp.pricing.mapper.PricingRuleConditionMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleTargetMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 规则缓存（B-1）：按 {@code tenant_id + biz_type} 分片，缓存「规则头 + 目标 + 条件」的完整快照。
 *
 * <p><b>失效口径</b>：本缓存<b>不做 TTL</b>，只在规则/目标/条件的增删改后由写路径显式
 * {@link #evict(Long, String)} / {@link #evictAll()} 击穿；下次取价即时重建。这样
 * 「改完规则后取价立即变化」，而不是等过期。写入方（{@code PricingRuleService}）必须
 * 在事务提交后调用失效，否则可能缓存到未提交数据。</p>
 *
 * <p>查询显式带 {@code tenant_id}，不依赖线程本地会话租户 —— 调度器/异步线程里也能正确分片。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PricingRuleCache {

    private final PricingRuleMapper ruleMapper;
    private final PricingRuleTargetMapper targetMapper;
    private final PricingRuleConditionMapper conditionMapper;

    private final Map<String, List<PricingRuleBundle>> cache = new ConcurrentHashMap<>();

    /** 读取某租户某业务类型的规则快照（未命中则加载并缓存）。 */
    public List<PricingRuleBundle> getRules(Long tenantId, String bizType) {
        String key = key(tenantId, bizType);
        List<PricingRuleBundle> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        return cache.computeIfAbsent(key, k -> load(tenantId, bizType));
    }

    /** 该租户该业务类型是否存在启用规则（取价链路的低成本前置判断）。 */
    public boolean hasRules(Long tenantId, String bizType) {
        return !getRules(tenantId, bizType).isEmpty();
    }

    /** 规则变更后失效：按租户 + 业务类型分片击穿，下次取价重建。 */
    public void evict(Long tenantId, String bizType) {
        cache.remove(key(tenantId, bizType));
    }

    /** 全量失效（跨租户批量变更 / 测试用）。 */
    public void evictAll() {
        cache.clear();
    }

    private List<PricingRuleBundle> load(Long tenantId, String bizType) {
        QueryWrapper<PricingRule> ruleQuery = new QueryWrapper<PricingRule>()
                .eq("tenant_id", tenantId)
                .eq("biz_type", bizType)
                .eq("status", 1);
        List<PricingRule> rules = ruleMapper.selectList(ruleQuery);
        if (rules == null || rules.isEmpty()) {
            return List.of();
        }

        List<Long> ruleIds = new ArrayList<>(rules.size());
        for (PricingRule rule : rules) {
            ruleIds.add(rule.getId());
        }
        // 注意：selectList 的 QueryWrapper 显式带 tenant_id，避免无会话线程下跨租户取规则
        Map<Long, List<PricingRuleTarget>> targetsByRule = groupTargets(ruleIds);
        Map<Long, List<PricingRuleCondition>> conditionsByRule = groupConditions(ruleIds);

        List<PricingRuleBundle> bundles = new ArrayList<>(rules.size());
        for (PricingRule rule : rules) {
            bundles.add(new PricingRuleBundle(
                    rule,
                    targetsByRule.getOrDefault(rule.getId(), List.of()),
                    conditionsByRule.getOrDefault(rule.getId(), List.of())));
        }
        List<PricingRuleBundle> snapshot = Collections.unmodifiableList(bundles);
        log.debug("定价规则缓存重建: tenantId={}, bizType={}, 规则数={}", tenantId, bizType, snapshot.size());
        return snapshot;
    }

    private Map<Long, List<PricingRuleTarget>> groupTargets(List<Long> ruleIds) {
        QueryWrapper<PricingRuleTarget> query = new QueryWrapper<PricingRuleTarget>().in("rule_id", ruleIds);
        List<PricingRuleTarget> rows = targetMapper.selectList(query);
        Map<Long, List<PricingRuleTarget>> grouped = new HashMap<>();
        if (rows != null) {
            for (PricingRuleTarget row : rows) {
                grouped.computeIfAbsent(row.getRuleId(), k -> new ArrayList<>()).add(row);
            }
        }
        return grouped;
    }

    private Map<Long, List<PricingRuleCondition>> groupConditions(List<Long> ruleIds) {
        QueryWrapper<PricingRuleCondition> query = new QueryWrapper<PricingRuleCondition>().in("rule_id", ruleIds);
        List<PricingRuleCondition> rows = conditionMapper.selectList(query);
        Map<Long, List<PricingRuleCondition>> grouped = new HashMap<>();
        if (rows != null) {
            for (PricingRuleCondition row : rows) {
                grouped.computeIfAbsent(row.getRuleId(), k -> new ArrayList<>()).add(row);
            }
        }
        return grouped;
    }

    private String key(Long tenantId, String bizType) {
        return tenantId + "|" + bizType;
    }
}
