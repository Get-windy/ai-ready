package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.finance.dto.ReceivableDTO;
import cn.aiedge.erp.finance.mapper.ReceivableMapper;
import cn.aiedge.erp.finance.model.entity.Receivable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审计 C1 关键路径：应收账款**核销金额不得超剩余**。
 *
 * <p>为什么必须有它：核销超限若被放行，会把 remainingAmount 写成负数、paidAmount 大于 totalAmount，
 * 报表（账龄/回款率）随之失真，而且**不会抛任何异常**。这里围绕
 * {@link ReceivableServiceImpl#writeOff(Long, BigDecimal)} 的上限校验做可判定断言：
 * 超限必须拒绝且不动账面；等额/部分核销必须落在正确的剩余额与状态上。</p>
 *
 * <p>纯 Mockito 单测，不起 Spring、不连库。</p>
 */
@ExtendWith(MockitoExtension.class)
class ReceivableServiceImplWriteOffTest {

    @Mock
    private ReceivableMapper receivableMapper;

    @InjectMocks
    private ReceivableServiceImpl receivableService;

    private Receivable receivable(String total, String paid, String remaining) {
        Receivable r = new Receivable();
        r.setId(1L);
        r.setCustomerId("C001");
        r.setCustomerName("测试客户");
        r.setTotalAmount(new BigDecimal(total));
        r.setPaidAmount(new BigDecimal(paid));
        r.setRemainingAmount(new BigDecimal(remaining));
        r.setStatus("normal");
        return r;
    }

    @Test
    @DisplayName("核销金额 > 剩余金额：拒绝，且账面分毫不动（连 updateById 都不该调用）")
    void shouldRejectWriteOffExceedingRemaining() {
        Receivable r = receivable("1000", "0", "600");
        when(receivableMapper.selectById(1L)).thenReturn(r);

        assertThatThrownBy(() -> receivableService.writeOff(1L, new BigDecimal("600.01")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("核销金额不能超过剩余金额");

        assertThat(r.getRemainingAmount()).isEqualByComparingTo("600");
        assertThat(r.getPaidAmount()).isEqualByComparingTo("0");
        verify(receivableMapper, never()).updateById(any(Receivable.class));
    }

    @Test
    @DisplayName("核销金额 == 剩余金额：放行（边界不能误拒），剩余清零并置为已核销")
    void shouldAllowWriteOffEqualToRemaining() {
        Receivable r = receivable("1000", "400", "600");
        when(receivableMapper.selectById(1L)).thenReturn(r);

        ReceivableDTO dto = receivableService.writeOff(1L, new BigDecimal("600"));

        assertThat(dto.getRemainingAmount()).isEqualByComparingTo("0");
        assertThat(dto.getPaidAmount()).isEqualByComparingTo("1000");
        assertThat(dto.getStatus()).isEqualTo("written_off");
        verify(receivableMapper).updateById(r);
    }

    @Test
    @DisplayName("核销金额 < 剩余金额：置为部分核销且剩余递减")
    void shouldMarkPartialWhenWriteOffLessThanRemaining() {
        Receivable r = receivable("1000", "0", "600");
        when(receivableMapper.selectById(1L)).thenReturn(r);

        ReceivableDTO dto = receivableService.writeOff(1L, new BigDecimal("200"));

        assertThat(dto.getRemainingAmount()).isEqualByComparingTo("400");
        assertThat(dto.getPaidAmount()).isEqualByComparingTo("200");
        assertThat(dto.getStatus()).isEqualTo("partial");
    }

    @Test
    @DisplayName("已核销/坏账的单子：不得再次核销（重复核销同样会冲错账面）")
    void shouldRejectWriteOffOnClosedReceivable() {
        Receivable r = receivable("1000", "1000", "0");
        r.setStatus("written_off");
        when(receivableMapper.selectById(1L)).thenReturn(r);

        assertThatThrownBy(() -> receivableService.writeOff(1L, new BigDecimal("1")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无法再次核销");

        verify(receivableMapper, never()).updateById(any(Receivable.class));
    }
}
