package cn.aiedge.crm.marketing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.crm.marketing.entity.MarketingCampaign;
import cn.aiedge.crm.marketing.enums.CampaignStatus;
import cn.aiedge.crm.marketing.mapper.MarketingCampaignMapper;
import cn.aiedge.crm.marketing.mapper.MarketingExecutionMapper;
import cn.aiedge.crm.marketing.mapper.MarketingTargetMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 营销活动服务单元测试：ROI / 转化率计算 + 状态机。
 *
 * <p>ROI = (收入-成本)/成本×100，转化率与响应率为整数百分比且分母为 0 时返回 0；
 * 状态只能按 草稿→待审批→已审批→已排期→进行中(可暂停/恢复) 流转。算错或漏掉前置校验即变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class MarketingCampaignServiceImplTest {

    @Mock private MarketingCampaignMapper campaignMapper;
    @Mock private MarketingTargetMapper targetMapper;
    @Mock private MarketingExecutionMapper executionMapper;
    @Mock private BizNumberGeneratorService bizNumberGeneratorService;

    @InjectMocks
    private MarketingCampaignServiceImpl campaignService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(campaignService, "baseMapper", campaignMapper);
    }

    private static MarketingCampaign campaign(int status) {
        MarketingCampaign c = new MarketingCampaign();
        c.setId(1L);
        c.setTenantId(1L);
        c.setCampaignCode("MK001");
        c.setStatus(status);
        c.setRoi(0);
        return c;
    }

    // ══════════════ ROI / 比率 ══════════════

    @Test
    @DisplayName("ROI：(1500-1000)/1000×100 = 50")
    void roiPositive() {
        MarketingCampaign c = campaign(CampaignStatus.RUNNING.getCode());
        c.setActualCost(new BigDecimal("1000"));
        c.setActualRevenue(new BigDecimal("1500"));
        when(campaignMapper.selectById(1L)).thenReturn(c);

        MarketingCampaign r = campaignService.calculateROI(1L);

        assertEquals(50, r.getRoi());
        verify(campaignMapper).updateById(c);
    }

    @Test
    @DisplayName("ROI：亏损为负值 (-50)")
    void roiNegative() {
        MarketingCampaign c = campaign(CampaignStatus.RUNNING.getCode());
        c.setActualCost(new BigDecimal("100"));
        c.setActualRevenue(new BigDecimal("50"));
        when(campaignMapper.selectById(1L)).thenReturn(c);

        assertEquals(-50, campaignService.calculateROI(1L).getRoi());
    }

    @Test
    @DisplayName("ROI：成本为 0 时不计算（分母保护），保持原值")
    void roiZeroCostGuarded() {
        MarketingCampaign c = campaign(CampaignStatus.RUNNING.getCode());
        c.setActualCost(BigDecimal.ZERO);
        c.setActualRevenue(new BigDecimal("500"));
        c.setRoi(7);
        when(campaignMapper.selectById(1L)).thenReturn(c);

        assertEquals(7, campaignService.calculateROI(1L).getRoi(), "成本为 0 不得改写 ROI");
    }

    @Test
    @DisplayName("响应率：50/200 = 25（整数百分比）")
    void responseRate() {
        when(targetMapper.countByCampaignId(1L)).thenReturn(200);
        when(targetMapper.countRespondedByCampaignId(1L)).thenReturn(50);
        assertEquals(25, campaignService.calculateResponseRate(1L));
    }

    @Test
    @DisplayName("响应率：无目标客户时返回 0（分母保护）")
    void responseRateZeroTotal() {
        when(targetMapper.countByCampaignId(1L)).thenReturn(0);
        when(targetMapper.countRespondedByCampaignId(1L)).thenReturn(0);
        assertEquals(0, campaignService.calculateResponseRate(1L));
    }

    @Test
    @DisplayName("转化率：20/100 = 20")
    void conversionRate() {
        when(targetMapper.countByCampaignId(1L)).thenReturn(100);
        when(targetMapper.countConvertedByCampaignId(1L)).thenReturn(20);
        assertEquals(20, campaignService.calculateConversionRate(1L));
    }

    // ══════════════ 状态机 ══════════════

    @Test
    @DisplayName("启动：已排期→进行中")
    void startFromScheduled() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.SCHEDULED.getCode()));
        assertEquals(CampaignStatus.RUNNING.getCode(), campaignService.start(1L).getStatus());
    }

    @Test
    @DisplayName("恢复：已暂停→进行中")
    void resumeFromPaused() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.PAUSED.getCode()));
        assertEquals(CampaignStatus.RUNNING.getCode(), campaignService.resume(1L).getStatus());
    }

    @Test
    @DisplayName("启动：草稿不可直接启动")
    void startRejectsDraft() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.DRAFT.getCode()));
        assertThrows(BusinessException.class, () -> campaignService.start(1L));
    }

    @Test
    @DisplayName("取消：已完成的营销活动不能取消")
    void cancelRejectsCompleted() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.COMPLETED.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> campaignService.cancel(1L, "不做了"));
        assertTrue(ex.getMessage().contains("不能取消"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("取消：进行中可取消")
    void cancelFromRunning() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.RUNNING.getCode()));
        assertEquals(CampaignStatus.CANCELLED.getCode(), campaignService.cancel(1L, "不做了").getStatus());
    }

    @Test
    @DisplayName("完成：置已完成并刷新 ROI")
    void completeSetsStatusAndRoi() {
        MarketingCampaign c = campaign(CampaignStatus.RUNNING.getCode());
        c.setActualCost(new BigDecimal("100"));
        c.setActualRevenue(new BigDecimal("300"));
        when(campaignMapper.selectById(1L)).thenReturn(c);

        MarketingCampaign r = campaignService.complete(1L);

        assertEquals(CampaignStatus.COMPLETED.getCode(), r.getStatus());
        assertEquals(200, r.getRoi(), "完成时应同步刷新 ROI：(300-100)/100×100=200");
    }

    @Test
    @DisplayName("审批：待审批→已审批")
    void approveFromPending() {
        when(campaignMapper.selectById(1L)).thenReturn(campaign(CampaignStatus.PENDING_APPROVAL.getCode()));
        MarketingCampaign r = campaignService.approve(1L, 9L, "同意");
        assertEquals(CampaignStatus.APPROVED.getCode(), r.getStatus());
        assertEquals(9L, r.getApprovedBy());
    }
}
