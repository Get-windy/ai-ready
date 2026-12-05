package cn.aiedge.tenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.notification.service.NotificationService;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.service.PaymentService;
import cn.aiedge.payment.service.RefundService;
import cn.aiedge.tenant.mapper.AiTokenOrderMapper;
import cn.aiedge.tenant.mapper.AiTokenTransactionMapper;
import cn.aiedge.tenant.mapper.AiTokenWalletMapper;
import cn.aiedge.tenant.model.AiTokenOrder;
import cn.aiedge.tenant.model.AiTokenTransaction;
import cn.aiedge.tenant.model.AiTokenWallet;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * AI Token 预付费钱包：预存、平台赠送、按量扣减、余额预警、用完停止。
 *
 * <p>AI 网关在每次调用模型前后调用 {@link #deduct}；余额不足返回 402，
 * 网关据此停止调用。消费请求带幂等号，重试不会重复扣费。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiTokenWalletService {

    private static final String BIZ_TYPE = "AI_TOKEN";
    private static final long SYSTEM_TENANT_ID = 1L;

    private final AiTokenWalletMapper walletMapper;
    private final AiTokenTransactionMapper transactionMapper;
    private final AiTokenOrderMapper orderMapper;
    private final TenantMapper tenantMapper;
    private final PlatformSettingService platformSettingService;
    private final PaymentService paymentService;
    private final RefundService refundService;
    private final NotificationService notificationService;

    public Map<String, Object> overview(Long tenantId) {
        AiTokenWallet wallet = getOrCreate(tenantId);
        long price = platformSettingService.getAiTokenPricePer1kFen();
        long balance = nz(wallet.getBalanceTokens());
        long threshold = nz(wallet.getAlertThresholdTokens());
        List<AiTokenTransaction> transactions = transactionMapper.selectList(
                new LambdaQueryWrapper<AiTokenTransaction>()
                        .eq(AiTokenTransaction::getTenantId, tenantId)
                        .orderByDesc(AiTokenTransaction::getCreateTime)
                        .last("LIMIT 30"));
        List<AiTokenOrder> orders = orderMapper.selectList(
                new LambdaQueryWrapper<AiTokenOrder>()
                        .eq(AiTokenOrder::getTenantId, tenantId)
                        .orderByDesc(AiTokenOrder::getCreateTime)
                        .last("LIMIT 20"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("wallet", wallet);
        body.put("pricePer1kFen", price);
        body.put("pricePer1kYuan", BigDecimal.valueOf(price)
                .divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP));
        body.put("pricePerMillionYuan", BigDecimal.valueOf(price)
                .multiply(BigDecimal.valueOf(1000))
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        body.put("alertPercent", platformSettingService.getAiTokenAlertPercent());
        body.put("balanceValueFen", balance * price / 1000);
        body.put("lowBalance", threshold > 0 && balance <= threshold);
        body.put("exhausted", balance <= 0);
        body.put("transactions", transactions);
        body.put("orders", orders);
        return body;
    }

    /** 预存：金额（分）按当前市场价折算 token。 */
    @Transactional(rollbackFor = Exception.class)
    public AiTokenOrder createRecharge(Long tenantId, Long amountFen, String payMode, String channel) {
        if (Long.valueOf(SYSTEM_TENANT_ID).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需预存 AI Token");
        }
        if (amountFen == null || amountFen < 100) {
            throw BusinessException.badRequest("预存金额不能低于 1 元");
        }
        String mode = payMode == null ? "OFFLINE" : payMode.trim().toUpperCase();
        if (!"OFFLINE".equals(mode) && !"ONLINE".equals(mode)) {
            throw BusinessException.badRequest("payMode 只支持 OFFLINE / ONLINE");
        }
        if ("ONLINE".equals(mode) && (channel == null || channel.isBlank())) {
            throw BusinessException.badRequest("在线支付必须指定支付渠道");
        }
        long price = platformSettingService.getAiTokenPricePer1kFen();
        long tokens = amountFen * 1000 / price;

        AiTokenOrder order = new AiTokenOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("AIT" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setAmount(amountFen);
        order.setTokens(tokens);
        order.setPricePer1kFen(price);
        order.setPayMode(mode);
        order.setChannel("ONLINE".equals(mode) ? channel.trim().toUpperCase() : null);
        order.setStatus(0);
        try {
            order.setRequestedBy(cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong());
        } catch (Exception ignored) {
        }
        getOrCreate(tenantId);
        orderMapper.insert(order);

        if ("ONLINE".equals(mode)) {
            BigDecimal amount = BigDecimal.valueOf(amountFen)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            PaymentRequest request = paymentService.createPayment(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount, order.getChannel());
            order.setPaymentRequestId(request.getId());
            orderMapper.updateById(order);
        }
        return order;
    }

    @Transactional(rollbackFor = Exception.class)
    public void confirmOrder(Long orderId, Long operatorId) {
        AiTokenOrder order = requireOrder(orderId);
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能确认");
        }
        withTenant(order.getTenantId(), () -> creditWallet(order, operatorId));
    }

    /** 平台赠送 token（不收款）。 */
    @Transactional(rollbackFor = Exception.class)
    public AiTokenOrder grantTokens(Long tenantId, Long tokens, Long operatorId, String remark) {
        if (tokens == null || tokens <= 0) {
            throw BusinessException.badRequest("赠送 token 数必须大于 0");
        }
        AiTokenOrder order = new AiTokenOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("AITG" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setAmount(0L);
        order.setTokens(tokens);
        order.setPricePer1kFen(platformSettingService.getAiTokenPricePer1kFen());
        order.setPayMode("GRANT");
        order.setStatus(1);
        order.setRequestedBy(operatorId);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(LocalDateTime.now());
        order.setRemark(remark);
        withTenant(tenantId, () -> {
            getOrCreate(tenantId);
            orderMapper.insert(order);
            creditWallet(order, operatorId);
        });
        return order;
    }

    /**
     * AI 网关消费扣减（幂等）。余额不足抛 402，网关必须停止调用。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> deduct(Long tenantId, Long tokens, String requestId, String remark) {
        if (Long.valueOf(SYSTEM_TENANT_ID).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需扣减 AI Token");
        }
        if (tokens == null || tokens <= 0) {
            throw BusinessException.badRequest("tokens 必须大于 0");
        }
        if (requestId == null || requestId.isBlank()) {
            throw BusinessException.badRequest("requestId 不能为空（用于幂等）");
        }
        AiTokenTransaction exists = transactionMapper.selectOne(
                new LambdaQueryWrapper<AiTokenTransaction>()
                        .eq(AiTokenTransaction::getTenantId, tenantId)
                        .eq(AiTokenTransaction::getRequestId, requestId)
                        .last("LIMIT 1"));
        if (exists != null) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("duplicate", true);
            body.put("balanceTokens", exists.getBalanceTokensAfter());
            return body;
        }

        AiTokenWallet wallet = getOrCreate(tenantId);
        long price = platformSettingService.getAiTokenPricePer1kFen();
        int rows = walletMapper.deduct(tenantId, tokens, price);
        if (rows == 0) {
            throw new BusinessException(402,
                    "AI Token 余额不足（剩余 " + nz(wallet.getBalanceTokens())
                            + "，本次需要 " + tokens + "），AI 能力已停止，请先预存。");
        }
        wallet = getOrCreate(tenantId);
        long balanceAfter = nz(wallet.getBalanceTokens());

        AiTokenTransaction tx = new AiTokenTransaction();
        tx.setTenantId(tenantId);
        tx.setTxNo("AITX" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        tx.setTxType("CONSUME");
        tx.setTokens(tokens);
        tx.setAmount(tokens * price / 1000);
        tx.setBalanceTokensAfter(balanceAfter);
        tx.setRequestId(requestId);
        tx.setRemark(remark);
        transactionMapper.insert(tx);

        maybeAlert(tenantId, wallet);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("duplicate", false);
        body.put("balanceTokens", balanceAfter);
        body.put("exhausted", balanceAfter <= 0);
        return body;
    }

    public Map<String, Object> checkBalance(Long tenantId) {
        AiTokenWallet wallet = getOrCreate(tenantId);
        long balance = nz(wallet.getBalanceTokens());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId);
        body.put("balanceTokens", balance);
        body.put("exhausted", balance <= 0);
        body.put("lowBalance", nz(wallet.getAlertThresholdTokens()) > 0
                && balance <= nz(wallet.getAlertThresholdTokens()));
        return body;
    }

    public List<AiTokenOrder> listOrders(Long tenantId) {
        return orderMapper.selectList(new LambdaQueryWrapper<AiTokenOrder>()
                .eq(AiTokenOrder::getTenantId, tenantId)
                .orderByDesc(AiTokenOrder::getCreateTime));
    }

    public List<AiTokenTransaction> listTransactions(Long tenantId) {
        return transactionMapper.selectList(new LambdaQueryWrapper<AiTokenTransaction>()
                .eq(AiTokenTransaction::getTenantId, tenantId)
                .orderByDesc(AiTokenTransaction::getCreateTime)
                .last("LIMIT 100"));
    }

    public List<AiTokenOrder> listPendingOrders() {
        return orderMapper.selectPendingIgnoreTenant();
    }

    @Transactional(rollbackFor = Exception.class)
    public void rejectOrder(Long orderId, String remark) {
        AiTokenOrder order = requireOrder(orderId);
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能拒绝");
        }
        withTenant(order.getTenantId(), () -> {
            order.setStatus(3);
            order.setRemark(remark);
            orderMapper.updateById(order);
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public void refundOrder(Long orderId, String reason) {
        AiTokenOrder order = requireOrder(orderId);
        if (order.getStatus() == null || order.getStatus() != 1) {
            throw BusinessException.badRequest("只有已到账订单可以退款");
        }
        withTenant(order.getTenantId(), () -> {
            AiTokenWallet wallet = getOrCreate(order.getTenantId());
            if (nz(wallet.getBalanceTokens()) < nz(order.getTokens())) {
                throw BusinessException.badRequest("Token 已被使用，无法整单退款");
            }
            long price = platformSettingService.getAiTokenPricePer1kFen();
            int rows = walletMapper.deduct(order.getTenantId(), nz(order.getTokens()), price);
            if (rows == 0) {
                throw BusinessException.badRequest("Token 已被使用，无法整单退款");
            }
            if (order.getAmount() != null && order.getAmount() > 0) {
                BigDecimal amount = BigDecimal.valueOf(order.getAmount())
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                refundService.createRefundForBusiness(
                        BIZ_TYPE, order.getId(), order.getOrderNo(), amount,
                        reason == null || reason.isBlank() ? "AI Token 退款" : reason);
                order.setStatus(4);
            } else {
                order.setStatus(5);
            }
            order.setRemark(reason);
            orderMapper.updateById(order);
        });
    }

    /** 在线支付对账。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void reconcileOnlineOrders() {
        List<AiTokenOrder> pending;
        try {
            pending = orderMapper.selectPendingIgnoreTenant();
        } catch (Exception e) {
            log.warn("AI Token 在线对账读取失败: {}", e.getMessage());
            return;
        }
        for (AiTokenOrder order : pending) {
            if (!"ONLINE".equalsIgnoreCase(order.getPayMode()) || order.getPaymentRequestId() == null) {
                continue;
            }
            withTenant(order.getTenantId(), () -> {
                PaymentRequest req = paymentService.getPaymentRequest(order.getPaymentRequestId());
                if (req == null) {
                    return;
                }
                Integer st = req.getStatus();
                if (st != null && st == 2) {
                    creditWallet(order, null);
                } else if (st != null && (st == 3 || st == 4)) {
                    order.setStatus(3);
                    order.setRemark("在线支付失败/已取消");
                    orderMapper.updateById(order);
                }
            });
        }
    }

    // ==================== 内部 ====================

    private void creditWallet(AiTokenOrder order, Long operatorId) {
        getOrCreate(order.getTenantId());
        long price = order.getPricePer1kFen() == null
                ? platformSettingService.getAiTokenPricePer1kFen() : order.getPricePer1kFen();
        int alertPercent = platformSettingService.getAiTokenAlertPercent();
        long tokens = nz(order.getTokens());
        walletMapper.credit(order.getTenantId(), tokens, price, alertPercent);

        AiTokenWallet wallet = getOrCreate(order.getTenantId());
        AiTokenTransaction tx = new AiTokenTransaction();
        tx.setTenantId(order.getTenantId());
        tx.setTxNo("AITX" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        tx.setTxType("RECHARGE");
        tx.setTokens(tokens);
        tx.setAmount(nz(order.getAmount()));
        tx.setBalanceTokensAfter(nz(wallet.getBalanceTokens()));
        tx.setRemark(order.getPayMode());
        transactionMapper.insert(tx);

        order.setStatus(1);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(LocalDateTime.now());
        orderMapper.updateById(order);
    }

    private AiTokenWallet getOrCreate(Long tenantId) {
        AiTokenWallet wallet = walletMapper.selectOne(
                new LambdaQueryWrapper<AiTokenWallet>().eq(AiTokenWallet::getTenantId, tenantId));
        if (wallet != null) {
            return wallet;
        }
        wallet = new AiTokenWallet();
        wallet.setTenantId(tenantId);
        wallet.setBalanceTokens(0L);
        wallet.setBalanceAmount(0L);
        wallet.setAlertThresholdTokens(0L);
        wallet.setLastRechargeTokens(0L);
        wallet.setStatus(1);
        try {
            walletMapper.insert(wallet);
        } catch (Exception e) {
            wallet = walletMapper.selectOne(
                    new LambdaQueryWrapper<AiTokenWallet>().eq(AiTokenWallet::getTenantId, tenantId));
        }
        return wallet;
    }

    private void maybeAlert(Long tenantId, AiTokenWallet wallet) {
        long balance = nz(wallet.getBalanceTokens());
        long threshold = nz(wallet.getAlertThresholdTokens());
        boolean exhausted = balance <= 0;
        if (!exhausted && (threshold <= 0 || balance > threshold)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (wallet.getLastAlertAt() != null && wallet.getLastAlertAt().isAfter(now.minusHours(24))) {
            return;
        }
        try {
            SysTenant tenant = tenantMapper.selectById(tenantId);
            if (tenant == null || tenant.getAdminUserId() == null) {
                return;
            }
            String title = exhausted ? "AI Token 已用尽，AI 能力已停止" : "AI Token 余额预警";
            String content = exhausted
                    ? "当前 AI Token 余额为 0，AI 员工与 AI 能力已自动停止。请尽快预存后恢复使用。"
                    : "当前 AI Token 余额 " + balance + "，低于预警线 " + threshold
                          + "。余额用尽后 AI 能力将自动停止，请及时预存。";
            MyBatisPlusConfig.setTempTenantId(tenantId);
            try {
                notificationService.sendSiteMessage(tenant.getAdminUserId(), title, content);
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
            wallet.setLastAlertAt(now);
            walletMapper.updateById(wallet);
        } catch (Exception e) {
            log.warn("AI Token 余额预警发送失败: tenantId={}, {}", tenantId, e.getMessage());
        }
    }

    private AiTokenOrder requireOrder(Long orderId) {
        AiTokenOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("AI Token 订单不存在：" + orderId);
        }
        return order;
    }

    private void withTenant(Long tenantId, Runnable action) {
        MyBatisPlusConfig.setTempTenantId(tenantId);
        try {
            action.run();
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    private long nz(Long value) {
        return value == null ? 0L : value;
    }
}
