package cn.aiedge.crm.contract.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.crm.contract.entity.Contract;
import cn.aiedge.crm.contract.enums.ContractStatus;
import cn.aiedge.crm.contract.mapper.ContractAttachmentMapper;
import cn.aiedge.crm.contract.mapper.ContractChangeMapper;
import cn.aiedge.crm.contract.mapper.ContractClauseMapper;
import cn.aiedge.crm.contract.mapper.ContractMapper;
import cn.aiedge.crm.contract.mapper.ContractPaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 合同服务单元测试：终态/动作前置校验、执行进度与收付款金额口径。
 *
 * <p>审计 11 模块 P1 指出：complete/terminate/renew 原先都不看状态，导致「已终止的合同可被完成、
 * 已完成的可被终止、任何状态都能续签」。本组用例把这些前置校验钉死；同时覆盖
 * 执行进度推动状态（生效→执行中→已完成）与未收金额计算。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContractServiceImplTest {

    @Mock private ContractMapper contractMapper;
    @Mock private ContractClauseMapper clauseMapper;
    @Mock private ContractAttachmentMapper attachmentMapper;
    @Mock private ContractPaymentMapper paymentMapper;
    @Mock private ContractChangeMapper changeMapper;
    @Mock private BizNumberGeneratorService bizNumberGeneratorService;

    @InjectMocks
    private ContractServiceImpl contractService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(contractService, "baseMapper", contractMapper);
    }

    private static Contract contract(int status) {
        Contract c = new Contract();
        c.setId(1L);
        c.setTenantId(1L);
        c.setContractNo("HT001");
        c.setStatus(status);
        c.setContractAmount(new BigDecimal("1000"));
        c.setPaidAmount(new BigDecimal("250"));
        c.setRenewalCount(0);
        return c;
    }

    // ══════════════ 状态动作前置校验 ══════════════

    @Test
    @DisplayName("签署：仅已审批/待签署可签；草稿拒绝")
    void signRejectsDraft() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.DRAFT.getCode()));
        assertThrows(BusinessException.class, () -> contractService.sign(1L, 1L, "ONLINE", "上海"));
    }

    @Test
    @DisplayName("签署：已审批→已签署")
    void signFromApproved() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.APPROVED.getCode()));
        Contract r = contractService.sign(1L, 1L, "ONLINE", "上海");
        assertEquals(ContractStatus.SIGNED.getCode(), r.getStatus());
        assertEquals(1L, r.getSignedBy());
    }

    @Test
    @DisplayName("完成：仅生效中/执行中可完成，已签署拒绝")
    void completeRejectsSigned() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.SIGNED.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.complete(1L));
        assertTrue(ex.getMessage().contains("生效中或执行中"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("完成：生效中→已完成且执行进度置 100")
    void completeFromEffective() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EFFECTIVE.getCode()));
        Contract r = contractService.complete(1L);
        assertEquals(ContractStatus.COMPLETED.getCode(), r.getStatus());
        assertEquals(100, r.getExecutionProgress());
    }

    @Test
    @DisplayName("终止：终态合同不能再次终止（避免覆盖首次终止原因）")
    void terminateRejectsTerminal() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.COMPLETED.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.terminate(1L, 1L, "违约"));
        assertTrue(ex.getMessage().contains("终态"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("终止：已签署可终止并记录终止人")
    void terminateFromSigned() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.SIGNED.getCode()));
        Contract r = contractService.terminate(1L, 3L, "违约");
        assertEquals(ContractStatus.TERMINATED.getCode(), r.getStatus());
        assertEquals(3L, r.getTerminatedBy());
    }

    @Test
    @DisplayName("续签：已完成合同不能续签（防「复活」已结算的执行进度）")
    void renewRejectsCompleted() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.COMPLETED.getCode()));
        assertThrows(BusinessException.class, () -> contractService.renew(1L, LocalDate.now().plusYears(1)));
    }

    @Test
    @DisplayName("续签：新结束日期必填")
    void renewRequiresNewEndDate() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EFFECTIVE.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.renew(1L, null));
        assertTrue(ex.getMessage().contains("结束日期"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("续签：生效中的合同可续签，续签次数 +1 且结束日期更新")
    void renewFromEffective() {
        Contract c = contract(ContractStatus.EFFECTIVE.getCode());
        when(contractMapper.selectById(1L)).thenReturn(c);
        LocalDate newEnd = LocalDate.now().plusYears(2);
        Contract r = contractService.renew(1L, newEnd);
        assertEquals(1, r.getRenewalCount());
        assertEquals(newEnd, r.getEndDate());
    }

    @Test
    @DisplayName("取消：生效中的合同不能取消")
    void cancelRejectsEffective() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EFFECTIVE.getCode()));
        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.cancel(1L, "算了"));
        assertTrue(ex.getMessage().contains("生效中"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("取消：草稿可取消")
    void cancelFromDraft() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.DRAFT.getCode()));
        assertEquals(ContractStatus.CANCELLED.getCode(),
                contractService.cancel(1L, "算了").getStatus());
    }

    // ══════════════ 执行进度 ══════════════

    @Test
    @DisplayName("执行进度=100：置已完成")
    void progress100Completes() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EXECUTING.getCode()));
        Contract r = contractService.updateExecutionProgress(1L, 100, new BigDecimal("1000"));
        assertEquals(ContractStatus.COMPLETED.getCode(), r.getStatus());
    }

    @Test
    @DisplayName("执行进度>0 且原为生效中：置执行中")
    void progressPositivePromotesToExecuting() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EFFECTIVE.getCode()));
        Contract r = contractService.updateExecutionProgress(1L, 50, new BigDecimal("500"));
        assertEquals(ContractStatus.EXECUTING.getCode(), r.getStatus());
        verify(contractMapper).updateById(any(Contract.class));
    }

    @Test
    @DisplayName("执行进度=0：状态不变")
    void zeroProgressKeepsStatus() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EFFECTIVE.getCode()));
        Contract r = contractService.updateExecutionProgress(1L, 0, BigDecimal.ZERO);
        assertEquals(ContractStatus.EFFECTIVE.getCode(), r.getStatus());
    }

    // ══════════════ 金额与日期 ══════════════

    @Test
    @DisplayName("回填已收金额：未收 = 合同额 - 已收 = 1000-400 = 600")
    void updatePaidAmountComputesPending() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EXECUTING.getCode()));
        Contract r = contractService.updatePaidAmount(1L, new BigDecimal("400"));
        assertEquals(0, new BigDecimal("600").compareTo(r.getPendingAmount()));
    }

    @Test
    @DisplayName("已收比例：250/1000 = 25%")
    void paidPercentage() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.EXECUTING.getCode()));
        BigDecimal pct = contractService.calculatePaidPercentage(1L);
        assertEquals(0, new BigDecimal("25").compareTo(pct));
    }

    @Test
    @DisplayName("到期判断：剩余 10 天 → 10 天内到期为 true、5 天内为 false")
    void expiringWindow() {
        Contract c = contract(ContractStatus.EFFECTIVE.getCode());
        c.setEndDate(LocalDate.now().plusDays(10));
        when(contractMapper.selectById(1L)).thenReturn(c);
        assertTrue(contractService.isExpiring(1L, 10));
        assertFalse(contractService.isExpiring(1L, 5));
        assertEquals(10, contractService.calculateDaysRemaining(1L));
    }

    @Test
    @DisplayName("到期判断：无结束日期 → 不算将到期")
    void expiringWithoutEndDate() {
        Contract c = contract(ContractStatus.DRAFT.getCode());
        c.setEndDate(null);
        when(contractMapper.selectById(1L)).thenReturn(c);
        assertFalse(contractService.isExpiring(1L, 30));
        assertEquals(0, contractService.calculateDaysRemaining(1L));
    }

    @Test
    @DisplayName("删除：非草稿拒绝")
    void deleteRejectsNonDraft() {
        when(contractMapper.selectById(1L)).thenReturn(contract(ContractStatus.SIGNED.getCode()));
        assertThrows(BusinessException.class, () -> contractService.deleteContract(1L));
    }

    @Test
    @DisplayName("不存在：操作抛 not found")
    void notFound() {
        when(contractMapper.selectById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> contractService.complete(1L));
    }
}
