package cn.aiedge.erp.finance.cashtransfer.service.impl;

import cn.aiedge.erp.finance.cashtransfer.entity.CashTransfer;
import cn.aiedge.erp.finance.cashtransfer.entity.CashTransferItem;
import cn.aiedge.erp.finance.cashtransfer.mapper.CashTransferItemMapper;
import cn.aiedge.erp.finance.cashtransfer.mapper.CashTransferMapper;
import cn.aiedge.erp.finance.dto.BusinessAccountingRequest;
import cn.aiedge.erp.finance.mapper.FinanceAccountMapper;
import cn.aiedge.erp.finance.model.entity.FinanceAccount;
import cn.aiedge.erp.finance.service.BusinessAccountingService;
import cn.aiedge.erp.finance.service.FinanceAccountService;
import cn.aiedge.erp.payment.service.CapitalFlowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提存转账凭证科目解析单测（纯 Mockito，不起 Spring、不连库）。
 *
 * <p>修复前的真实缺陷：同步来的提存单 {@code to_account_type}/{@code from_account_type} 为空，
 * 凭证一律回落 1001，结果 23 张凭证全是「借 1001 / 贷 1001」同一现金科目自转。
 * 这里把两条解析链钉死：</p>
 * <ul>
 *   <li>转入：to_subject_code → to_account_no（本身即科目编码）→ 账户名查 finance_account；</li>
 *   <li>转出：from_subject_code 优先 → 账户名查 finance_account；</li>
 *   <li>手续费 6602 保留，贷方 = Σ转入 + 手续费。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class CashTransferServiceImplVoucherTest {

    private static final String FROM_ACCOUNT_NAME = "微信账户";
    private static final String FROM_ACCOUNT_SUBJECT = "100212";
    private static final String TO_ACCOUNT_NO = "100210";

    @Mock
    private CashTransferItemMapper cashTransferItemMapper;
    @Mock
    private FinanceAccountService financeAccountService;
    @Mock
    private FinanceAccountMapper financeAccountMapper;
    @Mock
    private CapitalFlowService capitalFlowService;
    @Mock
    private BusinessAccountingService businessAccountingService;
    @Mock
    private CashTransferMapper cashTransferMapper;

    private CashTransferServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CashTransferServiceImpl(cashTransferItemMapper, financeAccountService,
                financeAccountMapper, capitalFlowService, businessAccountingService);
        // baseMapper 是 ServiceImpl 的继承字段，构造器覆盖不到，显式注入被测 mock。
        ReflectionTestUtils.setField(service, "baseMapper", cashTransferMapper);
    }

    @Test
    @DisplayName("转入 to_account_no=100210、转出按账户名解析为 100212、fee=4.93：Dr 100210 816.07 + Dr 6602 4.93 / Cr 100212 821")
    void shouldResolveTransferSubjectsFromAccountNoAndAccountName() {
        CashTransfer transfer = postedTransfer();
        transfer.setFromSubjectCode(null);          // 同步数据为空，必须按账户名解析
        transfer.setFromAccountType(null);          // 且类型为空，不能靠类型兜底
        transfer.setFromAmount(new BigDecimal("821.00"));
        transfer.setFee(new BigDecimal("4.93"));

        CashTransferItem item = new CashTransferItem();
        item.setId(11L);
        item.setTransferId(1L);
        item.setToAccountNo(TO_ACCOUNT_NO);         // 账号字段本身就是科目编码
        item.setToAccountName("兰州银行对公账户");
        item.setToAccountType(null);
        item.setToSubjectCode(null);
        item.setAmount(new BigDecimal("816.07"));

        when(cashTransferMapper.selectById(1L)).thenReturn(transfer);
        when(cashTransferItemMapper.selectList(any())).thenReturn(List.of(item));
        when(financeAccountMapper.selectList(any()))
                .thenReturn(List.of(account(FROM_ACCOUNT_NAME, FROM_ACCOUNT_SUBJECT)));

        service.repostVoucher(1L);

        BusinessAccountingRequest request = captureRequest();
        List<BusinessAccountingRequest.AccountingRequestItem> items = request.getItems();
        assertThat(items).hasSize(3);

        // ① 转入行逐行借记，科目取 to_account_no
        assertThat(items.get(0).getSubjectCode()).isEqualTo(TO_ACCOUNT_NO);
        assertThat(items.get(0).getDebitAmount()).isEqualByComparingTo("816.07");
        assertThat(items.get(0).getCreditAmount()).isEqualByComparingTo("0");

        // ② 手续费仍计入 6602
        assertThat(items.get(1).getSubjectCode()).isEqualTo("6602");
        assertThat(items.get(1).getDebitAmount()).isEqualByComparingTo("4.93");
        assertThat(items.get(1).getCreditAmount()).isEqualByComparingTo("0");

        // ③ 转出按 from_account_name 查到 100212，贷方 = 转入 + 手续费
        assertThat(items.get(2).getSubjectCode()).isEqualTo(FROM_ACCOUNT_SUBJECT);
        assertThat(items.get(2).getDebitAmount()).isEqualByComparingTo("0");
        assertThat(items.get(2).getCreditAmount()).isEqualByComparingTo("821.00");

        BigDecimal debitTotal = items.stream()
                .map(i -> i.getDebitAmount() != null ? i.getDebitAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(debitTotal).isEqualByComparingTo(items.get(2).getCreditAmount());

        verify(financeAccountMapper).selectList(any());
    }

    @Test
    @DisplayName("from_subject_code 已存在：优先直接使用，不再按账户名查库")
    void shouldPreferExistingFromSubjectCode() {
        CashTransfer transfer = postedTransfer();
        transfer.setFromSubjectCode("100299");
        transfer.setFromAccountName(FROM_ACCOUNT_NAME);
        transfer.setFromAmount(new BigDecimal("100.00"));

        CashTransferItem item = new CashTransferItem();
        item.setTransferId(2L);
        item.setToSubjectCode("100210");
        item.setToAccountName("兰州银行对公账户");
        item.setAmount(new BigDecimal("100.00"));

        when(cashTransferMapper.selectById(2L)).thenReturn(transfer);
        when(cashTransferItemMapper.selectList(any())).thenReturn(List.of(item));

        service.repostVoucher(2L);

        BusinessAccountingRequest request = captureRequest();
        assertThat(request.getItems()).hasSize(2);
        assertThat(request.getItems().get(0).getSubjectCode()).isEqualTo("100210");
        assertThat(request.getItems().get(1).getSubjectCode()).isEqualTo("100299");

        // 非自证：已有科目时绝不能再去查账户名（也就不可能被账户表覆盖）
        verify(financeAccountMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("转入 to_account_no 为空：按 to_account_name 查 finance_account 解析科目")
    void shouldResolveToSubjectByAccountNameWhenAccountNoMissing() {
        CashTransfer transfer = postedTransfer();
        transfer.setFromSubjectCode("100212");
        transfer.setFromAmount(new BigDecimal("50.00"));

        CashTransferItem item = new CashTransferItem();
        item.setTransferId(3L);
        item.setToAccountNo(null);
        item.setToAccountName("兰州银行对公账户");
        item.setToSubjectCode(null);
        item.setAmount(new BigDecimal("50.00"));

        when(cashTransferMapper.selectById(3L)).thenReturn(transfer);
        when(cashTransferItemMapper.selectList(any())).thenReturn(List.of(item));
        when(financeAccountMapper.selectList(any()))
                .thenReturn(List.of(account("兰州银行对公账户", TO_ACCOUNT_NO)));

        service.repostVoucher(3L);

        BusinessAccountingRequest request = captureRequest();
        assertThat(request.getItems()).hasSize(2);
        assertThat(request.getItems().get(0).getSubjectCode()).isEqualTo(TO_ACCOUNT_NO);
        assertThat(request.getItems().get(1).getSubjectCode()).isEqualTo("100212");
    }

    private CashTransfer postedTransfer() {
        CashTransfer transfer = new CashTransfer();
        transfer.setId(1L);
        transfer.setDocNo("YHZKD-20260101-001");
        transfer.setDocDate(LocalDate.of(2026, 1, 1));
        transfer.setFromAccountName(FROM_ACCOUNT_NAME);
        transfer.setFromAccountType(2);
        transfer.setFromSubjectCode("1001");       // 存量数据中的错误兜底值，用例会显式覆盖
        transfer.setFromAmount(new BigDecimal("100.00"));
        transfer.setFee(BigDecimal.ZERO);
        transfer.setStatus(1);
        return transfer;
    }

    private FinanceAccount account(String name, String subjectCode) {
        FinanceAccount account = new FinanceAccount();
        account.setAccountName(name);
        account.setSubjectCode(subjectCode);
        account.setDeletedFlag(0);
        return account;
    }

    private BusinessAccountingRequest captureRequest() {
        ArgumentCaptor<BusinessAccountingRequest> captor =
                ArgumentCaptor.forClass(BusinessAccountingRequest.class);
        verify(businessAccountingService).createVoucherFromBusiness(captor.capture());
        return captor.getValue();
    }
}
