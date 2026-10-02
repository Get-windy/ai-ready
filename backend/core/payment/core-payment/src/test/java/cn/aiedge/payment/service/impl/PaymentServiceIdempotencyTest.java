package cn.aiedge.payment.service.impl;

import cn.aiedge.base.payment.PaymentCallbackResult;
import cn.aiedge.payment.entity.PaymentRecord;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.mapper.PaymentRecordMapper;
import cn.aiedge.payment.mapper.PaymentRequestMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 支付回调幂等（审计 A6）的单测。
 *
 * <p><b>它证明什么</b>：当 {@code payment_record} 的幂等写入返回 0 行
 * （即数据库唯一索引 {@code uk_payment_record_channel_trade} 判定「该渠道交易号已入账」）时，
 * 服务层<b>不会</b>再更新支付请求（不改金额、不重复入账），并且按成功应答返回。</p>
 *
 * <p><b>它不能证明什么</b>：唯一索引本身能否在并发下挡住重复插入 —— 那取决于 PostgreSQL 的
 * {@code ON CONFLICT} 语义，已用真库事务脚本单独验证（见交付说明）。这里用 mock 钉死的是
 * 「返回 0 行就早退」这一分支，防止有人日后把幂等判断改回「先 select 再 insert」。</p>
 */
class PaymentServiceIdempotencyTest {

    private static final long TENANT = 1L;
    private static final String CHANNEL = "ALIPAY";
    private static final String TRADE_NO = "2026100222001400000001";

    private final PaymentRequestMapper requestMapper = mock(PaymentRequestMapper.class);
    private final PaymentRecordMapper recordMapper = mock(PaymentRecordMapper.class);
    private final PaymentServiceImpl service = new PaymentServiceImpl(requestMapper, recordMapper, List.of());

    private PaymentRequest pendingRequest() {
        PaymentRequest r = new PaymentRequest();
        r.setId(9001L);
        r.setTenantId(TENANT);
        r.setBizType("SALE_ORDER");
        r.setBizId(1L);
        r.setBizNo("XSDD-20261002-001");
        r.setAmount(new BigDecimal("100.00"));
        r.setChannel(CHANNEL);
        r.setStatus(1); // 支付中
        return r;
    }

    private PaymentCallbackResult success() {
        return new PaymentCallbackResult(
                "XSDD-20261002-001", TRADE_NO, new BigDecimal("100.00"), true, "{}");
    }

    @Test
    @DisplayName("首次回调：记录落库（1 行）+ 支付请求置为已支付")
    void firstCallbackPosts() {
        when(requestMapper.selectOne(any())).thenReturn(pendingRequest());
        when(recordMapper.insertIgnoreDuplicate(any())).thenReturn(1);
        when(requestMapper.updateById(any(PaymentRequest.class))).thenReturn(1);

        PaymentRecord record = service.handleVerifiedCallback(TENANT, CHANNEL, success());

        assertNotNull(record);
        assertEquals(TRADE_NO, record.getChannelTradeNo(), "幂等键应落在渠道交易号上");
        verify(recordMapper).insertIgnoreDuplicate(any());
        verify(requestMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (PaymentRequest r) -> r.getStatus() == 2 && TRADE_NO.equals(r.getChannelTradeNo())));
    }

    @Test
    @DisplayName("同一渠道交易号的第二次回调：插 0 行 ⇒ 不改单、不重复入账")
    void duplicateCallbackIsIgnored() {
        when(requestMapper.selectOne(any())).thenReturn(pendingRequest());
        // 唯一索引判定该渠道交易号已存在，ON CONFLICT DO NOTHING 返回 0 行
        when(recordMapper.insertIgnoreDuplicate(any())).thenReturn(0);
        PaymentRecord existing = new PaymentRecord();
        existing.setId(1L);
        existing.setChannel(CHANNEL);
        existing.setChannelTradeNo(TRADE_NO);
        existing.setAmount(new BigDecimal("100.00"));
        when(recordMapper.selectOne(any())).thenReturn(existing);

        PaymentRecord record = service.handleVerifiedCallback(TENANT, CHANNEL, success());

        assertSame(existing, record, "重复回调应返回既有记录");
        // 关键断言：第二次回调没有再次改单/重复入账
        verify(requestMapper, never()).updateById(any(PaymentRequest.class));
        verify(requestMapper, never()).insert(any(PaymentRequest.class));
    }
}
