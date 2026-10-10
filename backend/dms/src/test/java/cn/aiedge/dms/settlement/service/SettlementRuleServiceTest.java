package cn.aiedge.dms.settlement.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.dms.settlement.entity.DmsSettlementRule;
import cn.aiedge.dms.settlement.mapper.DmsSettlementRuleMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 计费规则匹配/校验单元测试（{@link SettlementRuleService#match} 与 create 归一化）。
 *
 * <p>匹配是按「结算对象 × 渠道/线路 × 生效期 × 优先级」选出一条规则来算费；排序规则写错
 * （例如优先级方向反了、渠道特定规则没被优先）会直接算错钱，所以这里逐条钉死。</p>
 */
@ExtendWith(MockitoExtension.class)
class SettlementRuleServiceTest {

    @Mock
    private DmsSettlementRuleMapper ruleMapper;

    @InjectMocks
    private SettlementRuleService ruleService;

    private static DmsSettlementRule rule(Long id, Integer priority, Integer targetType,
                                          Long channelId, Long routeId) {
        DmsSettlementRule r = new DmsSettlementRule();
        r.setId(id);
        r.setRuleName("规则" + id);
        r.setRuleCode("JSR00" + id);
        r.setStatus(1);
        r.setPriority(priority);
        r.setTargetType(targetType);
        r.setChannelId(channelId);
        r.setRouteId(routeId);
        return r;
    }

    private DmsSettlementRule match(List<DmsSettlementRule> all, Integer targetType, Long channelId, Long routeId) {
        when(ruleMapper.selectList(any())).thenReturn(all);
        return ruleService.match(targetType, channelId, routeId);
    }

    @Test
    @DisplayName("无候选规则：返回 null（由调用方回落全局缺省费率）")
    void noCandidateReturnsNull() {
        assertNull(match(List.of(), 1, null, null));
    }

    @Test
    @DisplayName("优先级升序：数字小的优先")
    void picksLowestPriority() {
        DmsSettlementRule low = rule(1L, 10, 1, null, null);
        DmsSettlementRule high = rule(2L, 5, 1, null, null);
        assertSame(high, match(List.of(low, high), 1, null, null));
    }

    @Test
    @DisplayName("未设优先级按 100 处理，指定优先级的规则胜出")
    void nullPriorityTreatedAs100() {
        DmsSettlementRule noPriority = rule(1L, null, 1, null, null);
        DmsSettlementRule p50 = rule(2L, 50, 1, null, null);
        assertSame(p50, match(List.of(noPriority, p50), 1, null, null));
    }

    @Test
    @DisplayName("同优先级下：指定渠道的规则优先于不指定渠道者")
    void channelSpecificWinsOnTie() {
        DmsSettlementRule generic = rule(1L, 1, 1, null, null);
        DmsSettlementRule channel = rule(2L, 1, 1, 9L, null);
        assertSame(channel, match(List.of(generic, channel), 1, 9L, null));
    }

    @Test
    @DisplayName("同优先级下：指定线路的规则优先于不指定线路者")
    void routeSpecificWinsOnTie() {
        DmsSettlementRule generic = rule(1L, 1, 1, null, null);
        DmsSettlementRule route = rule(2L, 1, 1, null, 3L);
        assertSame(route, match(List.of(generic, route), 1, null, 3L));
    }

    @Test
    @DisplayName("结算对象类型不符：筛除")
    void filtersWrongTargetType() {
        assertNull(match(List.of(rule(1L, 1, 2, null, null)), 1, null, null));
    }

    @Test
    @DisplayName("渠道特定规则不匹配「未指定渠道」的请求：筛除")
    void channelSpecificNotMatchedWhenRequestHasNoChannel() {
        assertNull(match(List.of(rule(1L, 1, 1, 9L, null)), 1, null, null));
    }

    @Test
    @DisplayName("生效期：未开始或已结束的规则不参与匹配")
    void filtersOutOfEffectivity() {
        DmsSettlementRule future = rule(1L, 1, 1, null, null);
        future.setEffectiveStart(LocalDate.now().plusDays(1));
        DmsSettlementRule past = rule(2L, 1, 1, null, null);
        past.setEffectiveEnd(LocalDate.now().minusDays(1));
        assertNull(match(List.of(future, past), 1, null, null));
    }

    @Test
    @DisplayName("新增规则：名称必填，未填项按缺省归一化（targetType=1 / billingType=2 / priority=100）")
    void createNormalizesDefaults() {
        DmsSettlementRule input = new DmsSettlementRule();
        input.setRuleName("新规则");
        lenient().when(ruleMapper.selectOne(any())).thenReturn(null); // nextCode 无历史
        lenient().when(ruleMapper.selectCount(any())).thenReturn(0L);

        DmsSettlementRule saved = ruleService.create(input);

        ArgumentCaptor<DmsSettlementRule> captor = ArgumentCaptor.forClass(DmsSettlementRule.class);
        verify(ruleMapper).insert(captor.capture());
        DmsSettlementRule row = captor.getValue();
        assertEquals(1, row.getTargetType());
        assertEquals(2, row.getBillingType());
        assertEquals(1, row.getSettleCycle());
        assertEquals(100, row.getPriority());
        assertEquals(1, row.getStatus());
        assertEquals(0, row.getBaseFee().compareTo(BigDecimal.ZERO));
        assertEquals("JSR001", row.getRuleCode());
        assertEquals("JSR001", saved.getRuleCode());
    }

    @Test
    @DisplayName("新增规则：名称为空直接拒绝")
    void createRejectsBlankName() {
        DmsSettlementRule input = new DmsSettlementRule();
        BusinessException ex = assertThrows(BusinessException.class, () -> ruleService.create(input));
        assertTrue(ex.getMessage().contains("规则名称"));
    }

    @Test
    @DisplayName("生效期倒挂：开始晚于结束直接拒绝")
    void createRejectsInvertedEffectivity() {
        DmsSettlementRule input = new DmsSettlementRule();
        input.setRuleName("倒挂规则");
        input.setEffectiveStart(LocalDate.now().plusDays(5));
        input.setEffectiveEnd(LocalDate.now());
        BusinessException ex = assertThrows(BusinessException.class, () -> ruleService.create(input));
        assertTrue(ex.getMessage().contains("生效开始日期"));
    }

    @Test
    @DisplayName("启停：status 传 null 时按当前状态取反（1→0）")
    void updateStatusTogglesWhenNull() {
        DmsSettlementRule exist = rule(1L, 100, 1, null, null);
        exist.setStatus(1);
        when(ruleMapper.selectById(1L)).thenReturn(exist);

        DmsSettlementRule result = ruleService.updateStatus(1L, null);

        assertEquals(0, result.getStatus());
        verify(ruleMapper).updateById(exist);
    }
}
