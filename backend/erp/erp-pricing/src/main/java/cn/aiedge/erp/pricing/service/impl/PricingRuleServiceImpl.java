package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.pricing.dto.PricingRuleSaveRequest;
import cn.aiedge.erp.pricing.dto.PricingRuleView;
import cn.aiedge.erp.pricing.engine.PricingActionType;
import cn.aiedge.erp.pricing.engine.PricingRuleCache;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import cn.aiedge.erp.pricing.mapper.PricingRuleConditionMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleTargetMapper;
import cn.aiedge.erp.pricing.service.PricingRuleService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 定价规则维护实现（B-1）。
 *
 * <p>写路径在事务内「先落库、后失效缓存」：失效只导致下次取价重建，即便事务回滚也只是
 * 多一次重建，不会读到脏数据（不存在把未提交数据写进缓存的路径，因为缓存只从 DB 读）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingRuleServiceImpl implements PricingRuleService {

    private static final String DEFAULT_BIZ = "SALE";

    private final PricingRuleMapper ruleMapper;
    private final PricingRuleTargetMapper targetMapper;
    private final PricingRuleConditionMapper conditionMapper;
    private final PricingRuleCache ruleCache;

    @Override
    public IPage<PricingRule> page(Long tenantId, String keyword, String bizType, Integer status,
                                   int pageNum, int pageSize) {
        QueryWrapper<PricingRule> query = new QueryWrapper<PricingRule>().eq("tenant_id", tenantId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> w.like("code", kw).or().like("name", kw));
        }
        if (bizType != null && !bizType.isBlank()) {
            query.eq("biz_type", bizType.trim().toUpperCase());
        }
        if (status != null) {
            query.eq("status", status);
        }
        query.orderByDesc("priority").orderByAsc("sort_no").orderByDesc("id");
        return ruleMapper.selectPage(new Page<>(pageNum, pageSize), query);
    }

    @Override
    public List<PricingRuleView> details(Long tenantId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<PricingRule> rules = ruleMapper.selectList(new QueryWrapper<PricingRule>()
                .eq("tenant_id", tenantId)
                .in("id", ids)
                .orderByDesc("priority").orderByAsc("sort_no").orderByDesc("id"));
        if (rules == null || rules.isEmpty()) {
            return List.of();
        }
        List<Long> ruleIds = new ArrayList<>(rules.size());
        for (PricingRule rule : rules) {
            ruleIds.add(rule.getId());
        }
        // 一次 IN 取回全部子表，按规则分组后组装，避免逐行查询（N+1）
        Map<Long, List<PricingRuleTarget>> targetsByRule = groupTargets(ruleIds);
        Map<Long, List<PricingRuleCondition>> conditionsByRule = groupConditions(ruleIds);
        List<PricingRuleView> views = new ArrayList<>(rules.size());
        for (PricingRule rule : rules) {
            PricingRuleView view = new PricingRuleView();
            view.setRule(rule);
            view.setTargets(targetsByRule.getOrDefault(rule.getId(), List.of()));
            view.setConditions(conditionsByRule.getOrDefault(rule.getId(), List.of()));
            views.add(view);
        }
        return views;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long save(Long tenantId, PricingRuleSaveRequest request) {
        if (request == null || request.getRule() == null) {
            throw new BusinessException("规则内容不能为空");
        }
        PricingRule rule = request.getRule();
        if (rule.getCode() == null || rule.getCode().isBlank()) {
            throw new BusinessException("规则编码不能为空");
        }
        if (rule.getName() == null || rule.getName().isBlank()) {
            throw new BusinessException("规则名称不能为空");
        }
        if (!PricingActionType.isValid(rule.getActionType())) {
            throw new BusinessException("动作类型非法：" + rule.getActionType());
        }
        rule.setTenantId(tenantId);
        rule.setBizType(normalizeBiz(rule.getBizType()));
        if (rule.getStatus() == null) {
            rule.setStatus(1);
        }

        // 冲突预检：只告警不阻断（口径见接口 javadoc）
        List<String> warnings = checkConflict(tenantId, request);
        for (String warning : warnings) {
            log.warn("定价规则保存冲突预检：{}", warning);
        }

        if (rule.getId() == null) {
            ruleMapper.insert(rule);
        } else {
            ruleMapper.updateById(rule);
        }

        Long ruleId = rule.getId();
        replaceChildren(tenantId, ruleId, request.getTargets(), request.getConditions());

        // 规则增删改后立即失效该租户该业务类型缓存，使下次取价即时生效
        ruleCache.evict(tenantId, rule.getBizType());
        return ruleId;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long tenantId, Long id) {
        if (id == null) {
            throw new BusinessException("规则 id 不能为空");
        }
        PricingRule rule = ruleMapper.selectById(id);
        if (rule == null) {
            throw new BusinessException("规则不存在：" + id);
        }
        ruleMapper.deleteById(id);
        targetMapper.delete(new QueryWrapper<PricingRuleTarget>().eq("rule_id", id));
        conditionMapper.delete(new QueryWrapper<PricingRuleCondition>().eq("rule_id", id));
        ruleCache.evict(tenantId, normalizeBiz(rule.getBizType()));
    }

    @Override
    public List<String> checkConflict(Long tenantId, PricingRuleSaveRequest request) {
        if (request == null || request.getRule() == null) {
            return List.of();
        }
        PricingRule candidate = request.getRule();
        String biz = normalizeBiz(candidate.getBizType());
        List<PricingRule> existing = ruleMapper.selectList(new QueryWrapper<PricingRule>()
                .eq("tenant_id", tenantId)
                .eq("biz_type", biz)
                .eq("status", 1));
        if (existing == null || existing.isEmpty()) {
            return List.of();
        }

        List<Long> ids = new ArrayList<>(existing.size());
        for (PricingRule rule : existing) {
            ids.add(rule.getId());
        }
        Map<Long, List<PricingRuleTarget>> targetsByRule = groupTargets(ids);
        Map<Long, List<PricingRuleCondition>> conditionsByRule = groupConditions(ids);
        List<PricingRuleTarget> newTargets = safe(request.getTargets());
        List<PricingRuleCondition> newConditions = safe(request.getConditions());

        List<String> warnings = new ArrayList<>();
        for (PricingRule rule : existing) {
            if (rule.getId() != null && rule.getId().equals(candidate.getId())) {
                continue;
            }
            if (!windowsOverlap(candidate, rule)) {
                continue;
            }
            if (!targetsOverlap(newTargets, targetsByRule.getOrDefault(rule.getId(), List.of()))) {
                continue;
            }
            if (!conditionsOverlap(newConditions, conditionsByRule.getOrDefault(rule.getId(), List.of()))) {
                continue;
            }
            if (sameAction(candidate, rule)) {
                continue;
            }
            warnings.add(String.format(
                    "与规则[%s]%s 适用范围重叠且动作不同（现有=%s:%s，新=%s:%s），"
                            + "保存后将按具体度/优先级/取值策略竞争，请确认结果符合预期（警告不阻断保存）",
                    rule.getCode(), rule.getName(),
                    rule.getActionType(), formatValue(rule.getActionValue()),
                    candidate.getActionType(), formatValue(candidate.getActionValue())));
        }
        return warnings;
    }

    // ── 内部 ──

    private void replaceChildren(Long tenantId, Long ruleId,
                                 List<PricingRuleTarget> targets, List<PricingRuleCondition> conditions) {
        targetMapper.delete(new QueryWrapper<PricingRuleTarget>().eq("rule_id", ruleId));
        conditionMapper.delete(new QueryWrapper<PricingRuleCondition>().eq("rule_id", ruleId));
        for (PricingRuleTarget target : safe(targets)) {
            target.setId(null);
            target.setRuleId(ruleId);
            target.setTenantId(tenantId);
            targetMapper.insert(target);
        }
        for (PricingRuleCondition condition : safe(conditions)) {
            condition.setId(null);
            condition.setRuleId(ruleId);
            condition.setTenantId(tenantId);
            conditionMapper.insert(condition);
        }
    }

    private Map<Long, List<PricingRuleTarget>> groupTargets(List<Long> ruleIds) {
        List<PricingRuleTarget> rows = targetMapper.selectList(
                new QueryWrapper<PricingRuleTarget>().in("rule_id", ruleIds));
        Map<Long, List<PricingRuleTarget>> grouped = new HashMap<>();
        if (rows != null) {
            for (PricingRuleTarget row : rows) {
                grouped.computeIfAbsent(row.getRuleId(), k -> new ArrayList<>()).add(row);
            }
        }
        return grouped;
    }

    private Map<Long, List<PricingRuleCondition>> groupConditions(List<Long> ruleIds) {
        List<PricingRuleCondition> rows = conditionMapper.selectList(
                new QueryWrapper<PricingRuleCondition>().in("rule_id", ruleIds));
        Map<Long, List<PricingRuleCondition>> grouped = new HashMap<>();
        if (rows != null) {
            for (PricingRuleCondition row : rows) {
                grouped.computeIfAbsent(row.getRuleId(), k -> new ArrayList<>()).add(row);
            }
        }
        return grouped;
    }

    /** 有效期窗口相交（null 视为正/负无穷）。 */
    private boolean windowsOverlap(PricingRule a, PricingRule b) {
        LocalDateTime aFrom = a.getEffectiveFrom();
        LocalDateTime aTo = a.getEffectiveTo();
        LocalDateTime bFrom = b.getEffectiveFrom();
        LocalDateTime bTo = b.getEffectiveTo();
        if (aFrom != null && bTo != null && aFrom.isAfter(bTo)) {
            return false;
        }
        return bFrom == null || aTo == null || !bFrom.isAfter(aTo);
    }

    /** 适用范围相交：任一方为通用（无目标）即算相交；否则需同类型同取值。 */
    private boolean targetsOverlap(List<PricingRuleTarget> a, List<PricingRuleTarget> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return true;
        }
        for (PricingRuleTarget x : a) {
            for (PricingRuleTarget y : b) {
                if (equalsIgnoreCase(x.getTargetType(), y.getTargetType())
                        && equalsIgnoreCase(trim(x.getTargetValue()), trim(y.getTargetValue()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 条件相交（保守口径）：任一方无条件即算相交；否则存在同字段条件即算相交。 */
    private boolean conditionsOverlap(List<PricingRuleCondition> a, List<PricingRuleCondition> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return true;
        }
        for (PricingRuleCondition x : a) {
            for (PricingRuleCondition y : b) {
                if (equalsIgnoreCase(x.getField(), y.getField())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean sameAction(PricingRule a, PricingRule b) {
        if (!equalsIgnoreCase(a.getActionType(), b.getActionType())) {
            return false;
        }
        BigDecimal av = a.getActionValue();
        BigDecimal bv = b.getActionValue();
        if (av == null && bv == null) {
            return true;
        }
        return av != null && bv != null && av.compareTo(bv) == 0;
    }

    private String formatValue(BigDecimal value) {
        return value == null ? "—" : value.stripTrailingZeros().toPlainString();
    }

    private String normalizeBiz(String bizType) {
        return bizType == null || bizType.isBlank() ? DEFAULT_BIZ : bizType.trim().toUpperCase();
    }

    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private boolean equalsIgnoreCase(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }
}
