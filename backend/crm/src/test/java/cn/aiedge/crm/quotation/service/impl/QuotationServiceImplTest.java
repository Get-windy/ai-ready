package cn.aiedge.crm.quotation.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.crm.customer.service.CustomerService;
import cn.aiedge.crm.quotation.entity.Quotation;
import cn.aiedge.crm.quotation.entity.QuotationItem;
import cn.aiedge.crm.quotation.enums.QuotationStatus;
import cn.aiedge.crm.quotation.mapper.QuotationItemMapper;
import cn.aiedge.crm.quotation.mapper.QuotationMapper;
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
 * 报价单服务单元测试：明细金额计算 + 状态机。
 *
 * <p>金额与状态迁移是 CRM 的核心契约：<b>行金额 = 数量×单价；折扣与税额按折后价计</b>，
 * 且状态只能按 草稿→待审批→已审批→已发送→已接受/拒绝→已转订单 单向流转。
 * 把折算公式或任一状态前置校验改坏，本组用例即变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class QuotationServiceImplTest {

    @Mock private QuotationMapper quotationMapper;
    @Mock private QuotationItemMapper quotationItemMapper;
    @Mock private BizNumberGeneratorService bizNumberGeneratorService;
    @Mock private CustomerService customerService;

    @InjectMocks
    private QuotationServiceImpl quotationService;

    @BeforeEach
    void setUp() {
        // ServiceImpl 的 getById/updateById 走父类 baseMapper，@InjectMocks 不注入，需手工塞入
        ReflectionTestUtils.setField(quotationService, "baseMapper", quotationMapper);
    }

    private static Quotation quotation(int status) {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setTenantId(1L);
        q.setQuotationNo("QT001");
        q.setStatus(status);
        return q;
    }

    private static QuotationItem item(String qty, String price, String discountRate, String taxRate) {
        QuotationItem i = new QuotationItem();
        i.setQuantity(qty == null ? null : new BigDecimal(qty));
        i.setUnitPrice(price == null ? null : new BigDecimal(price));
        i.setDiscountRate(discountRate == null ? null : new BigDecimal(discountRate));
        i.setTaxRate(taxRate == null ? null : new BigDecimal(taxRate));
        return i;
    }

    // ══════════════ 金额计算 ══════════════

    @Test
    @DisplayName("行金额：3×10=30，折扣 10% → 3，折后 27，税 13% → 3.51，行合计 30.51")
    void calculatesLineAmountWithDiscountAndTax() {
        QuotationItem i = item("3", "10", "10", "13");
        BigDecimal total = quotationService.calculateLineAmount(i);
        assertEquals(0, new BigDecimal("30.00").compareTo(i.getLineAmount()));
        assertEquals(0, new BigDecimal("3.00").compareTo(i.getDiscountAmount()));
        assertEquals(0, new BigDecimal("3.51").compareTo(i.getTaxAmount()), "税应按折后价计");
        assertEquals(0, new BigDecimal("30.51").compareTo(total));
        assertEquals(0, new BigDecimal("30.51").compareTo(i.getLineTotal()));
    }

    @Test
    @DisplayName("空数量/单价/税率按 0 处理，不抛异常")
    void nullFieldsBecomeZero() {
        QuotationItem i = item(null, null, null, null);
        BigDecimal total = quotationService.calculateLineAmount(i);
        assertEquals(0, BigDecimal.ZERO.compareTo(total));
        assertEquals(0, BigDecimal.ZERO.compareTo(i.getLineAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(i.getDiscountAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(i.getTaxAmount()));
    }

    @Test
    @DisplayName("金额四舍五入采用 HALF_UP：1×0.005 → 0.01")
    void lineAmountRoundsHalfUp() {
        QuotationItem i = item("1", "0.005", null, null);
        quotationService.calculateLineAmount(i);
        assertEquals(0, new BigDecimal("0.01").compareTo(i.getLineAmount()));
        assertEquals(2, i.getLineAmount().scale());
    }

    // ══════════════ 状态机 ══════════════

    @Test
    @DisplayName("提交审批：草稿→待审批")
    void submitFromDraft() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.DRAFT.getCode()));
        Quotation r = quotationService.submitForApproval(1L);
        assertEquals(QuotationStatus.PENDING_APPROVAL.getCode(), r.getStatus());
        verify(quotationMapper).updateById(any(Quotation.class));
    }

    @Test
    @DisplayName("提交审批：非草稿拒绝")
    void submitRejectsNonDraft() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.APPROVED.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> quotationService.submitForApproval(1L));
        assertTrue(ex.getMessage().contains("草稿"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("审批：待审批→已审批并记录审批人")
    void approveFromPending() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.PENDING_APPROVAL.getCode()));
        Quotation r = quotationService.approve(1L, 99L, "同意");
        assertEquals(QuotationStatus.APPROVED.getCode(), r.getStatus());
        assertEquals(99L, r.getApprovedBy());
        assertNotNull(r.getApprovedTime());
    }

    @Test
    @DisplayName("审批：非待审批拒绝")
    void approveRejectsNonPending() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.DRAFT.getCode()));
        assertThrows(BusinessException.class, () -> quotationService.approve(1L, 99L, null));
    }

    @Test
    @DisplayName("驳回：待审批→退回草稿")
    void rejectReturnsToDraft() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.PENDING_APPROVAL.getCode()));
        Quotation r = quotationService.reject(1L, 99L, "价格过高");
        assertEquals(QuotationStatus.DRAFT.getCode(), r.getStatus());
        assertEquals(99L, r.getRejectedBy());
    }

    @Test
    @DisplayName("发送：仅已审批可发送 → 已发送")
    void sendFromApproved() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.APPROVED.getCode()));
        Quotation r = quotationService.sendToCustomer(1L, 1L, "EMAIL");
        assertEquals(QuotationStatus.SENT.getCode(), r.getStatus());
        assertEquals("EMAIL", r.getSentMethod());
    }

    @Test
    @DisplayName("发送：非已审批拒绝")
    void sendRejectsNonApproved() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.DRAFT.getCode()));
        assertThrows(BusinessException.class, () -> quotationService.sendToCustomer(1L, 1L, "EMAIL"));
    }

    @Test
    @DisplayName("客户接受：仅已发送→已接受")
    void markAcceptedFromSent() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.SENT.getCode()));
        Quotation r = quotationService.markAccepted(1L, 5L, "客户确认");
        assertEquals(QuotationStatus.ACCEPTED.getCode(), r.getStatus());
    }

    @Test
    @DisplayName("客户拒绝：仅已发送→已拒绝")
    void markRejectedFromSent() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.SENT.getCode()));
        Quotation r = quotationService.markRejected(1L, 5L, "预算取消");
        assertEquals(QuotationStatus.REJECTED.getCode(), r.getStatus());
    }

    @Test
    @DisplayName("取消：已转订单的报价单不能取消")
    void cancelRejectsConverted() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.CONVERTED.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> quotationService.cancel(1L, "客户改需求"));
        assertTrue(ex.getMessage().contains("已转订单"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("取消：草稿可取消")
    void cancelFromDraft() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.DRAFT.getCode()));
        Quotation r = quotationService.cancel(1L, "客户改需求");
        assertEquals(QuotationStatus.CANCELLED.getCode(), r.getStatus());
    }

    @Test
    @DisplayName("删除：非草稿拒绝（已形成对客承诺/下游单据）")
    void deleteRejectsNonDraft() {
        when(quotationMapper.selectById(1L)).thenReturn(quotation(QuotationStatus.SENT.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> quotationService.deleteQuotation(1L));
        assertTrue(ex.getMessage().contains("草稿"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("不存在：审批抛 not found")
    void approveNotFound() {
        when(quotationMapper.selectById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> quotationService.approve(1L, 1L, null));
    }
}
