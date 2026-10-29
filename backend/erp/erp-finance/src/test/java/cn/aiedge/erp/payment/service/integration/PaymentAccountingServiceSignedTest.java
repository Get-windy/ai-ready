package cn.aiedge.erp.payment.service.integration;

import cn.aiedge.erp.finance.dto.BusinessAccountingRequest;
import cn.aiedge.erp.finance.dto.VoucherDTO;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.service.BusinessAccountingService;
import cn.aiedge.erp.finance.service.PayableService;
import cn.aiedge.erp.finance.service.ReceivableService;
import cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole;
import cn.aiedge.erp.finance.subjectmap.service.AccountingSubjectMapService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 预收/预付补记对负数红字与零净额多账户互转的处理。
 *
 * <p>源系统会把退款记成负数预收/预付，把账户互转记成净额为 0 的正负两行。
 * 补记必须按符号拆借贷，不能把负数行丢掉，也不能把零净额当成“无金额”跳过。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentAccountingServiceSignedTest {

    @Mock private BusinessAccountingService businessAccountingService;
    @Mock private ReceivableService receivableService;
    @Mock private PayableService payableService;
    @Mock private AccountingSubjectMapService subjectMapService;
    @Mock private AccountSubjectMapper accountSubjectMapper;
    @Mock private PlatformTransactionManager transactionManager;

    private PaymentAccountingService service;

    @BeforeEach
    void setUp() {
        when(subjectMapService.codeOf(any(AccountingSubjectRole.class))).thenAnswer(inv -> {
            AccountingSubjectRole role = inv.getArgument(0);
            return switch (role) {
                case ADVANCE_RECEIPT -> "2203";
                case PREPAYMENT -> "1123";
                case BANK_DEPOSIT -> "1002";
                case ACCOUNTS_RECEIVABLE -> "1122";
                case ACCOUNTS_PAYABLE -> "2202";
                default -> "9999";
            };
        });
        VoucherDTO voucher = new VoucherDTO();
        voucher.setVoucherNo("TEST-001");
        when(businessAccountingService.createVoucherFromBusiness(any())).thenReturn(voucher);
        service = new PaymentAccountingService(businessAccountingService, receivableService, payableService,
                subjectMapService, accountSubjectMapper, transactionManager);
    }

    @Test
    @DisplayName("负数预收：Dr 预收账款 / Cr 资金账户")
    void negativePreReceiptShouldCreateReversalVoucher() {
        List<PaymentAccountingService.AccountLine> lines = List.of(
                new PaymentAccountingService.AccountLine("店面备用金", "100102", new BigDecimal("-340")));

        service.repostPreReceiptVoucher(1L, "YSKD-NEG", "c1", "客户A",
                new BigDecimal("-340"), LocalDate.of(2026, 10, 20), lines);

        BusinessAccountingRequest req = captureRequest();
        assertItem(req, "100102", "0", "340");
        assertItem(req, "2203", "340", "0");
        assertBalanced(req);
    }

    @Test
    @DisplayName("零净额账户互转：Dr 正数账户 / Cr 负数账户，不生成预收对侧分录")
    void zeroNetTransferShouldOnlyPostAccountLines() {
        List<PaymentAccountingService.AccountLine> lines = List.of(
                new PaymentAccountingService.AccountLine("微信收款", "100212", new BigDecimal("5")),
                new PaymentAccountingService.AccountLine("现金", "100101", new BigDecimal("-5")));

        service.repostPreReceiptVoucher(2L, "YSKD-TRANSFER", "c2", "客户B",
                BigDecimal.ZERO, LocalDate.of(2026, 10, 6), lines);

        BusinessAccountingRequest req = captureRequest();
        assertItem(req, "100212", "5", "0");
        assertItem(req, "100101", "0", "5");
        assertNull(findItem(req, "2203"), "零净额互转不应生成预收账款分录");
        assertBalanced(req);
    }

    @Test
    @DisplayName("负数预付：Dr 资金账户 / Cr 预付账款")
    void negativePrePaymentShouldCreateReversalVoucher() {
        List<PaymentAccountingService.AccountLine> lines = List.of(
                new PaymentAccountingService.AccountLine("农业银行一", "100201", new BigDecimal("-390")));

        service.repostPrePaymentVoucher(3L, "YFKD-NEG", "s1", "供应商A",
                new BigDecimal("-390"), LocalDate.of(2026, 10, 20), lines);

        BusinessAccountingRequest req = captureRequest();
        assertItem(req, "100201", "390", "0");
        assertItem(req, "1123", "0", "390");
        assertBalanced(req);
    }

    @Test
    @DisplayName("正负混合账户行：101 + (-10) 按净额 91 记账且不超单据金额")
    void mixedSignAccountsShouldUseNetAmount() {
        List<PaymentAccountingService.AccountLine> lines = List.of(
                new PaymentAccountingService.AccountLine("农业银行一", "100201", new BigDecimal("101")),
                new PaymentAccountingService.AccountLine("农业银行一", "100201", new BigDecimal("-10")));

        service.repostReceiptVoucher(4L, "SKD-MIXED", "c3", "客户C",
                new BigDecimal("91"), LocalDate.of(2026, 10, 13), lines);

        BusinessAccountingRequest req = captureRequest();
        // 同一账户的 101 与 -10 先合并为净额 91，再记一条借方
        assertItem(req, "100201", "91", "0");
        assertItem(req, "1122", "0", "91");
        assertBalanced(req);
    }

    private BusinessAccountingRequest captureRequest() {
        ArgumentCaptor<BusinessAccountingRequest> captor = ArgumentCaptor.forClass(BusinessAccountingRequest.class);
        org.mockito.Mockito.verify(businessAccountingService).createVoucherFromBusiness(captor.capture());
        return captor.getValue();
    }

    private void assertBalanced(BusinessAccountingRequest req) {
        BigDecimal debit = req.getItems().stream()
                .map(i -> i.getDebitAmount() != null ? i.getDebitAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal credit = req.getItems().stream()
                .map(i -> i.getCreditAmount() != null ? i.getCreditAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, debit.compareTo(credit), "借贷应平衡: debit=" + debit + ", credit=" + credit);
    }

    private BusinessAccountingRequest.AccountingRequestItem findItem(BusinessAccountingRequest req, String code) {
        return req.getItems().stream()
                .filter(i -> code.equals(i.getSubjectCode()))
                .findFirst().orElse(null);
    }

    private void assertItem(BusinessAccountingRequest req, String code, String debit, String credit) {
        BusinessAccountingRequest.AccountingRequestItem item = findItem(req, code);
        assertNotNull(item, "缺少科目 " + code);
        assertEquals(0, new BigDecimal(debit).compareTo(item.getDebitAmount()), code + " 借方");
        assertEquals(0, new BigDecimal(credit).compareTo(item.getCreditAmount()), code + " 贷方");
    }
}
