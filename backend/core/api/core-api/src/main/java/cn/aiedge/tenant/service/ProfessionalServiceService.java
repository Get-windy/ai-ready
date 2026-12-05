package cn.aiedge.tenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.service.PaymentService;
import cn.aiedge.payment.service.RefundService;
import cn.aiedge.tenant.mapper.ProfessionalServiceMapper;
import cn.aiedge.tenant.mapper.TenantServiceOrderMapper;
import cn.aiedge.tenant.model.ProfessionalService;
import cn.aiedge.tenant.model.TenantServiceOrder;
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
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 专业服务：目录、购买（线下/在线）、平台授予、确认/拒绝/退款。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProfessionalServiceService {

    private static final String BIZ_TYPE = "TENANT_SERVICE";
    private static final long SYSTEM_TENANT_ID = 1L;

    private final ProfessionalServiceMapper serviceMapper;
    private final TenantServiceOrderMapper orderMapper;
    private final TenantMapper tenantMapper;
    private final PaymentService paymentService;
    private final RefundService refundService;

    public List<ProfessionalService> catalog() {
        return serviceMapper.selectActiveIgnoreTenant();
    }

    public List<ProfessionalService> adminCatalog() {
        return serviceMapper.selectAllIgnoreTenant();
    }

    public List<TenantServiceOrder> listOrders(Long tenantId) {
        return orderMapper.selectList(new LambdaQueryWrapper<TenantServiceOrder>()
                .eq(TenantServiceOrder::getTenantId, tenantId)
                .orderByDesc(TenantServiceOrder::getCreateTime));
    }

    public List<TenantServiceOrder> listPendingOrders() {
        return orderMapper.selectPendingIgnoreTenant();
    }

    @Transactional(rollbackFor = Exception.class)
    public TenantServiceOrder purchase(Long tenantId, Long serviceId, String payMode,
                                       String channel, String contactName, String contactPhone,
                                       LocalDate scheduledDate, String remark) {
        if (Long.valueOf(SYSTEM_TENANT_ID).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需购买专业服务");
        }
        ProfessionalService service = requireService(serviceId);
        String mode = normalizePayMode(payMode, channel);

        TenantServiceOrder order = new TenantServiceOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("SVC" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setServiceId(service.getId());
        order.setServiceCode(service.getServiceCode());
        order.setServiceName(service.getServiceName());
        order.setPrice(service.getPrice() == null ? 0L : service.getPrice());
        order.setPayMode(mode);
        order.setChannel("ONLINE".equals(mode) ? channel.trim().toUpperCase() : null);
        order.setContactName(contactName);
        order.setContactPhone(contactPhone);
        order.setScheduledDate(scheduledDate);
        order.setRemark(remark);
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

    /** 平台手动授予（免费赠送/线下签约），直接确认，不经过支付。 */
    @Transactional(rollbackFor = Exception.class)
    public TenantServiceOrder grant(Long tenantId, Long serviceId, String contactName,
                                    String contactPhone, LocalDate scheduledDate,
                                    String remark, Long operatorId) {
        ProfessionalService service = requireService(serviceId);
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || Integer.valueOf(1).equals(tenant.getDeleted())) {
            throw BusinessException.notFound("租户不存在：" + tenantId);
        }
        TenantServiceOrder order = new TenantServiceOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("SVCG" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setServiceId(service.getId());
        order.setServiceCode(service.getServiceCode());
        order.setServiceName(service.getServiceName());
        order.setPrice(0L);
        order.setPayMode("GRANT");
        order.setContactName(contactName);
        order.setContactPhone(contactPhone);
        order.setScheduledDate(scheduledDate);
        order.setRemark(remark);
        order.setStatus(1);
        order.setRequestedBy(operatorId);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(LocalDateTime.now());
        MyBatisPlusConfig.setTempTenantId(tenantId);
        try {
            orderMapper.insert(order);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
        return order;
    }

    @Transactional(rollbackFor = Exception.class)
    public void confirm(Long orderId, Long operatorId) {
        TenantServiceOrder order = requireOrder(orderId);
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能确认");
        }
        withTenant(order.getTenantId(), () -> {
            order.setStatus(1);
            order.setConfirmedBy(operatorId);
            order.setConfirmedTime(LocalDateTime.now());
            orderMapper.updateById(order);
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public void reject(Long orderId, String remark) {
        TenantServiceOrder order = requireOrder(orderId);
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
    public void refund(Long orderId, String reason) {
        TenantServiceOrder order = requireOrder(orderId);
        if (order.getStatus() == null || order.getStatus() != 1) {
            throw BusinessException.badRequest("只有已确认订单可以申请退款");
        }
        withTenant(order.getTenantId(), () -> {
            if (order.getPrice() != null && order.getPrice() > 0) {
                BigDecimal amount = BigDecimal.valueOf(order.getPrice())
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                refundService.createRefundForBusiness(
                        BIZ_TYPE, order.getId(), order.getOrderNo(), amount,
                        reason == null || reason.isBlank() ? "专业服务退款" : reason);
                order.setStatus(4);
            } else {
                order.setStatus(5);
            }
            order.setRemark(reason);
            orderMapper.updateById(order);
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public ProfessionalService saveCatalog(ProfessionalService service) {
        if (service.getServiceCode() == null || service.getServiceCode().isBlank()) {
            throw BusinessException.badRequest("服务编码不能为空");
        }
        if (service.getServiceName() == null || service.getServiceName().isBlank()) {
            throw BusinessException.badRequest("服务名称不能为空");
        }
        if (service.getPrice() == null || service.getPrice() < 0) {
            throw BusinessException.badRequest("服务价格不能为负数");
        }
        service.setTenantId(0L);
        if (service.getStatus() == null) {
            service.setStatus(1);
        }
        if (service.getSortOrder() == null) {
            service.setSortOrder(0);
        }
        if (service.getId() == null) {
            serviceMapper.insert(service);
        } else {
            serviceMapper.updateById(service);
        }
        return service;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteCatalog(Long id) {
        serviceMapper.update(null, new LambdaUpdateWrapper<ProfessionalService>()
                .eq(ProfessionalService::getId, id)
                .set(ProfessionalService::getDeleted, 1)
                .set(ProfessionalService::getStatus, 0));
    }

    /** 在线支付对账：支付成功后确认服务订单。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void reconcileOnlineOrders() {
        List<TenantServiceOrder> pending;
        try {
            pending = orderMapper.selectPendingIgnoreTenant();
        } catch (Exception e) {
            log.warn("专业服务在线对账读取失败: {}", e.getMessage());
            return;
        }
        for (TenantServiceOrder order : pending) {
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
                    order.setStatus(1);
                    order.setConfirmedTime(LocalDateTime.now());
                    orderMapper.updateById(order);
                } else if (st != null && (st == 3 || st == 4)) {
                    order.setStatus(3);
                    order.setRemark("在线支付失败/已取消");
                    orderMapper.updateById(order);
                }
            });
        }
    }

    private ProfessionalService requireService(Long serviceId) {
        ProfessionalService service = serviceMapper.selectByIdIgnoreTenant(serviceId);
        if (service == null || service.getStatus() == null || service.getStatus() != 1) {
            throw BusinessException.notFound("专业服务不存在或已下架：" + serviceId);
        }
        return service;
    }

    private TenantServiceOrder requireOrder(Long orderId) {
        TenantServiceOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("专业服务订单不存在：" + orderId);
        }
        return order;
    }

    private String normalizePayMode(String payMode, String channel) {
        String mode = payMode == null ? "OFFLINE" : payMode.trim().toUpperCase();
        if (!"OFFLINE".equals(mode) && !"ONLINE".equals(mode)) {
            throw BusinessException.badRequest("payMode 只支持 OFFLINE / ONLINE");
        }
        if ("ONLINE".equals(mode) && (channel == null || channel.isBlank())) {
            throw BusinessException.badRequest("在线支付必须指定支付渠道");
        }
        return mode;
    }

    private void withTenant(Long tenantId, Runnable action) {
        MyBatisPlusConfig.setTempTenantId(tenantId);
        try {
            action.run();
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }
}
