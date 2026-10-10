package cn.aiedge.erp.pricing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.pricing.dto.PricingRuleSaveRequest;
import cn.aiedge.erp.pricing.engine.PricingRuleCache;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.entity.PricingRuleCondition;
import cn.aiedge.erp.pricing.entity.PricingRuleTarget;
import cn.aiedge.erp.pricing.mapper.PricingRuleConditionMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleTargetMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规则维护：缓存失效、动作校验、冲突预检（警告不阻断）。
 */
@ExtendWith(MockitoExtension.class)
class PricingRuleServiceImplTest {

    private static final Long TENANT = 1L;

    @Mock
    private PricingRuleMapper ruleMapper;
    @Mock
    private PricingRuleTargetMapper targetMapper;
    @Mock
    private PricingRuleConditionMapper conditionMapper;
    @Mock
    private PricingRuleCache ruleCache;

    private PricingRuleServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PricingRuleServiceImpl(ruleMapper, targetMapper, conditionMapper, ruleCache);
    }

    private PricingRule rule(String actionType, String actionValue) {
        return new PricingRule().setCode("C1").setName("规则一").setBizType("SALE")
                .setActionType(actionType).setActionValue(new BigDecimal(actionValue));
    }

    private PricingRuleSaveRequest request(PricingRule rule) {
        PricingRuleSaveRequest req = new PricingRuleSaveRequest();
        req.setRule(rule);
        req.setTargets(List.of(new PricingRuleTarget().setTargetType("CUSTOMER").setTargetValue("7")));
        req.setConditions(List.of(new PricingRuleCondition().setField("QTY").setOperator(">=").setValue("10")));
        return req;
    }

    @Test
    @DisplayName("新增规则：落库 + 子表替换 + 缓存失效")
    void shouldSaveNewRuleAndEvictCache() {
        PricingRule rule = rule("FIXED_PRICE", "80");

        service.save(TENANT, request(rule));

        verify(ruleMapper).insert(rule);
        assertThat(rule.getBizType()).isEqualTo("SALE");
        assertThat(rule.getStatus()).isEqualTo(1);

        ArgumentCaptor<PricingRuleTarget> target = ArgumentCaptor.forClass(PricingRuleTarget.class);
        verify(targetMapper).insert(target.capture());
        assertThat(target.getValue().getTenantId()).isEqualTo(TENANT);

        ArgumentCaptor<PricingRuleCondition> condition = ArgumentCaptor.forClass(PricingRuleCondition.class);
        verify(conditionMapper).insert(condition.capture());
        assertThat(condition.getValue().getField()).isEqualTo("QTY");

        verify(ruleCache).evict(TENANT, "SALE");
    }

    @Test
    @DisplayName("动作类型非法：拒绝保存")
    void shouldRejectInvalidActionType() {
        PricingRule rule = rule("EXPRESSION", "1");

        assertThatThrownBy(() -> service.save(TENANT, request(rule)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("删除规则：逻辑删除主表与子表 + 缓存失效")
    void shouldDeleteRuleAndEvictCache() {
        when(ruleMapper.selectById(9L)).thenReturn(new PricingRule().setId(9L).setBizType("SALE"));

        service.delete(TENANT, 9L);

        verify(ruleMapper).deleteById(9L);
        verify(targetMapper).delete(any());
        verify(conditionMapper).delete(any());
        verify(ruleCache).evict(TENANT, "SALE");
    }

    @Test
    @DisplayName("冲突预检：范围重叠且动作不同 -> 给出警告（不阻断）")
    void shouldWarnOnOverlapWithDifferentAction() {
        PricingRule existing = new PricingRule().setId(9L).setCode("OLD").setName("旧规则")
                .setBizType("SALE").setStatus(1).setActionType("FIXED_PRICE").setActionValue(new BigDecimal("100"));
        when(ruleMapper.selectList(any())).thenReturn(List.of(existing));

        List<String> warnings = service.checkConflict(TENANT, request(rule("DISCOUNT_RATE", "5")));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0)).contains("OLD").contains("警告不阻断保存");
    }

    @Test
    @DisplayName("冲突预检：动作相同 -> 无警告")
    void shouldNotWarnWhenActionSame() {
        PricingRule existing = new PricingRule().setId(9L).setCode("OLD").setName("旧规则")
                .setBizType("SALE").setStatus(1).setActionType("FIXED_PRICE").setActionValue(new BigDecimal("100"));
        when(ruleMapper.selectList(any())).thenReturn(List.of(existing));

        List<String> warnings = service.checkConflict(TENANT, request(rule("FIXED_PRICE", "100")));

        assertThat(warnings).isEmpty();
    }

    @Test
    @DisplayName("冲突预检：范围不相交 -> 无警告")
    void shouldNotWarnWhenTargetsDisjoint() {
        PricingRule existing = new PricingRule().setId(9L).setCode("OLD").setName("旧规则")
                .setBizType("SALE").setStatus(1).setActionType("FIXED_PRICE").setActionValue(new BigDecimal("100"));
        when(ruleMapper.selectList(any())).thenReturn(List.of(existing));
        when(targetMapper.selectList(any())).thenReturn(List.of(
                new PricingRuleTarget().setRuleId(9L).setTargetType("CUSTOMER").setTargetValue("8")));

        List<String> warnings = service.checkConflict(TENANT, request(rule("DISCOUNT_RATE", "5")));

        assertThat(warnings).isEmpty();
    }
}
