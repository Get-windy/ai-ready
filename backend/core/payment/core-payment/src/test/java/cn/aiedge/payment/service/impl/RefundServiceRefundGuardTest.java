package cn.aiedge.payment.service.impl;

import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.entity.RefundRequest;
import cn.aiedge.payment.mapper.PaymentRequestMapper;
import cn.aiedge.payment.mapper.RefundRecordMapper;
import cn.aiedge.payment.mapper.RefundRequestMapper;
import cn.aiedge.base.mapper.SysUserMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「累计退款金额不得超过原单金额」（审计 A6）的单测。
 *
 * <p>原先只校验「本次金额 &lt;= 原单金额」，多次部分退款可以退成原单的数倍。
 * 现在 {@code createRefund} 先对支付请求行加悲观锁（{@code SELECT ... FOR UPDATE}），
 * 再读「未拒绝退款合计」，要求 {@code 已退 + 本次 <= 原单}。</p>
 *
 * <p>本测试钉死业务判定分支；并发下的串行化由 {@code FOR UPDATE} 行锁保证（PostgreSQL 语义，
 * 已用真库两连接脚本验证：后一事务会阻塞至前一事务提交后才读到最新合计）。</p>
 */
class RefundServiceRefundGuardTest {

    private static final long PAYMENT_ID = 9001L;

    private final RefundRequestMapper requestMapper = mock(RefundRequestMapper.class);
    private final RefundRecordMapper recordMapper = mock(RefundRecordMapper.class);
    private final PaymentRequestMapper paymentRequestMapper = mock(PaymentRequestMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final RefundServiceImpl service = new RefundServiceImpl(
            requestMapper, recordMapper, paymentRequestMapper, sysUserMapper, List.of(), eventPublisher);

    private PaymentRequest paidPayment() {
        PaymentRequest p = new PaymentRequest();
        p.setId(PAYMENT_ID);
        p.setTenantId(1L);
        p.setBizNo("XSDD-20261002-001");
        p.setAmount(new BigDecimal("100.00"));
        p.setChannel("ALIPAY");
        p.setStatus(2); // 已支付
        return p;
    }

    @Test
    @DisplayName("已退 60 + 本次 50 > 原单 100：拒绝")
    void cumulativeExceedsOriginalRejected() {
        when(paymentRequestMapper.selectOne(any())).thenReturn(paidPayment());
        when(requestMapper.sumActiveAmount(PAYMENT_ID)).thenReturn(new BigDecimal("60.00"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.createRefund(PAYMENT_ID, new BigDecimal("50.00"), "部分退款"));

        assertTrue(e.getMessage().contains("累计退款金额超过支付金额"), e.getMessage());
        verify(requestMapper, never()).insert(any(RefundRequest.class));
    }

    @Test
    @DisplayName("已退 60 + 本次 40 = 原单 100：允许")
    void cumulativeEqualsOriginalAccepted() {
        when(paymentRequestMapper.selectOne(any())).thenReturn(paidPayment());
        when(requestMapper.sumActiveAmount(PAYMENT_ID)).thenReturn(new BigDecimal("60.00"));
        when(requestMapper.insert(any(RefundRequest.class))).thenReturn(1);

        RefundRequest created = service.createRefund(PAYMENT_ID, new BigDecimal("40.00"), "尾款退款");

        assertEquals(new BigDecimal("40.00"), created.getAmount());
        verify(requestMapper).insert(any(RefundRequest.class));
    }

    @Test
    @DisplayName("单笔超过原单（已退 0）：拒绝")
    void singleOverOriginalRejected() {
        when(paymentRequestMapper.selectOne(any())).thenReturn(paidPayment());
        when(requestMapper.sumActiveAmount(PAYMENT_ID)).thenReturn(BigDecimal.ZERO);

        assertThrows(IllegalArgumentException.class,
                () -> service.createRefund(PAYMENT_ID, new BigDecimal("100.01"), "超额"));
        verify(requestMapper, never()).insert(any(RefundRequest.class));
    }

    @Test
    @DisplayName("金额非法（<= 0 / null）直接拒绝，不再走查库")
    void invalidAmountRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> service.createRefund(PAYMENT_ID, BigDecimal.ZERO, "零元"));
        assertThrows(IllegalArgumentException.class,
                () -> service.createRefund(PAYMENT_ID, null, "空"));
        verify(paymentRequestMapper, never()).selectOne(any());
    }
}
