package cn.aiedge.permission.service.impl;

import cn.aiedge.permission.dto.*;
import cn.aiedge.permission.entity.RecordRule;
import cn.aiedge.permission.mapper.RecordRuleMapper;
import cn.aiedge.permission.service.RecordRuleService;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RecordRuleServiceImpl implements RecordRuleService {

    /** 「启用中规则的模型名」缓存 TTL：与数据权限表缓存同量级，改配置后最多滞后这么久 */
    private static final long ENABLED_MODELS_CACHE_TTL_MS = 30_000L;

    private final RecordRuleMapper ruleMapper;

    /** 启用中规则的模型名快照（小写）。volatile：被拦截器多线程读，写后不再改内容 */
    private volatile Set<String> enabledModelsCache = Set.of();
    private volatile long enabledModelsExpireAt = 0L;
    /** 快照归属的租户：sys_record_rule 按租户隔离，缓存必须按租户区分，否则 A 租户先加载会让 B 租户的规则在 TTL 内不生效（漏过滤） */
    private volatile Long enabledModelsTenantId = null;

    /**
     * 加载启用模型集合的防重入闸。
     *
     * <p>本方法要查 {@code sys_record_rule}，而那条查询自己也会经过记录规则拦截器 —— 若不加锁，
     * 拦截器 → 本方法 → 拦截器 → 本方法 会无限递归（数据权限侧在 {@code sys_data_scope} 上
     * 实踩过 StackOverflowError）。加载中直接返回上一次快照。</p>
     */
    private final AtomicBoolean loadingEnabledModels = new AtomicBoolean(false);

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RecordRule createRule(RecordRuleCreateRequest request) {
        RecordRule rule = new RecordRule();
        rule.setRuleCode("RR" + IdUtil.fastSimpleUUID().substring(0, 8));
        rule.setRuleName(request.getRuleName());
        rule.setModelName(request.getModelName());
        rule.setDomain(request.getDomain());
        rule.setActive(request.getActive() != null ? request.getActive() : true);
        rule.setGlobal(request.getGlobal() != null ? request.getGlobal() : false);
        rule.setGroupId(request.getGroupId());
        rule.setUserId(request.getUserId());
        rule.setPermRead(request.getPermRead() != null && request.getPermRead() ? 1 : 0);
        rule.setPermWrite(request.getPermWrite() != null && request.getPermWrite() ? 1 : 0);
        rule.setPermCreate(request.getPermCreate() != null && request.getPermCreate() ? 1 : 0);
        rule.setPermDelete(request.getPermDelete() != null && request.getPermDelete() ? 1 : 0);
        rule.setDescription(request.getDescription());
        ruleMapper.insert(rule);
        invalidateEnabledModelsCache();
        return rule;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RecordRule updateRule(Long id, RecordRuleCreateRequest request) {
        RecordRule rule = ruleMapper.selectById(id);
        if (rule == null) {
            throw new RuntimeException("规则不存在: " + id);
        }
        rule.setRuleName(request.getRuleName());
        rule.setModelName(request.getModelName());
        rule.setDomain(request.getDomain());
        rule.setActive(request.getActive());
        rule.setGlobal(request.getGlobal());
        rule.setGroupId(request.getGroupId());
        rule.setUserId(request.getUserId());
        rule.setPermRead(request.getPermRead() != null && request.getPermRead() ? 1 : 0);
        rule.setPermWrite(request.getPermWrite() != null && request.getPermWrite() ? 1 : 0);
        rule.setPermCreate(request.getPermCreate() != null && request.getPermCreate() ? 1 : 0);
        rule.setPermDelete(request.getPermDelete() != null && request.getPermDelete() ? 1 : 0);
        rule.setDescription(request.getDescription());
        ruleMapper.updateById(rule);
        invalidateEnabledModelsCache();
        return rule;
    }

    @Override
    public RecordRule getRuleById(Long id) {
        return ruleMapper.selectById(id);
    }

    @Override
    public List<RecordRule> getRulesByModel(String modelName) {
        return ruleMapper.selectByModel(modelName);
    }

    @Override
    public List<RecordRule> getRulesByUser(Long userId) {
        return ruleMapper.selectByUser(userId);
    }

    @Override
    public List<RecordRule> getRulesByGroup(Long groupId) {
        return ruleMapper.selectByModelAndGroup(null, groupId);
    }

    @Override
    public Page<RecordRule> listRules(Integer page, Integer size, String modelName, Long userId, Long groupId) {
        Page<RecordRule> pageObj = new Page<>(page, size);
        LambdaQueryWrapper<RecordRule> wrapper = new LambdaQueryWrapper<>();
        if (StrUtil.isNotBlank(modelName)) {
            wrapper.eq(RecordRule::getModelName, modelName);
        }
        if (userId != null) {
            wrapper.eq(RecordRule::getUserId, userId);
        }
        if (groupId != null) {
            wrapper.eq(RecordRule::getGroupId, groupId);
        }
        wrapper.orderByDesc(RecordRule::getCreateTime).orderByDesc(RecordRule::getId);
        return ruleMapper.selectPage(pageObj, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRule(Long id) {
        ruleMapper.deleteById(id);
        invalidateEnabledModelsCache();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void activateRule(Long id) {
        RecordRule rule = ruleMapper.selectById(id);
        if (rule != null) {
            rule.setActive(true);
            ruleMapper.updateById(rule);
            invalidateEnabledModelsCache();
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deactivateRule(Long id) {
        RecordRule rule = ruleMapper.selectById(id);
        if (rule != null) {
            rule.setActive(false);
            ruleMapper.updateById(rule);
            invalidateEnabledModelsCache();
        }
    }

    /**
     * 装配某模型在某次操作下生效的 domain 过滤表达式。
     *
     * <p><b>组合语义对齐 Odoo {@code ir.rule._compute_domain}</b>（这是本方法 2026-09-27 修正的核心）：
     * <ul>
     *   <li><b>全局规则（{@code global = true}）取交集 AND</b> —— 它们的作用是「永远收窄」，
     *       不允许被任何更宽的组规则放宽。多公司隔离、跨租户禁看这类底线规则必须写成 global。</li>
     *   <li><b>组/用户规则取并集 OR</b> —— 用户命中任意一条即可访问，这是「可扩展」的那一半。</li>
     *   <li>两者再取交集：{@code AND(全局交集, OR(组并集))}。</li>
     * </ul>
     * 修正前把 global 也丢进同一个列表里做全 OR，后果是**一条限制性全局规则只会放宽访问**：
     * 用户命中的任何一条更宽的组规则都会让限制失效，且症状是「配了限制反而更多人能看」，
     * 静默、极难排查。</p>
     *
     * <p>无适用规则时返回 {@code null}（= 不注入、不限制），与 Odoo 一致：``ir.rule``
     * 只管「能访问哪些行」，「能不能做这个操作」由功能权限层（{@code @SaCheckPermission}）把关。</p>
     */
    @Override
    public String buildDomainFilter(String modelName, PermissionContext context) {
        List<RecordRule> applicable = loadApplicableRules(modelName, context);
        if (applicable.isEmpty()) {
            return null;
        }

        String globalDomain = joinDomains(
                applicable.stream().filter(RecordRuleServiceImpl::isGlobalRule).toList(), "&");
        String scopedDomain = joinDomains(
                applicable.stream().filter(r -> !isGlobalRule(r)).toList(), "|");

        if (globalDomain == null) {
            return scopedDomain;
        }
        if (scopedDomain == null) {
            return globalDomain;
        }
        return "[\"&\", " + globalDomain + ", " + scopedDomain + "]";
    }

    /**
     * 把多条规则的 domain 用前缀运算符（{@code &} 交集 / {@code |} 并集）折叠成一条 domain。
     *
     * <p>输出本身是合法 Odoo domain：{@code ["|", d1, d2, d3]} 由消费方
     * （{@code RecordRuleInterceptor#toExpression}）从左到右折叠为 {@code ((d1 OR d2) OR d3)}。</p>
     *
     * @return 折叠结果；无任何非空 domain 时返回 {@code null}
     */
    private static String joinDomains(List<RecordRule> rules, String operator) {
        List<String> domains = rules.stream()
                .map(RecordRule::getDomain)
                .filter(StrUtil::isNotBlank)
                .distinct()
                .toList();
        if (domains.isEmpty()) {
            return null;
        }
        if (domains.size() == 1) {
            return domains.get(0);
        }
        return "[\"" + operator + "\", " + String.join(", ", domains) + "]";
    }

    private static boolean isGlobalRule(RecordRule rule) {
        return Boolean.TRUE.equals(rule.getGlobal());
    }

    @Override
    public String buildDomainFilter(String modelName, String operation, Long userId, List<Long> groupIds) {
        if (StrUtil.isBlank(modelName)) {
            return null;
        }
        PermissionContext context = new PermissionContext();
        context.setModelName(modelName);
        context.setUserId(userId);
        context.setOperation(operation);
        if (groupIds != null) {
            // 复制一份：调用方（拦截器）传的是不可变集合，且本对象只读，避免共享可变引用
            context.setGroupIds(new ArrayList<>(groupIds));
        }
        return buildDomainFilter(modelName, context);
    }

    @Override
    public Set<String> getEnabledRecordRuleModels() {
        long now = System.currentTimeMillis();
        // 只读 Sa-Token 会话取租户，不查库（查库会经拦截器递归）；缓存按租户区分
        Long tenantId = cn.aiedge.base.config.MyBatisPlusConfig.getCurrentTenantIdValue();
        if (now < enabledModelsExpireAt && java.util.Objects.equals(tenantId, enabledModelsTenantId)) {
            return enabledModelsCache;
        }
        if (!loadingEnabledModels.compareAndSet(false, true)) {
            // 正在加载（多半是拦截器自己的查询触发的）→ 返回上一次快照，绝不递归
            return enabledModelsCache;
        }
        try {
            List<String> models = ruleMapper.selectActiveModelNames();
            enabledModelsCache = models == null ? Set.of() : models.stream()
                    .filter(StrUtil::isNotBlank)
                    .map(m -> m.trim().toLowerCase())
                    .collect(Collectors.toSet());
            enabledModelsTenantId = tenantId;
        } catch (Exception e) {
            // 加载失败**不清空**上一次快照：安全策略宁可沿用旧配置，也不因一次数据库抖动就整体放开过滤
            log.debug("加载「启用中记录规则的模型」失败，沿用上一次快照: {}", e.getMessage());
        } finally {
            enabledModelsExpireAt = now + ENABLED_MODELS_CACHE_TTL_MS;
            loadingEnabledModels.set(false);
        }
        return enabledModelsCache;
    }

    /** 规则发生增删改后让缓存立即失效，配置改动最多滞后一次查询 */
    private void invalidateEnabledModelsCache() {
        enabledModelsExpireAt = 0L;
    }

    /**
     * 逐记录评估是否可访问，与 {@link #buildDomainFilter} **同口径**：
     * 全局规则必须全部满足（AND），组/用户规则任一满足即可（OR）。
     */
    @Override
    public boolean checkRecordAccess(String modelName, Long recordId, String operation, PermissionContext context) {
        PermissionContext effective = context;
        if (effective == null) {
            effective = new PermissionContext();
        }
        if (StrUtil.isBlank(effective.getOperation())) {
            effective.setOperation(operation);
        }
        if (StrUtil.isBlank(effective.getModelName())) {
            effective.setModelName(modelName);
        }

        List<RecordRule> applicable = loadApplicableRules(modelName, effective);

        // 全局规则：全部必须通过（交集语义，任一条不满足即拒绝）
        for (RecordRule rule : applicable) {
            if (isGlobalRule(rule) && !matchesRule(rule, effective)) {
                return false;
            }
        }

        // 组/用户规则：任一条通过即可（并集语义）
        List<RecordRule> scoped = applicable.stream().filter(r -> !isGlobalRule(r)).toList();
        if (scoped.isEmpty()) {
            // 没有组规则 ⇒ 组这一半不构成限制；只剩全局规则的结果已经算完
            return true;
        }
        for (RecordRule rule : scoped) {
            if (matchesRule(rule, effective)) {
                return true;
            }
        }
        return false;
    }

    /** 单条规则是否满足：空 domain 表示「本条不限制」，恒通过 */
    private boolean matchesRule(RecordRule rule, PermissionContext context) {
        if (StrUtil.isBlank(rule.getDomain())) {
            return true;
        }
        return evaluateDomain(rule.getDomain(), context);
    }

    @Override
    public List<Long> filterRecords(String modelName, List<Long> recordIds, String operation, PermissionContext context) {
        return recordIds.stream()
                .filter(id -> checkRecordAccess(modelName, id, operation, context))
                .collect(Collectors.toList());
    }

    @Override
    public boolean evaluateDomain(String domain, PermissionContext context) {
        if (domain == null || domain.isEmpty()) {
            return true;
        }

        try {
            JSONArray domainArray = JSONUtil.parseArray(domain);
            return evaluateDomainArray(domainArray, context);
        } catch (Exception e) {
            log.warn("Domain评估失败: {}", domain, e);
            return false;
        }
    }

    /**
     * 取「对该模型、该用户、该操作」生效的全部规则。
     *
     * <p>三类来源（全局 / 用户 / 组）可能有重叠（同一规则既挂 {@code user_id} 又挂 {@code group_id}），
     * 按 id 去重；最后按操作的 {@code perm_*} 位过滤。</p>
     */
    private List<RecordRule> loadApplicableRules(String modelName, PermissionContext context) {
        if (StrUtil.isBlank(modelName) || context == null) {
            return List.of();
        }

        Map<Long, RecordRule> byId = new LinkedHashMap<>();
        addAll(byId, ruleMapper.selectGlobalRules(modelName));

        if (context.getUserId() != null) {
            addAll(byId, ruleMapper.selectByModelAndUser(modelName, context.getUserId()));
        }
        List<Long> groupIds = context.getGroupIds();
        if (groupIds != null && !groupIds.isEmpty()) {
            addAll(byId, ruleMapper.selectByModelAndGroups(modelName, groupIds));
        }

        return byId.values().stream()
                .filter(r -> hasPermission(r, context.getOperation()))
                .toList();
    }

    private static void addAll(Map<Long, RecordRule> byId, List<RecordRule> rules) {
        if (rules == null) {
            return;
        }
        for (RecordRule rule : rules) {
            if (rule != null && rule.getId() != null) {
                byId.putIfAbsent(rule.getId(), rule);
            }
        }
    }

    private boolean hasPermission(RecordRule rule, String operation) {
        // operation 缺失时按只读处理：宁可套上读限制，也不因为参数没传就整条规则失效
        String op = StrUtil.isBlank(operation) ? "read" : operation.trim().toLowerCase();
        return switch (op) {
            case "read" -> rule.getPermRead() != null && rule.getPermRead() == 1;
            case "write" -> rule.getPermWrite() != null && rule.getPermWrite() == 1;
            case "create" -> rule.getPermCreate() != null && rule.getPermCreate() == 1;
            case "delete" -> rule.getPermDelete() != null && rule.getPermDelete() == 1;
            default -> false;
        };
    }

    private boolean evaluateDomainArray(JSONArray domain, PermissionContext context) {
        if (domain.isEmpty()) {
            return true;
        }

        Object first = domain.get(0);
        if (first instanceof String) {
            String operator = (String) first;
            if ("|".equals(operator)) {
                return evaluateDomainArray((JSONArray) domain.get(1), context) ||
                       evaluateDomainArray((JSONArray) domain.get(2), context);
            } else if ("&".equals(operator)) {
                return evaluateDomainArray((JSONArray) domain.get(1), context) &&
                       evaluateDomainArray((JSONArray) domain.get(2), context);
            } else if ("!".equals(operator)) {
                return !evaluateDomainArray((JSONArray) domain.get(1), context);
            }
        }

        if (domain.size() >= 3) {
            String field = domain.getStr(0);
            String operator = domain.getStr(1);
            Object value = domain.get(2);

            Map<String, Object> recordData = context.getRecordData();
            if (recordData == null) {
                // 逐记录评估必须拿到记录数据；拿不到就判不出「满足」⇒ fail-closed
                return false;
            }
            Object fieldValue = recordData.get(field);
            return evaluateCondition(fieldValue, operator, value);
        }

        return true;
    }

    private boolean evaluateCondition(Object fieldValue, String operator, Object expectedValue) {
        if (fieldValue == null) {
            return "is null".equals(operator) || "=".equals(operator) && expectedValue == null;
        }

        switch (operator) {
            case "=":
                return fieldValue.equals(expectedValue);
            case "!=":
                return !fieldValue.equals(expectedValue);
            case ">":
                return compareNumbers(fieldValue, expectedValue) > 0;
            case "<":
                return compareNumbers(fieldValue, expectedValue) < 0;
            case ">=":
                return compareNumbers(fieldValue, expectedValue) >= 0;
            case "<=":
                return compareNumbers(fieldValue, expectedValue) <= 0;
            case "like":
                return fieldValue.toString().contains(expectedValue.toString());
            case "ilike":
                return fieldValue.toString().toLowerCase().contains(expectedValue.toString().toLowerCase());
            case "in":
                return JSONUtil.parseArray(expectedValue).contains(fieldValue);
            case "not in":
                return !JSONUtil.parseArray(expectedValue).contains(fieldValue);
            case "is not null":
                return fieldValue != null;
            default:
                return false;
        }
    }

    private int compareNumbers(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            double aVal = ((Number) a).doubleValue();
            double bVal = ((Number) b).doubleValue();
            return Double.compare(aVal, bVal);
        }
        return 0;
    }
}