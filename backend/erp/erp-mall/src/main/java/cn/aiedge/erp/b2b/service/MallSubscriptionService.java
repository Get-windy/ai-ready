package cn.aiedge.erp.b2b.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dao.ErpProductMall;
import cn.aiedge.erp.b2b.dao.ErpProductMallMapper;
import cn.aiedge.erp.b2b.mapper.MallPurchaseOrderMapper;
import cn.aiedge.erp.b2b.mapper.MallSubscriptionMapper;
import cn.aiedge.erp.b2b.model.MallPurchaseOrder;
import cn.aiedge.erp.b2b.model.MallSubscription;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.service.PaymentService;
import cn.aiedge.payment.service.RefundService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 商城订阅：SKU 额度、免费续订、购买/确认/退款、到期停用与在线支付对账。
 *
 * <p><b>2026-12-05 用户口径</b>：</p>
 * <ul>
 *   <li>三档都能用商城；企业版无限量免费，不设到期；</li>
 *   <li>基础版/专业版 ≤100 SKU 免费，按年续订，累计最多免费 3 年；</li>
 *   <li>≤1000 SKU 500 元/年；&gt;1000 SKU 1000 元/年；</li>
 *   <li>购买支持线下确认与在线支付（渠道由 core-payment 提供，后续接真实渠道）；</li>
 *   <li>到期停用商城；未到期超过额度只允许查看/下架，禁止新增上架。</li>
 * </ul>
 *
 * <p><b>SKU 口径</b>：{@code v_mall_product} 中 {@code status = 'ON_SHELF'} 的商品数。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallSubscriptionService {

    public static final String PLAN_FREE = "FREE";
    public static final String PLAN_PAID = "PAID";
    public static final String PLAN_ENTERPRISE = "ENTERPRISE";

    public static final int FREE_SKU_LIMIT = 100;
    public static final int PAID_SKU_LIMIT = 1000;
    public static final int MAX_FREE_YEARS = 3;

    /** 分：500 元 / 1000 元 */
    public static final long PRICE_LE_1000 = 50_000L;
    public static final long PRICE_GT_1000 = 100_000L;

    private static final String BIZ_TYPE = "MALL_SUBSCRIPTION";

    private final MallSubscriptionMapper subscriptionMapper;
    private final MallPurchaseOrderMapper orderMapper;
    private final ErpProductMallMapper productMallMapper;
    private final TenantMapper tenantMapper;
    private final PaymentService paymentService;
    private final RefundService refundService;

    /** 当前会话租户；取不到直接拒绝（订阅/商城都是租户级数据）。 */
    public Long currentTenantId() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId == null) {
            throw new BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    /** 读取（必要时初始化）租户订阅；企业版自动为无限免费。 */
    @Transactional(rollbackFor = Exception.class)
    public MallSubscription getOrCreate(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || Integer.valueOf(1).equals(tenant.getDeleted())) {
            throw BusinessException.notFound("租户不存在：" + tenantId);
        }
        // 系统租户（平台自己）也按企业版无限免费处理，便于平台侧订阅页正常打开
        boolean enterprise = "enterprise".equalsIgnoreCase(tenant.getLevel())
                || Long.valueOf(1L).equals(tenantId);

        MallSubscription sub = subscriptionMapper.selectOne(
                new LambdaQueryWrapper<MallSubscription>().eq(MallSubscription::getTenantId, tenantId));

        if (sub == null) {
            sub = new MallSubscription();
            sub.setTenantId(tenantId);
            sub.setPlanType(enterprise ? PLAN_ENTERPRISE : PLAN_FREE);
            sub.setSkuLimit(enterprise ? Integer.MAX_VALUE : FREE_SKU_LIMIT);
            sub.setAnnualPrice(0L);
            sub.setStartTime(LocalDateTime.now());
            sub.setExpireTime(enterprise ? null : LocalDateTime.now().plusYears(1));
            sub.setFreeYearsUsed(enterprise ? 0 : 1);
            sub.setStatus(1);
            subscriptionMapper.insert(sub);
            return sub;
        }

        boolean currentEnterprise = PLAN_ENTERPRISE.equalsIgnoreCase(sub.getPlanType());
        if (enterprise && !currentEnterprise) {
            sub.setPlanType(PLAN_ENTERPRISE);
            sub.setSkuLimit(Integer.MAX_VALUE);
            sub.setAnnualPrice(0L);
            sub.setExpireTime(null);
            sub.setStatus(1);
            sub.setFreeYearsUsed(0);
            subscriptionMapper.updateById(sub);
        } else if (!enterprise && currentEnterprise) {
            // 企业版降到基础/专业：从免费首年重新开始
            sub.setPlanType(PLAN_FREE);
            sub.setSkuLimit(FREE_SKU_LIMIT);
            sub.setAnnualPrice(0L);
            sub.setStartTime(LocalDateTime.now());
            sub.setExpireTime(LocalDateTime.now().plusYears(1));
            sub.setFreeYearsUsed(1);
            sub.setStatus(1);
            subscriptionMapper.updateById(sub);
        }
        return sub;
    }

    /** 当前店铺在售（ON_SHELF）商品数。 */
    public int skuCount(Long tenantId) {
        Long count = productMallMapper.selectCount(
                new LambdaQueryWrapper<ErpProductMall>()
                        .eq(ErpProductMall::getTenantId, tenantId)
                        .eq(ErpProductMall::getDeleted, 0)
                        .eq(ErpProductMall::getStatus, "ON_SHELF"));
        long value = count == null ? 0L : count;
        return (int) Math.min(value, Integer.MAX_VALUE);
    }

    /** 订阅总览（前端订阅页）。 */
    public Map<String, Object> status(Long tenantId) {
        MallSubscription sub = getOrCreate(tenantId);
        int sku = skuCount(tenantId);
        boolean enterprise = PLAN_ENTERPRISE.equalsIgnoreCase(sub.getPlanType());
        boolean expired = sub.getExpireTime() != null && sub.getExpireTime().isBefore(LocalDateTime.now());
        Long daysToExpire = sub.getExpireTime() == null
                ? null
                : ChronoUnit.DAYS.between(LocalDate.now(), sub.getExpireTime().toLocalDate());
        int used = sub.getFreeYearsUsed() == null ? 0 : sub.getFreeYearsUsed();
        boolean canFreeRenew = !enterprise
                && PLAN_FREE.equalsIgnoreCase(sub.getPlanType())
                && sku <= FREE_SKU_LIMIT
                && used < MAX_FREE_YEARS;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId);
        body.put("enterprise", enterprise);
        body.put("planType", sub.getPlanType());
        body.put("status", sub.getStatus());
        body.put("skuLimit", sub.getSkuLimit());
        body.put("skuCount", sku);
        body.put("annualPrice", sub.getAnnualPrice());
        body.put("startTime", sub.getStartTime());
        body.put("expireTime", sub.getExpireTime());
        body.put("expired", expired);
        body.put("daysToExpire", daysToExpire);
        body.put("freeYearsUsed", used);
        body.put("maxFreeYears", MAX_FREE_YEARS);
        body.put("canFreeRenew", canFreeRenew);
        body.put("priceLe1000", PRICE_LE_1000);
        body.put("priceGt1000", PRICE_GT_1000);
        return body;
    }

    /**
     * 免费续订：仅 FREE 套餐、SKU≤100、累计免费未满 3 年。
     * 到期时间从「现在/原到期时间」中较晚者起顺延 1 年。
     */
    @Transactional(rollbackFor = Exception.class)
    public MallSubscription freeRenew(Long tenantId) {
        MallSubscription sub = getOrCreate(tenantId);
        if (PLAN_ENTERPRISE.equalsIgnoreCase(sub.getPlanType())) {
            throw BusinessException.badRequest("企业版为无限量免费，无需续订");
        }
        if (!PLAN_FREE.equalsIgnoreCase(sub.getPlanType())) {
            throw BusinessException.badRequest("当前为付费套餐，请走购买/续费流程");
        }
        if (skuCount(tenantId) > FREE_SKU_LIMIT) {
            throw BusinessException.badRequest("在售 SKU 已超过 100，不能使用免费续订；请购买付费套餐");
        }
        int used = sub.getFreeYearsUsed() == null ? 0 : sub.getFreeYearsUsed();
        if (used >= MAX_FREE_YEARS) {
            throw BusinessException.badRequest("免费期已满 3 年，请购买付费套餐");
        }
        LocalDateTime base = sub.getExpireTime() != null && sub.getExpireTime().isAfter(LocalDateTime.now())
                ? sub.getExpireTime()
                : LocalDateTime.now();
        sub.setExpireTime(base.plusYears(1));
        sub.setFreeYearsUsed(used + 1);
        sub.setStatus(1);
        subscriptionMapper.updateById(sub);
        log.info("商城免费续订: tenantId={}, newExpire={}, freeYearsUsed={}",
                tenantId, sub.getExpireTime(), sub.getFreeYearsUsed());
        return sub;
    }

    /**
     * 创建购买订单。
     *
     * @param payMode OFFLINE（平台确认）/ ONLINE（在线支付）
     * @param channel 在线支付渠道，如 WECHAT / ALIPAY；OFFLINE 可空
     */
    @Transactional(rollbackFor = Exception.class)
    public MallPurchaseOrder createPurchase(Long tenantId, String payMode, String channel) {
        MallSubscription sub = getOrCreate(tenantId);
        if (PLAN_ENTERPRISE.equalsIgnoreCase(sub.getPlanType())) {
            throw BusinessException.badRequest("企业版为无限量免费，无需购买");
        }
        String mode = payMode == null ? "OFFLINE" : payMode.trim().toUpperCase();
        if (!"OFFLINE".equals(mode) && !"ONLINE".equals(mode)) {
            throw BusinessException.badRequest("payMode 只支持 OFFLINE / ONLINE");
        }
        if ("ONLINE".equals(mode) && (channel == null || channel.isBlank())) {
            throw BusinessException.badRequest("在线支付必须指定支付渠道");
        }

        int sku = skuCount(tenantId);
        boolean gt1000 = sku > PAID_SKU_LIMIT;
        int limit = gt1000 ? Integer.MAX_VALUE : PAID_SKU_LIMIT;
        long price = gt1000 ? PRICE_GT_1000 : PRICE_LE_1000;

        MallPurchaseOrder order = new MallPurchaseOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("MALLSUB" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setSkuLimit(limit);
        order.setAnnualPrice(price);
        order.setYears(1);
        order.setPayMode(mode);
        order.setChannel("ONLINE".equals(mode) ? channel.trim().toUpperCase() : null);
        order.setStatus(0);
        try {
            order.setRequestedBy(cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong());
        } catch (Exception ignored) {
            // 定时/内部调用可能没有登录态
        }
        orderMapper.insert(order);

        if ("ONLINE".equals(mode)) {
            BigDecimal amount = BigDecimal.valueOf(price)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            PaymentRequest request = paymentService.createPayment(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount, order.getChannel());
            order.setPaymentRequestId(request.getId());
            order.setPayUrl(request.getPayUrl());
            orderMapper.updateById(order);
            log.info("商城订阅在线支付单创建: tenantId={}, orderNo={}, paymentRequestId={}, channel={}",
                    tenantId, order.getOrderNo(), request.getId(), order.getChannel());
        } else {
            log.info("商城订阅线下购买申请: tenantId={}, orderNo={}, price={}", tenantId, order.getOrderNo(), price);
        }
        return order;
    }

    /** 平台确认订单（线下收款 / 在线支付人工核查）并开通订阅。 */
    @Transactional(rollbackFor = Exception.class)
    public MallPurchaseOrder confirmOrder(Long orderId, Long operatorId) {
        MallPurchaseOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("商城订阅订单不存在：" + orderId);
        }
        if (order.getStatus() == null || order.getStatus() != 0) {
            throw BusinessException.badRequest("订单状态不是待支付，不能确认");
        }
        MyBatisPlusConfig.setTempTenantId(order.getTenantId());
        try {
            activatePaid(order, operatorId);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
        return order;
    }

    /** 平台拒绝订单。 */
    @Transactional(rollbackFor = Exception.class)
    public void rejectOrder(Long orderId, String remark) {
        MallPurchaseOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("商城订阅订单不存在：" + orderId);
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

    /**
     * 退款：交给 core-payment 的退款申请（MALL_SUBSCRIPTION），由平台人工审批。
     * 订阅本身不在这里立即降级，审批通过后由平台按需处理。
     */
    @Transactional(rollbackFor = Exception.class)
    public void refundOrder(Long orderId, String reason) {
        MallPurchaseOrder order = orderMapper.selectByIdIgnoreTenant(orderId);
        if (order == null) {
            throw BusinessException.notFound("商城订阅订单不存在：" + orderId);
        }
        if (order.getStatus() == null || order.getStatus() != 1) {
            throw BusinessException.badRequest("只有已支付订单可以申请退款");
        }
        MyBatisPlusConfig.setTempTenantId(order.getTenantId());
        try {
            BigDecimal amount = BigDecimal.valueOf(order.getAnnualPrice() == null ? 0L : order.getAnnualPrice())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            refundService.createRefundForBusiness(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount,
                    reason == null || reason.isBlank() ? "商城订阅退款" : reason);
            order.setStatus(4);
            order.setRemark(reason);
            orderMapper.updateById(order);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    public List<MallPurchaseOrder> listOrders(Long tenantId) {
        return orderMapper.selectList(new LambdaQueryWrapper<MallPurchaseOrder>()
                .eq(MallPurchaseOrder::getTenantId, tenantId)
                .orderByDesc(MallPurchaseOrder::getCreateTime));
    }

    public List<MallPurchaseOrder> listPendingOrders() {
        return orderMapper.selectPendingIgnoreTenant();
    }

    /** 即将到期的订阅（提醒任务用，跨租户）。 */
    public List<MallSubscription> listExpiring(int days) {
        return subscriptionMapper.selectExpiringIgnoreTenant(days);
    }

    public void markReminded(Long subscriptionId, LocalDate date) {
        subscriptionMapper.markRemindedIgnoreTenant(subscriptionId, date);
    }

    /** 租户等级变化后同步订阅类型（企业版无限免费 / 其它免费套餐）。 */
    public void syncWithLevel(Long tenantId) {
        getOrCreate(tenantId);
    }

    /** 商城访问闸门：过期/停用直接 403。 */
    public void assertActive(Long tenantId) {
        if (tenantId == null) {
            return;
        }
        MallSubscription sub = getOrCreate(tenantId);
        if (PLAN_ENTERPRISE.equalsIgnoreCase(sub.getPlanType())) {
            return;
        }
        if (sub.getStatus() != null && sub.getStatus() == 0) {
            throw BusinessException.forbidden("商城订阅已停用，请续订或购买后使用");
        }
        if (sub.getExpireTime() != null && sub.getExpireTime().isBefore(LocalDateTime.now())) {
            throw BusinessException.forbidden("商城订阅已于 " + sub.getExpireTime().toLocalDate()
                    + " 到期，请续订或购买后使用");
        }
    }

    /** 上架前校验 SKU 额度；已上架商品编辑不受影响。 */
    public void assertCanAddSku(Long tenantId) {
        MallSubscription sub = getOrCreate(tenantId);
        int limit = sub.getSkuLimit() == null ? FREE_SKU_LIMIT : sub.getSkuLimit();
        if (limit == Integer.MAX_VALUE) {
            return;
        }
        int current = skuCount(tenantId);
        if (current >= limit) {
            throw BusinessException.forbidden("商城在售 SKU 已达上限（" + limit + "），"
                    + "请先下架商品或购买更高额度套餐");
        }
    }

    // ==================== 内部 ====================

    private void activatePaid(MallPurchaseOrder order, Long operatorId) {
        MallSubscription sub = getOrCreate(order.getTenantId());
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime base = sub.getExpireTime() != null && sub.getExpireTime().isAfter(now)
                ? sub.getExpireTime()
                : now;
        int years = order.getYears() == null || order.getYears() < 1 ? 1 : order.getYears();
        sub.setPlanType(PLAN_PAID);
        sub.setSkuLimit(order.getSkuLimit());
        sub.setAnnualPrice(order.getAnnualPrice());
        sub.setStartTime(sub.getStartTime() == null ? now : sub.getStartTime());
        sub.setExpireTime(base.plusYears(years));
        sub.setStatus(1);
        subscriptionMapper.updateById(sub);

        order.setStatus(1);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(now);
        orderMapper.updateById(order);
        log.info("商城订阅已开通: tenantId={}, orderNo={}, skuLimit={}, expire={}",
                order.getTenantId(), order.getOrderNo(), order.getSkuLimit(), sub.getExpireTime());
    }

    /**
     * 在线支付对账：支付模块回调把 payment_request 置为已支付后，这里补开通订阅。
     * 每分钟扫一次待支付订单；支付状态 3/4 视为失败。
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void reconcileOnlineOrders() {
        List<MallPurchaseOrder> pending;
        try {
            pending = orderMapper.selectPendingIgnoreTenant();
        } catch (Exception e) {
            log.warn("商城订阅在线对账读取待支付订单失败: {}", e.getMessage());
            return;
        }
        if (pending == null || pending.isEmpty()) {
            return;
        }
        for (MallPurchaseOrder order : pending) {
            if (!"ONLINE".equalsIgnoreCase(order.getPayMode()) || order.getPaymentRequestId() == null) {
                continue;
            }
            MyBatisPlusConfig.setTempTenantId(order.getTenantId());
            try {
                PaymentRequest request = paymentService.getPaymentRequest(order.getPaymentRequestId());
                if (request == null) {
                    continue;
                }
                Integer st = request.getStatus();
                if (st != null && st == 2) {
                    activatePaid(order, null);
                } else if (st != null && (st == 3 || st == 4)) {
                    order.setStatus(3);
                    order.setRemark("在线支付失败/已取消");
                    orderMapper.updateById(order);
                }
            } catch (Exception e) {
                log.warn("商城订阅在线对账失败: orderNo={}, {}", order.getOrderNo(), e.getMessage());
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }
}
