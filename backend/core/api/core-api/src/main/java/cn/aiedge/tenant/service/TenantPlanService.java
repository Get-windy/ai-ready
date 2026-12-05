package cn.aiedge.tenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.service.MallSubscriptionService;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.aiedge.partner.service.PartnerCommissionService;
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
    private final SysUserMapper userMapper;
    private final SysTenantPackageMapper packageMapper;
    private final SysTenantQuotaMapper quotaMapper;
    private final TenantPlanOrderMapper orderMapper;
    private final TenantModuleService tenantModuleService;
    private final ModuleEntitlementService moduleEntitlementService;
    private final MallSubscriptionService mallSubscriptionService;
    private final PaymentService paymentService;
    private final RefundService refundService;
    /** 推广伙伴佣金：订单实收后入台账，退款由退款完成事件冲回。 */
    private final PartnerCommissionService partnerCommissionService;

    /** 当前档位、剩余时间、配额用量、套餐目录。 */
    public Map<String, Object> overview(Long tenantId) {
        SysTenant tenant = requireTenant(tenantId);
        String level = tenant.getLevel();
        // 套餐目录是平台资产（tenant_id=0），必须忽略租户插件；否则租户会话查不到
        List<SysTenantPackage> packages = packageMapper.selectActiveIgnoreTenant();
        SysTenantPackage current = packages.stream()
                .filter(p -> p.getPackageCode() != null && p.getPackageCode().equalsIgnoreCase(level))
                .findFirst().orElse(null);

        SysTenantQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        if (quota == null) {
            quota = new SysTenantQuota();
            quota.setTenantId(tenantId);
            quota.setMaxUsers(current == null ? null : current.getMaxUsers());
            quota.setMaxStorage(current == null || current.getStorageQuota() == null
                    ? null : current.getStorageQuota() + "GB");
            quota.setMaxApiCalls(current == null ? null : current.getApiCallLimit());
            quota.setUsedUsers(0);
            quota.setUsedStorage("0GB");
            quota.setUsedApiCalls(0);
        }

        Long remainingDays = tenant.getExpireTime() == null
                ? null
                : ChronoUnit.DAYS.between(LocalDate.now(), tenant.getExpireTime().toLocalDate());

        // 实际启用用户数（操作员席位），比定时任务维护的 used_users 更及时
        Integer usedUsers = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .eq(SysUser::getStatus, 1)).intValue();
        quota.setUsedUsers(usedUsers);

        int currentExtraUsers = quota.getExtraUsers() == null ? 0 : Math.max(0, quota.getExtraUsers());
        if (currentExtraUsers == 0 && quota.getMaxUsers() != null
                && current != null && current.getMaxUsers() != null) {
            currentExtraUsers = Math.max(0, quota.getMaxUsers() - current.getMaxUsers());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId);
        body.put("tenantName", tenant.getTenantName());
        body.put("level", level);
        body.put("expireTime", tenant.getExpireTime());
        body.put("remainingDays", remainingDays);
        body.put("trialEndTime", tenant.getTrialEndTime());
        body.put("trial", tenant.getTrialEndTime() != null
                && tenant.getTrialEndTime().isAfter(LocalDateTime.now()));
        body.put("trialRemainingDays", tenant.getTrialEndTime() == null ? null
                : Math.max(0, ChronoUnit.DAYS.between(LocalDate.now(),
                    tenant.getTrialEndTime().toLocalDate())));
        body.put("currentPackage", current);
        body.put("quota", quota);
        body.put("currentExtraUsers", currentExtraUsers);
        body.put("packages", packages);
        return body;
    }

    /** 购买/换挡：按套餐编码下单；线下由平台确认，在线走 core-payment。 */
    @Transactional(rollbackFor = Exception.class)
    public TenantPlanOrder createPurchase(Long tenantId, String packageCode, String payMode,
                                          String channel, Integer extraUsers) {
        if (Long.valueOf(1L).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需购买档位");
        }
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(packageCode);
        if (pkg == null || pkg.getStatus() == null || pkg.getStatus() != 1) {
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

        int extras = extraUsers == null ? 0 : Math.max(0, extraUsers);
        // 首年价判定：从未支付过套餐，且仍在租户注册后的第一个年度内。
        // 周期按注册时间对齐（不是自然年）；注册时间缺失时退化为「无到期时间」。
        long paidOrders = orderMapper.selectCount(new LambdaQueryWrapper<TenantPlanOrder>()
                .eq(TenantPlanOrder::getTenantId, tenantId)
                .eq(TenantPlanOrder::getStatus, 1)
                .ne(TenantPlanOrder::getOrderType, "GRANT"));
        // 从未付费购买过档位 = 首年价（试用期不计费、不改变首年资格）
        boolean firstYear = paidOrders == 0;
        long basePrice = firstYear
                ? (pkg.getFirstYearPrice() != null ? pkg.getFirstYearPrice()
                    : (pkg.getPrice() == null ? 0L : pkg.getPrice()))
                : (pkg.getPrice() == null ? 0L : pkg.getPrice());
        long extraUnit = pkg.getExtraUserPrice() == null ? 10000L : pkg.getExtraUserPrice();
        long total = basePrice + extras * extraUnit;

        TenantPlanOrder order = new TenantPlanOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("PLAN" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setOrderType("PLAN");
        order.setFromLevel(tenant.getLevel());
        order.setToLevel(pkg.getPackageCode());
        order.setFirstYear(firstYear ? 1 : 0);
        order.setBasePrice(basePrice);
        order.setIncludedUsers(pkg.getMaxUsers());
        order.setExtraUsers(extras);
        order.setExtraUserPrice(extraUnit);
        order.setPrice(total);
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

    /**
     * 年中追加操作员席位：价格按当前套餐剩余天数折算（100 元/席/年 × 剩余天数 / 365）。
     * 席位有效期跟随当前套餐到期日，不改变档位与到期时间。
     */
    @Transactional(rollbackFor = Exception.class)
    public TenantPlanOrder createSeatPurchase(Long tenantId, Integer extraUsers,
                                              String payMode, String channel) {
        if (Long.valueOf(1L).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需购买操作员席位");
        }
        int seats = extraUsers == null ? 0 : extraUsers;
        if (seats <= 0) {
            throw BusinessException.badRequest("追加操作员数量必须大于 0");
        }
        SysTenant tenant = requireTenant(tenantId);
        LocalDateTime now = LocalDateTime.now();
        if (tenant.getExpireTime() == null || !tenant.getExpireTime().isAfter(now)) {
            throw BusinessException.badRequest("当前套餐已到期，请先续费后再追加操作员");
        }
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(tenant.getLevel());
        if (pkg == null) {
            throw BusinessException.notFound("当前档位套餐不存在：" + tenant.getLevel());
        }
        long unit = pkg.getExtraUserPrice() == null ? 10000L : pkg.getExtraUserPrice();
        long remainingDays = Math.max(1,
                Math.min(365, ChronoUnit.DAYS.between(now, tenant.getExpireTime())));
        long total = BigDecimal.valueOf(unit)
                .multiply(BigDecimal.valueOf(seats))
                .multiply(BigDecimal.valueOf(remainingDays))
                .divide(BigDecimal.valueOf(365), 0, RoundingMode.HALF_UP)
                .longValue();

        String mode = payMode == null ? "OFFLINE" : payMode.trim().toUpperCase();
        if (!"OFFLINE".equals(mode) && !"ONLINE".equals(mode)) {
            throw BusinessException.badRequest("payMode 只支持 OFFLINE / ONLINE");
        }
        if ("ONLINE".equals(mode) && (channel == null || channel.isBlank())) {
            throw BusinessException.badRequest("在线支付必须指定支付渠道");
        }

        TenantPlanOrder order = new TenantPlanOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("SEAT" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setOrderType("SEAT");
        order.setFromLevel(tenant.getLevel());
        order.setToLevel(tenant.getLevel());
        order.setFirstYear(0);
        order.setBasePrice(0L);
        order.setIncludedUsers(pkg.getMaxUsers());
        order.setExtraUsers(seats);
        order.setExtraUserPrice(unit);
        order.setPrice(total);
        order.setYears(0);
        order.setPayMode(mode);
        order.setChannel("ONLINE".equals(mode) ? channel.trim().toUpperCase() : null);
        order.setStatus(0);
        try {
            order.setRequestedBy(cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong());
        } catch (Exception ignored) {
        }
        orderMapper.insert(order);

        if ("ONLINE".equals(mode)) {
            BigDecimal amount = BigDecimal.valueOf(total)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            PaymentRequest request = paymentService.createPayment(
                    BIZ_TYPE, order.getId(), order.getOrderNo(), amount, order.getChannel());
            order.setPaymentRequestId(request.getId());
            order.setPayUrl(request.getPayUrl());
            orderMapper.updateById(order);
        }
        return order;
    }

    /**
     * 平台手动授予档位（不经过支付）：可指定档位、月数与额外席位。
     * 生成 GRANT 订单并立即生效，便于平台给客户赠送/补偿/线下签约开通。
     */
    @Transactional(rollbackFor = Exception.class)
    public TenantPlanOrder grantPlan(Long tenantId, String packageCode, Integer months,
                                     Integer extraUsers, Long operatorId, String remark) {
        if (Long.valueOf(1L).equals(tenantId)) {
            throw BusinessException.badRequest("平台租户无需授予档位");
        }
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(packageCode);
        if (pkg == null) {
            throw BusinessException.notFound("套餐不存在：" + packageCode);
        }
        SysTenant tenant = requireTenant(tenantId);
        int grantMonths = months == null ? 12 : Math.max(1, months);
        SysTenantQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        int currentExtra = quota == null || quota.getExtraUsers() == null
                ? 0 : Math.max(0, quota.getExtraUsers());
        int extras = extraUsers == null ? currentExtra : Math.max(0, extraUsers);

        TenantPlanOrder order = new TenantPlanOrder();
        order.setTenantId(tenantId);
        order.setOrderNo("GRANT" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        order.setOrderType("GRANT");
        order.setFromLevel(tenant.getLevel());
        order.setToLevel(pkg.getPackageCode());
        order.setFirstYear(0);
        order.setBasePrice(0L);
        order.setIncludedUsers(pkg.getMaxUsers());
        order.setExtraUsers(extras);
        order.setExtraUserPrice(0L);
        order.setPrice(0L);
        order.setYears(0);
        order.setMonths(grantMonths);
        order.setPayMode("GRANT");
        order.setStatus(0);
        order.setRequestedBy(operatorId);
        order.setRemark(remark);

        MyBatisPlusConfig.setTempTenantId(tenantId);
        try {
            orderMapper.insert(order);
            activate(order, operatorId);
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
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
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(order.getToLevel());
        if (pkg == null) {
            throw BusinessException.notFound("套餐不存在：" + order.getToLevel());
        }
        SysTenant tenant = requireTenant(order.getTenantId());
        LocalDateTime now = LocalDateTime.now();

        // 年中追加席位：只增加配额，不切档、不改到期时间
        if ("SEAT".equalsIgnoreCase(order.getOrderType())) {
            SysTenantQuota quota = quotaMapper.selectOne(
                    new LambdaQueryWrapper<SysTenantQuota>()
                            .eq(SysTenantQuota::getTenantId, order.getTenantId()));
            int currentExtra = quota == null || quota.getExtraUsers() == null
                    ? 0 : Math.max(0, quota.getExtraUsers());
            int added = order.getExtraUsers() == null ? 0 : Math.max(0, order.getExtraUsers());
            syncQuota(order.getTenantId(), tenant, pkg, currentExtra + added);
            order.setStatus(1);
            order.setConfirmedBy(operatorId);
            order.setConfirmedTime(now);
            orderMapper.updateById(order);
            log.info("租户追加操作员席位: tenantId={}, +{}, 额外席位合计={}",
                    order.getTenantId(), added, currentExtra + added);
            return;
        }

        LocalDateTime expire;
        String type = pkg.getPurchaseType() == null ? "yearly" : pkg.getPurchaseType();
        boolean grant = "GRANT".equalsIgnoreCase(order.getOrderType());
        if (grant) {
            LocalDateTime base = tenant.getExpireTime() != null && tenant.getExpireTime().isAfter(now)
                    ? tenant.getExpireTime() : now;
            int months = order.getMonths() == null ? 12 : Math.max(1, order.getMonths());
            expire = base.plusMonths(months);
        } else if ("monthly".equals(type)) {
            LocalDateTime base = tenant.getExpireTime() != null && tenant.getExpireTime().isAfter(now)
                    ? tenant.getExpireTime() : now;
            expire = base.plusMonths(1);
        } else if ("perpetual".equals(type)) {
            expire = null;
        } else if (Integer.valueOf(1).equals(order.getFirstYear())) {
            // 首年周期：试用期结束（或现有付费到期日）起算 1 年；无试用时从当前时刻起算
            LocalDateTime start = now;
            if (tenant.getTrialEndTime() != null && tenant.getTrialEndTime().isAfter(start)) {
                start = tenant.getTrialEndTime();
            }
            if (tenant.getExpireTime() != null && tenant.getExpireTime().isAfter(start)) {
                start = tenant.getExpireTime();
            }
            expire = start.plusYears(1);
        } else {
            LocalDateTime base = tenant.getExpireTime() != null && tenant.getExpireTime().isAfter(now)
                    ? tenant.getExpireTime() : now;
            expire = base.plusYears(1);
        }

        tenantMapper.update(null, new LambdaUpdateWrapper<SysTenant>()
                .eq(SysTenant::getId, order.getTenantId())
                .set(SysTenant::getLevel, order.getToLevel())
                .set(SysTenant::getExpireTime, expire)
                .set(SysTenant::getUpdateTime, now));

        tenantModuleService.assignModulesForLevel(order.getTenantId(), order.getToLevel());
        moduleEntitlementService.evictTenant(order.getTenantId());
        mallSubscriptionService.syncWithLevel(order.getTenantId());
        syncQuota(order.getTenantId(), tenant, pkg,
                order.getExtraUsers() == null ? 0 : order.getExtraUsers());

        order.setStatus(1);
        order.setConfirmedBy(operatorId);
        order.setConfirmedTime(now);
        orderMapper.updateById(order);

        // 推广伙伴佣金：只对实际到账的档位订单生成（SEAT/GRANT 不含）。
        // 失败不能回滚套餐开通 —— 佣金可事后补算，开通失败则是用户不可用。
        try {
            partnerCommissionService.recordPlanOrderPaid(order);
        } catch (Exception e) {
            log.error("伙伴佣金生成失败（不影响套餐开通）: orderNo={}", order.getOrderNo(), e);
        }

        log.info("租户套餐已切换: tenantId={}, {} -> {}, firstYear={}, expire={}",
                order.getTenantId(), order.getFromLevel(), order.getToLevel(),
                order.getFirstYear(), expire);
    }

    /**
     * 按当前档位初始化/校准租户配额（新建租户审批、平台直接改档位时调用）。
     * 额外席位为 0；通过套餐订单开通时会叠加订单里的 extraUsers。
     */
    @Transactional(rollbackFor = Exception.class)
    public void ensureQuota(Long tenantId) {
        SysTenant tenant = requireTenant(tenantId);
        String level = tenant.getLevel() == null || tenant.getLevel().isBlank()
                ? "basic" : tenant.getLevel();
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(level);
        if (pkg == null) {
            log.warn("租户 {} 的档位 {} 没有对应套餐，跳过配额初始化", tenantId, level);
            return;
        }
        // 平台直接改档位时保留已购额外席位（它们已按剩余时间付费，到期日不变）
        SysTenantQuota existing = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        int extraUsers = existing == null || existing.getExtraUsers() == null
                ? 0 : Math.max(0, existing.getExtraUsers());
        syncQuota(tenantId, tenant, pkg, extraUsers);
    }

    private void syncQuota(Long tenantId, SysTenant tenant, SysTenantPackage pkg, int extraUsers) {
        SysTenantQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        boolean create = quota == null;
        if (create) {
            quota = new SysTenantQuota();
            quota.setTenantId(tenantId);
            quota.setUsedUsers(0);
            quota.setUsedStorage("0GB");
            quota.setUsedApiCalls(0);
        }
        quota.setTenantName(tenant.getTenantName());
        quota.setTenantCode(tenant.getTenantCode());
        int included = pkg.getMaxUsers() == null ? 0 : pkg.getMaxUsers();
        int extras = Math.max(0, extraUsers);
        quota.setExtraUsers(extras);
        quota.setMaxUsers(included + extras);
        quota.setMaxStorage(pkg.getStorageQuota() == null ? null : pkg.getStorageQuota() + "GB");
        quota.setMaxApiCalls(pkg.getApiCallLimit());
        quota.setUpdateTime(LocalDateTime.now());
        if (create) {
            quota.setCreateTime(LocalDateTime.now());
            quotaMapper.insert(quota);
        } else {
            quotaMapper.updateById(quota);
        }
    }
}
