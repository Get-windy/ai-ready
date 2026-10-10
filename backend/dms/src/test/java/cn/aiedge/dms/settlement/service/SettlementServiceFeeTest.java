package cn.aiedge.dms.settlement.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.dms.channel.mapper.DmsChannelMapper;
import cn.aiedge.dms.config.service.ConfigService;
import cn.aiedge.dms.event.mapper.DmsEventOutboxMapper;
import cn.aiedge.dms.payment.mapper.DmsPaymentMapper;
import cn.aiedge.dms.settlement.entity.DmsSettlementRule;
import cn.aiedge.dms.settlement.mapper.DmsSettlementItemMapper;
import cn.aiedge.dms.settlement.mapper.DmsSettlementMapper;
import cn.aiedge.dms.sign.entity.DmsSign;
import cn.aiedge.dms.sign.mapper.DmsSignMapper;
import cn.aiedge.dms.task.entity.DmsTask;
import cn.aiedge.dms.task.mapper.DmsTaskMapper;
import cn.aiedge.erp.finance.mapper.VoucherItemMapper;
import cn.aiedge.erp.finance.service.BusinessAccountingService;
import cn.aiedge.erp.finance.service.PayableService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 单任务算费单元测试（{@link SettlementService#calculateDeliveryFee}）。
 *
 * <p>覆盖金额计算的几处易错口径：计价方式（按单/按距离/按重量/组合）、免费里程、
 * 里程兜底、夜间附加、加急附加，以及<b>部分签收按实收/应收折算（起步价全收）</b>、
 * <b>拒收不计费</b>、<b>审核驳回视为有效按 1 计</b>。任何一处折算写错都会算错钱，用例即红。</p>
 */
@ExtendWith(MockitoExtension.class)
class SettlementServiceFeeTest {

    @Mock private DmsTaskMapper taskMapper;
    @Mock private DmsEventOutboxMapper eventOutboxMapper;
    @Mock private DmsSettlementMapper settlementMapper;
    @Mock private DmsSettlementItemMapper settlementItemMapper;
    @Mock private DmsSignMapper signMapper;
    @Mock private DmsChannelMapper channelMapper;
    @Mock private DmsPaymentMapper paymentMapper;
    @Mock private ConfigService configService;
    @Mock private SettlementRuleService ruleService;
    @Mock private BusinessAccountingService businessAccountingService;
    @Mock private VoucherItemMapper voucherItemMapper;
    @Mock private PayableService payableService;

    @InjectMocks
    private SettlementService settlementService;

    /** 按距离计费：起步 5 元、免费里程 0、每公里 2 元、夜间系数 1.5、加急 10 元。 */
    private static DmsSettlementRule distanceRule() {
        DmsSettlementRule r = new DmsSettlementRule();
        r.setId(1L);
        r.setRuleName("按距离");
        r.setBillingType(2);
        r.setBaseFee(new BigDecimal("5.00"));
        r.setFreeDistanceKm(BigDecimal.ZERO);
        r.setPerKmRate(new BigDecimal("2.00"));
        r.setPerKgRate(BigDecimal.ZERO);
        r.setTimeSurchargeRate(new BigDecimal("1.50"));
        r.setUrgentSurcharge(new BigDecimal("10.00"));
        return r;
    }

    private static DmsTask task() {
        DmsTask t = new DmsTask();
        t.setId(1L);
        t.setRiderId(7L);
        t.setTaskNo("T001");
        t.setEstimatedDistance(new BigDecimal("10"));
        return t;
    }

    private Map<String, Object> feeOf(DmsTask task, DmsSettlementRule rule, DmsSign sign) {
        when(taskMapper.selectById(1L)).thenReturn(task);
        when(ruleService.match(any(), any(), any())).thenReturn(rule);
        when(signMapper.selectOne(any())).thenReturn(sign);
        return settlementService.calculateDeliveryFee(1L);
    }

    private static void assertAmount(String expected, Object actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo((BigDecimal) actual),
                "期望 " + expected + "，实际 " + actual);
    }

    @Test
    @DisplayName("任务不存在：抛 not found")
    void taskNotFound() {
        when(taskMapper.selectById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> settlementService.calculateDeliveryFee(1L));
    }

    @Test
    @DisplayName("按距离计费：起步价 + 里程费 = 5 + 10×2 = 25")
    void distanceBilling() {
        Map<String, Object> fee = feeOf(task(), distanceRule(), null);
        assertAmount("25.00", fee.get("totalFee"));
        assertAmount("20.00", fee.get("mileageFee"));
        assertAmount("5.00", fee.get("baseFee"));
    }

    @Test
    @DisplayName("未填里程：按兜底 10km 计费，不产生 0 元单")
    void fallbackDistance() {
        DmsTask t = task();
        t.setEstimatedDistance(null);
        Map<String, Object> fee = feeOf(t, distanceRule(), null);
        assertAmount("10", fee.get("distanceKm"));
        assertAmount("25.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("免费里程先从可计费里程中扣除：10-3=7km → 5 + 7×2 = 19")
    void freeDistanceDeducted() {
        DmsSettlementRule r = distanceRule();
        r.setFreeDistanceKm(new BigDecimal("3"));
        Map<String, Object> fee = feeOf(task(), r, null);
        assertAmount("14.00", fee.get("mileageFee"));
        assertAmount("19.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("部分签收：起步价全收，里程费按 实收/应收 折算（5/10 → 半价）")
    void partialSignProratesMileageButKeepsBaseFee() {
        DmsSign sign = new DmsSign();
        sign.setSignType(2);
        sign.setActualQuantity(new BigDecimal("5"));
        sign.setPlannedQuantity(new BigDecimal("10"));
        Map<String, Object> fee = feeOf(task(), distanceRule(), sign);
        assertAmount("0.5", fee.get("billingRatio"));
        assertAmount("5.00", fee.get("baseFee"));
        assertAmount("10.00", fee.get("mileageFee"));
        assertAmount("15.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("拒收：整单不计费（费率系数 0）")
    void rejectSignNotCharged() {
        DmsSign sign = new DmsSign();
        sign.setSignType(3);
        Map<String, Object> fee = feeOf(task(), distanceRule(), sign);
        assertAmount("0", fee.get("billingRatio"));
        assertAmount("0.00", fee.get("totalFee"));
        assertAmount("0.00", fee.get("baseFee"));
    }

    @Test
    @DisplayName("审核驳回视为有效签收：即使签收类型为拒收也按系数 1 计费")
    void auditRejectedTreatedAsValid() {
        DmsSign sign = new DmsSign();
        sign.setSignType(3);
        sign.setAuditStatus(2); // 审核驳回
        Map<String, Object> fee = feeOf(task(), distanceRule(), sign);
        assertAmount("1", fee.get("billingRatio"));
        assertAmount("25.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("夜间时段（22:00-06:00）附加：起步价 × 夜间系数 = 5×1.5=7.5")
    void nightSurcharge() {
        DmsTask t = task();
        t.setDispatchTime(LocalDateTime.of(2026, 1, 1, 23, 0));
        Map<String, Object> fee = feeOf(t, distanceRule(), null);
        assertAmount("7.50", fee.get("timeSurcharge"));
        assertAmount("32.50", fee.get("totalFee"));
    }

    @Test
    @DisplayName("加急任务（priority>=2）：加急附加费计入总额")
    void urgentSurcharge() {
        DmsTask t = task();
        t.setPriority(2);
        Map<String, Object> fee = feeOf(t, distanceRule(), null);
        assertAmount("10.00", fee.get("urgentSurcharge"));
        assertAmount("35.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("按重量计费：里程费不计，仅 起步价 + 重量费（4kg×1.5=6）")
    void weightBilling() {
        DmsSettlementRule r = distanceRule();
        r.setBillingType(3);
        r.setPerKgRate(new BigDecimal("1.50"));
        DmsTask t = task();
        t.setTotalWeight(new BigDecimal("4"));
        Map<String, Object> fee = feeOf(t, r, null);
        assertAmount("0.00", fee.get("mileageFee"));
        assertAmount("6.00", fee.get("weightFee"));
        assertAmount("11.00", fee.get("totalFee"));
    }

    @Test
    @DisplayName("组合计费：里程费与重量费同时计入")
    void combinedBilling() {
        DmsSettlementRule r = distanceRule();
        r.setBillingType(4);
        r.setPerKgRate(new BigDecimal("1.50"));
        DmsTask t = task();
        t.setTotalWeight(new BigDecimal("4"));
        Map<String, Object> fee = feeOf(t, r, null);
        assertAmount("20.00", fee.get("mileageFee"));
        assertAmount("6.00", fee.get("weightFee"));
        assertAmount("31.00", fee.get("totalFee"));
    }
}
