package cn.aiedge.tenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.service.MallSubscriptionService;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.service.PaymentService;
import cn.aiedge.payment.service.RefundService;
import cn.aiedge.tenant.mapper.SysTenantPackageMapper;
import cn.aiedge.tenant.mapper.SysTenantQuotaMapper;
import cn.aiedge.tenant.mapper.TenantPlanOrderMapper;
import cn.aiedge.tenant.model.SysTenantPackage;
import cn.aiedge.tenant.model.SysTenantQuota;
import cn.aiedge.tenant.model.TenantPlanOrder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 租户档位购买/换挡：当前档位用量、剩余时间、套餐目录、购买/确认/退款。
 *
 * <p>2026-12-05 用户口径：PC 首页顶栏展示当前档位，下拉进入本页。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantPlanService {

    private static final String BIZ_TYPE = "TENANT_PLAN";

    private final TenantMapper tenantMapper;
    private final SysTenantPackageMapper packageMapper;
    private final SysTenantQuotaMapper quotaMapper;
    private final TenantPlanOrderMapper orderMapper;
    private final TenantModuleService tenantModuleService;
    private final ModuleEntitlementService moduleEntitlementService;
    private final MallSubscriptionService mallSubscriptionService;
    private final PaymentService paymentService;
    private final RefundService refundService;

    /** 当前档位、剩余时间、配额用量、套餐目录。 */
    public Map<String, Object> overview(Long tenantId) {
        SysTenant tenant = requireTenant(tenantId);
        String level = tenant.getLevel();
        List<SysTenantPackage> packages = packageMapper.selectList(
                new LambdaQueryWrapper<SysTenantPackage>()
                        .eq(SysTenantPackage::getDeleted, 0)
                        .eq(SysTenantPackage::getStatus, 1)
                        .orderByAsc(SysTenantPackage::getSortOrder));
        SysTenantPackage current = packages.stream()
                .filter(p -> p.getPackageCode() != null && p.getPackageCode().equalsIgnoreCase(level))
                .findFirst().orElse(null);

        SysTenantQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        if (quota == null && current != null) {
            quota = new SysTenantQuota();
            quota.setTenantId(tenantId);
            quota.setMaxUsers(current.getMaxUsers());
            quota.setMaxStorage(current.getStorageQuota() == null ? null : current.getStorageQuota() + "GB");
            quota.setMaxApiCalls(current.getApiCallLimit());
            quota.setUsedUsers(0);
            quota.setUsedStorage("0GB");
            quota.setUsedApiCalls(0);
        }

        Long remainingDays = tenant.getExpireTime() == null
                ? null
                : ChronoUnit.DAYS.between(LocalDate.now(), tenant.getExpireTime().toLocalDate());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId);
        body.put("tenantName", tenant.getTenantName());
        body.put("level", level);
        body.put("expireTime", tenant.getExpireTime());
        body.put("remainingDays", remainingDays);
        body.put("currentPackage", current);
        body.put("quota", quota);
        body.put("packages", packages);
        return body;
    }

    /** 购买/换挡：按套餐编码下单；线下由平台确认，在线走 core-payment。 */
    @Transactional(rollbackFor = Exception.class)
    public TenantPlanOrder createPurchase(Long tenantId, String packageCode, String payMode, String channel) {
        if (Long.valueOf(1L).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需购买档位");
        }
        SysTenantPackage pkg = packageMapper.selectOne(
                new LambdaQueryWrapper<SysTenantPackage>()
                        .eq(SysTenantPackage::getPackageCode, packageCode)
                        .eq(SysTenantPackage::getDeleted, 0)
                        .eq(SysTenantPackage::getStatus, 1));
        if (pkg == null) {
            throw BusinessException.notFound("套餐不存在或已停用：" + packageCode);
        }
        String mode = payMode == null ? "OFFLINE" : payMode.trim().toUpperCase();
        if (!"OFFLINE".equals(mode) && !"ONLINE".equals(mode)) {
            throw BusinessException.badRequest("payMode 只支持 OFFLINE / ONLINE");
        }
        if ("ONLINE".equals(mode) && (channel == null || channel.isBlank())) {
            throw BusinessException.badRequest("在线支付必须指定支付渠道");
        }
        SysTenant tenant = requireTenant(tenantId);

        TenantPlanOrder order = new TenantPlanOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("PLAN" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setFromLevel(tenant.getLevel());
        order.setToLevel(pkg.getPackageCode());
        order.setPrice(pkg.getPrice() == null ? 0L : pkg.getPrice());
        order.setYears(1);
        order.setPayMode(mode);
        order.setChannel("ONLINE".equals(mode) ? channel.trim().toUpperCase() : null);
        order.setStatus(0);
        try {
            order.setRequestedBy(cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong());
        } catch (Exception ignored) {
        }
        orderMapper.insert(order);

        if ("ONLINE".equals(mode)) {
            BigDecimal amount = BigDecimal.valueOf(order.getPrice())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            PaymentRequest request = paymentService.createPayment(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount, order.getChannel());
            order.setPaymentRequestId(request.getId());
            order.setPayUrl(request.getPayUrl());
            orderMapper.updateById(order);
        }
        return order;
    }

    /** 平台确认订单并切换档位。 */
    @Transactional(rollbackFor = Exception.class)
    public TenantPlanOrder confirmOrder(Long orderId, Long operatorId) {
        TenantPlanOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("套餐订单不存在：" + orderId);
        }
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能确认");
        }
        MyBatisPlusConfig.setTempTenantId(order.getTenantId());
        try {
            activate(order, operatorId);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
        return order;
    }

    @Transactional(rollbackFor = Exception.class)
    public void rejectOrder(Long orderId, String remark) {
        TenantPlanOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("套餐订单不存在：" + orderId);
        }
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能拒绝");
        }
        MyBatisPlusConfig.setTempTenantId(order.getTenantId());
        try {
            order.setStatus(3);
            order.setRemark(remark);
            orderMapper.updateById(order);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    /** 退款申请（core-payment 人工审批）。 */
    @Transactional(rollbackFor = Exception.class)
    public void refundOrder(Long orderId, String reason) {
        TenantPlanOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("套餐订单不存在：" + orderId);
        }
        if (order.getStatus() == null || order.getStatus() != 1) {
            throw BusinessException.badRequest("只有已支付订单可以申请退款");
        }
        MyBatisPlusConfig.setTempTenantId(order.getTenantId());
        try {
            BigDecimal amount = BigDecimal.valueOf(order.getPrice() == null ? 0L : order.getPrice())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            refundService.createRefundForBusiness(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount,
                    reason == null || reason.isBlank() ? "租户套餐退款" : reason);
            order.setStatus(4);
            order.setRemark(reason);
            orderMapper.updateById(order);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    public List<TenantPlanOrder> listOrders(Long tenantId) {
        return orderMapper.selectList(new LambdaQueryWrapper<TenantPlanOrder>()
                .eq(TenantPlanOrder::getTenantId, tenantId)
                .orderByDesc(TenantPlanOrder::getCreateTime));
    }

    public List<TenantPlanOrder> listPendingOrders() {
        return orderMapper.selectPendingIgnoreTenant();
    }

    /** 在线支付对账：支付成功后切档。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void reconcileOnlineOrders() {
        List<TenantPlanOrder> pending;
        try {
            pending = orderMapper.selectPendingIgnoreTenant();
        } catch (Exception e) {
            log.warn("租户套餐在线对账读取失败: {}", e.getMessage());
            return;
        }
        for (TenantPlanOrder order : pending) {
            if (!"ONLINE".equalsIgnoreCase(order.getPayMode()) || order.getPaymentRequestId() == null) {
                continue;
            }
            MyBatisPlusConfig.setTempTenantId(order.getTenantId());
            try {
                PaymentRequest req = paymentService.getPaymentRequest(order.getPaymentRequestId());
                if (req == null) {
                    continue;
                }
                Integer st = req.getStatus();
                if (st != null && st == 2) {
                    activate(order, null);
                } else if (st != null && (st == 3 || st == 4)) {
                    order.setStatus(3);
                    order.setRemark("在线支付失败/已取消");
                    orderMapper.updateById(order);
                }
            } catch (Exception e) {
                log.warn("租户套餐在线对账失败: orderNo={}, {}", order.getOrderNo(), e.getMessage());
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }

    // ==================== 内部 ====================

    private SysTenant requireTenant(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || Integer.valueOf(1).equals(tenant.getDeleted())) {
            throw BusinessException.notFound("租户不存在：" + tenantId);
        }
        return tenant;
    }

    private void activate(TenantPlanOrder order, Long operatorId) {
        SysTenantPackage pkg = packageMapper.selectOne(
                new LambdaQueryWrapper<SysTenantPackage>()
                        .eq(SysTenantPackage::getPackageCode, order.getToLevel())
                        .eq(SysTenantPackage::getDeleted, 0));
        if (pkg == null) {
            throw BusinessException.notFound("套餐不存在：" + order.getToLevel());
        }
        SysTenant tenant = requireTenant(order.getTenantId());
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime base = tenant.getExpireTime() != null && tenant.getExpireTime().isAfter(now)
                ? tenant.getExpireTime()
                : now;
        LocalDateTime expire;
        String type = pkg.getPurchaseType() == null ? "yearly" : pkg.getPurchaseType();
        switch (type) {
            case "monthly" -> expire = base.plusMonths(1);
            case "perpetual" -> expire = null;
            default -> expire = base.plusYears(1);
        }

        tenantMapper.update(null, new LambdaUpdateWrapper<SysTenant>()
                .eq(SysTenant::getId, order.getTenantId())
                .set(SysTenant::getLevel, order.getToLevel())
                .set(SysTenant::getExpireTime, expire)
                .set(SysTenant::getUpdateTime, now));

        tenantModuleService.assignModulesForLevel(order.getTenantId(), order.getToLevel());
        moduleEntitlementService.evictTenant(order.getTenantId());
        mallSubscriptionService.syncWithLevel(order.getTenantId());

        order.setStatus(1);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(now);
        orderMapper.updateById(order);
        log.info("租户套餐已切换: tenantId={}, {} -> {}, expire={}",
                order.getTenantId(), order.getFromLevel(), order.getToLevel(), expire);
    }
}
