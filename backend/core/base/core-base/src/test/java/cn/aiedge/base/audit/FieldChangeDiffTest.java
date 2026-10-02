package cn.aiedge.base.audit;

import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.base.service.SysOperLogService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 字段级变更留痕（审计 B5）的验证。
 *
 * <p>数据权限 / 审计这类东西写错不会抛异常，只会静默丢失凭证，所以必须有测试断言
 * 「改了金额/状态后确实能拿到 before/after」。</p>
 */
class FieldChangeDiffTest {

    private static final String[] FIELDS = {"status", "billAmount"};

    @Test
    @DisplayName("金额变更：差异 JSON 同时含 before/after")
    void amountChangeKeepsBeforeAndAfter() {
        SampleEntity before = new SampleEntity(0, new BigDecimal("100.00"));
        SampleEntity after = new SampleEntity(0, new BigDecimal("120.50"));

        String diff = FieldChangeDiff.diffJson(
                FieldChangeDiff.capture(before, FIELDS),
                FieldChangeDiff.capture(after, FIELDS), FIELDS);

        assertNotNull(diff);
        assertTrue(diff.contains("billAmount"), "应记录变更字段名: " + diff);
        assertTrue(diff.contains("\"before\":"), "应含变更前金额键: " + diff);
        assertTrue(diff.contains("\"after\":"), "应含变更后金额键: " + diff);
        // JSONUtil 会把 BigDecimal 归一化成 JSON 数字（100.00 → 100），故只断言数值内容
        assertTrue(diff.contains("100"), "应含变更前金额: " + diff);
        assertTrue(diff.contains("120.5"), "应含变更后金额: " + diff);
        assertTrue(!diff.contains("status"), "未变更的 status 不应出现: " + diff);
    }

    @Test
    @DisplayName("状态变更：差异 JSON 含 before/after")
    void statusChangeKeepsBeforeAndAfter() {
        SampleEntity before = new SampleEntity(0, new BigDecimal("100.00"));
        SampleEntity after = new SampleEntity(1, new BigDecimal("100.00"));

        String diff = FieldChangeDiff.diffJson(
                FieldChangeDiff.capture(before, FIELDS),
                FieldChangeDiff.capture(after, FIELDS), FIELDS);

        assertNotNull(diff);
        assertTrue(diff.contains("status"), diff);
        assertTrue(diff.contains("\"before\":0"), diff);
        assertTrue(diff.contains("\"after\":1"), diff);
    }

    @Test
    @DisplayName("金额只是精度不同（100.0 vs 100.00）：不算变更，返回 null（避免噪声凭证）")
    void scaleOnlyDifferenceIsNotAChange() {
        SampleEntity before = new SampleEntity(1, new BigDecimal("100.0"));
        SampleEntity after = new SampleEntity(1, new BigDecimal("100.00"));

        assertNull(FieldChangeDiff.diffJson(
                FieldChangeDiff.capture(before, FIELDS),
                FieldChangeDiff.capture(after, FIELDS), FIELDS));
    }

    @Test
    @DisplayName("记录器：无差异时不落库")
    void recorderSkipsWhenNoDiff() {
        SysOperLogService operLogService = mock(SysOperLogService.class);
        FieldChangeAuditRecorder recorder = new FieldChangeAuditRecorder(operLogService, mock(SecurityContext.class));

        recorder.recordFieldChange("销售订单", "修改", "m", "erp_sale_order", "1", null);

        verify(operLogService, never()).recordLogAsync(any());
    }

    @Test
    @DisplayName("记录器：有差异时把 before/after 写进 sys_oper_log.diff_data（含操作者）")
    void recorderWritesDiffData() {
        SysOperLogService operLogService = mock(SysOperLogService.class);
        SecurityContext securityContext = mock(SecurityContext.class);
        when(securityContext.getCurrentTenantId()).thenReturn(7L);
        when(securityContext.getCurrentUserId()).thenReturn(99L);
        when(securityContext.getCurrentUsername()).thenReturn("tester");

        FieldChangeAuditRecorder recorder = new FieldChangeAuditRecorder(operLogService, securityContext);
        String diff = "{\"billAmount\":{\"before\":100.00,\"after\":120.50}}";

        recorder.recordFieldChange("销售订单", "修改", "SaleOrderServiceImpl.updateOrder",
                "erp_sale_order", "123", diff);

        ArgumentCaptor<SysOperLog> captor = ArgumentCaptor.forClass(SysOperLog.class);
        verify(operLogService, times(1)).recordLogAsync(captor.capture());
        SysOperLog saved = captor.getValue();
        assertEquals(diff, saved.getDiffData());
        assertEquals("销售订单", saved.getModule());
        assertEquals("修改", saved.getAction());
        assertEquals(Long.valueOf(7L), saved.getTenantId());
        assertEquals(Long.valueOf(99L), saved.getUserId());
        assertEquals("tester", saved.getUsername());
        assertTrue(saved.getRequestParams().contains("erp_sale_order"), saved.getRequestParams());
        assertTrue(saved.getRequestParams().contains("123"), saved.getRequestParams());
    }

    /** 简单实体：BeanUtil 走 getter 取属性 */
    static class SampleEntity {
        private Integer status;
        private BigDecimal billAmount;

        SampleEntity(Integer status, BigDecimal billAmount) {
            this.status = status;
            this.billAmount = billAmount;
        }

        public Integer getStatus() {
            return status;
        }

        public BigDecimal getBillAmount() {
            return billAmount;
        }
    }
}
