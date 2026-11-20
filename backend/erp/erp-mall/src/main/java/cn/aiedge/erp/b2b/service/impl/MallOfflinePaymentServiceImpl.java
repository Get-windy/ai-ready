package cn.aiedge.erp.b2b.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMall;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMallMapper;
import cn.aiedge.erp.b2b.dto.OfflinePaymentCreateRequest;
import cn.aiedge.erp.b2b.dto.OfflinePaymentDTO;
import cn.aiedge.erp.b2b.mapper.MallPaymentRecordMapper;
import cn.aiedge.erp.b2b.mapper.ShopConfigMapper;
import cn.aiedge.erp.b2b.mapper.ShopUserMapper;
import cn.aiedge.erp.b2b.model.MallPaymentRecord;
import cn.aiedge.erp.b2b.model.ShopConfig;
import cn.aiedge.erp.b2b.model.ShopUser;
import cn.aiedge.erp.b2b.service.MallOfflinePaymentService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 商城线下付款 / 账期确认实现。
 *
 * <p><b>安全与幂等口径</b>：</p>
 * <ul>
 *   <li>发起：按现有商城身份取法（会话 activePartyId → shop_user.partyId → 登录ID）
 *       校验订单归属，并显式校验租户；金额取订单总额快照。</li>
 *   <li>确认：先锁订单行（{@code FOR UPDATE}）再读支付单，串行化并发确认；
 *       金额与订单再次比对；支付单状态用 {@code WHERE status='PENDING'} 条件更新，
 *       重复确认走幂等返回；已取消/订单已收款但支付单仍待确认一律拒绝。</li>
 *   <li>只有确认成功才改订单支付状态；买家端没有任何"改单为已支付"的通道。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallOfflinePaymentServiceImpl implements MallOfflinePaymentService {

    private static final String CHANNEL_OFFLINE = MallPaymentRecord.CHANNEL_OFFLINE;
    private static final String STATUS_PENDING = MallPaymentRecord.STATUS_PENDING;
    private static final String STATUS_CONFIRMED = MallPaymentRecord.STATUS_CONFIRMED;
    private static final String STATUS_CANCELLED = MallPaymentRecord.STATUS_CANCELLED;

    /** erp_sale_order.status：待审批 */
    private static final int ORDER_STATUS_PENDING_APPROVAL = 1;
    /** erp_sale_order.status：已取消 */
    private static final int ORDER_STATUS_CANCELLED = 6;
    /** erp_sale_order.payment_status：已支付 */
    private static final int PAYMENT_STATUS_PAID = 2;

    private static final int REMARK_MAX_LENGTH = 500;

    private final ErpSaleOrderMallMapper erpSaleOrderMapper;
    private final MallPaymentRecordMapper paymentRecordMapper;
    private final ShopUserMapper shopUserMapper;
    private final ShopConfigMapper shopConfigMapper;

    // ==================== 买家发起 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflinePaymentDTO createOfflinePayment(OfflinePaymentCreateRequest request) {
        if (request == null || request.getOrderId() == null) {
            throw BusinessException.badRequest("订单ID不能为空");
        }
        Long tenantId = requireTenantId();
        Long callerPartyId = currentCallerPartyId();

        // 先锁订单行：并发重复点击「去支付」时只允许一个请求走到建单，另一请求复用在先的 PENDING。
        ErpSaleOrderMall order = lockOrder(request.getOrderId());
        if (order == null) {
            throw BusinessException.notFound("订单不存在: " + request.getOrderId());
        }
        assertSameTenant(order.getTenantId(), tenantId, "订单");
        assertOrderBelongsToCaller(order, callerPartyId);
        assertPayable(order);

        MallPaymentRecord existing = findPendingOrderPayment(tenantId, order.getId());
        if (existing != null) {
            log.info("复用待确认线下付款单: orderNo={}, paymentId={}", order.getOrderNo(), existing.getId());
            return toDto(existing, order, true);
        }

        String remark = normalizeRemark(request.getRemark());
        Long userId = currentUserId();

        MallPaymentRecord record = new MallPaymentRecord();
        record.setTenantId(tenantId);
        record.setOrderId(order.getId());
        record.setOrderNo(order.getOrderNo());
        record.setAmount(order.getTotalAmount());
        record.setChannel(CHANNEL_OFFLINE);
        record.setStatus(STATUS_PENDING);
        record.setRemark(remark);
        record.setCreatedBy(userId);
        record.setCreatedAt(LocalDateTime.now());
        record.setDeleted(0);
        paymentRecordMapper.insert(record);

        log.info("创建线下付款单: paymentId={}, orderNo={}, amount={}, tenantId={}",
                record.getId(), order.getOrderNo(), record.getAmount(), tenantId);
        return toDto(record, order, false);
    }

    // ==================== 查询 ====================

    @Override
    public OfflinePaymentDTO getPaymentStatus(Long paymentId) {
        if (paymentId == null) {
            throw BusinessException.badRequest("支付单ID不能为空");
        }
        MallPaymentRecord payment = paymentRecordMapper.selectById(paymentId);
        if (payment == null) {
            throw BusinessException.notFound("支付单不存在: " + paymentId);
        }
        ErpSaleOrderMall order = requireOrderOf(payment);
        assertCanView(order);
        return toDto(payment, order, false);
    }

    @Override
    public OfflinePaymentDTO getLatestOrderPayment(Long orderId) {
        if (orderId == null) {
            throw BusinessException.badRequest("订单ID不能为空");
        }
        ErpSaleOrderMall order = erpSaleOrderMapper.selectById(orderId);
        if (order == null) {
            throw BusinessException.notFound("订单不存在: " + orderId);
        }
        assertCanView(order);

        MallPaymentRecord latest = paymentRecordMapper.selectOne(
                new LambdaQueryWrapper<MallPaymentRecord>()
                        .eq(MallPaymentRecord::getOrderId, order.getId())
                        .eq(MallPaymentRecord::getChannel, CHANNEL_OFFLINE)
                        .orderByDesc(MallPaymentRecord::getCreatedAt)
                        .orderByDesc(MallPaymentRecord::getId)
                        .last("LIMIT 1")
        );
        // 没有支付单不是错误：前端据此展示「尚未发起付款」，订单是否已付款仍以订单状态为准。
        return latest == null ? null : toDto(latest, order, false);
    }

    @Override
    public List<OfflinePaymentDTO> listPending(int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        List<MallPaymentRecord> records = paymentRecordMapper.selectList(
                new LambdaQueryWrapper<MallPaymentRecord>()
                        .eq(MallPaymentRecord::getTenantId, requireTenantId())
                        .eq(MallPaymentRecord::getStatus, STATUS_PENDING)
                        .eq(MallPaymentRecord::getDeleted, 0)
                        .orderByDesc(MallPaymentRecord::getCreatedAt)
                        .orderByDesc(MallPaymentRecord::getId)
                        .last("LIMIT " + size)
        );
        if (records.isEmpty()) {
            return List.of();
        }
        List<Long> orderIds = records.stream().map(MallPaymentRecord::getOrderId).distinct().toList();
        Map<Long, ErpSaleOrderMall> orders = new LinkedHashMap<>();
        for (ErpSaleOrderMall order : erpSaleOrderMapper.selectBatchIds(orderIds)) {
            orders.put(order.getId(), order);
        }
        List<OfflinePaymentDTO> result = new ArrayList<>();
        for (MallPaymentRecord record : records) {
            ErpSaleOrderMall order = orders.get(record.getOrderId());
            if (order == null) {
                log.warn("待确认支付单关联订单不存在，已跳过: paymentId={}, orderId={}", record.getId(), record.getOrderId());
                continue;
            }
            result.add(toDto(record, order, false));
        }
        return result;
    }

    // ==================== 财务确认收款 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflinePaymentDTO confirmReceipt(Long paymentId) {
        if (paymentId == null) {
            throw BusinessException.badRequest("支付单ID不能为空");
        }
        Long tenantId = requireTenantId();
        Long userId = currentUserId();

        MallPaymentRecord snapshot = paymentRecordMapper.selectById(paymentId);
        if (snapshot == null) {
            throw BusinessException.notFound("支付单不存在: " + paymentId);
        }

        // 锁定顺序与发起一致：先订单、后支付单读数，避免与「发起付款」并发时建出两张单。
        ErpSaleOrderMall order = lockOrder(snapshot.getOrderId());
        if (order == null) {
            throw BusinessException.notFound("支付单关联的订单不存在: " + snapshot.getOrderId());
        }
        MallPaymentRecord payment = paymentRecordMapper.selectById(paymentId);
        if (payment == null) {
            throw BusinessException.notFound("支付单不存在: " + paymentId);
        }

        assertSameTenant(payment.getTenantId(), tenantId, "支付单");
        assertSameTenant(order.getTenantId(), tenantId, "订单");
        if (!Objects.equals(payment.getOrderId(), order.getId())) {
            throw BusinessException.badRequest("支付单与订单不匹配，拒绝确认");
        }

        if (STATUS_CANCELLED.equals(payment.getStatus())) {
            throw BusinessException.badRequest("支付单已取消，不能确认收款");
        }
        if (STATUS_CONFIRMED.equals(payment.getStatus())) {
            // 幂等：重复点击/网关重试返回同一结果，不再重复累加收款。
            log.info("支付单已确认，幂等返回: paymentId={}, orderNo={}", paymentId, order.getOrderNo());
            return toDto(payment, order, true);
        }
        if (!STATUS_PENDING.equals(payment.getStatus())) {
            throw BusinessException.badRequest("支付单状态异常，无法确认: " + payment.getStatus());
        }
        if (order.getStatus() != null && order.getStatus() == ORDER_STATUS_CANCELLED) {
            throw BusinessException.badRequest("订单已取消，不能确认收款");
        }
        if (order.getPaymentStatus() != null && order.getPaymentStatus() == PAYMENT_STATUS_PAID) {
            // 订单已经通过其它路径（如管理端收款/在线回调）记过收款：此时再确认这张线下单
            // 会造成重复收款，必须人工核对，不能静默成功。
            throw BusinessException.badRequest("订单已收款，但该支付单仍为待确认，请人工核对后再处理");
        }

        BigDecimal amount = payment.getAmount();
        BigDecimal orderAmount = order.getTotalAmount();
        if (amount == null || orderAmount == null || amount.compareTo(orderAmount) != 0) {
            throw BusinessException.badRequest(String.format(
                    "支付单金额与订单金额不一致，禁止确认：支付单=%s，订单=%s", amount, orderAmount));
        }

        // 条件更新：只有仍为 PENDING 的那一次能成功；并发的第二次会拿到 0 行后走幂等分支。
        int updated = paymentRecordMapper.update(null,
                new LambdaUpdateWrapper<MallPaymentRecord>()
                        .eq(MallPaymentRecord::getId, paymentId)
                        .eq(MallPaymentRecord::getStatus, STATUS_PENDING)
                        .set(MallPaymentRecord::getStatus, STATUS_CONFIRMED)
                        .set(MallPaymentRecord::getConfirmedBy, userId)
                        .set(MallPaymentRecord::getConfirmedAt, LocalDateTime.now())
        );
        if (updated == 0) {
            MallPaymentRecord latest = paymentRecordMapper.selectById(paymentId);
            if (latest != null && STATUS_CONFIRMED.equals(latest.getStatus())) {
                log.info("并发确认命中幂等分支: paymentId={}", paymentId);
                return toDto(latest, order, true);
            }
            throw BusinessException.badRequest("支付单状态已变化，请刷新后重试");
        }

        // 同一事务内推进订单：payment_status=2（已支付）、status=1（待审批）。
        order.setReceivedAmount(orderAmount);
        order.setPaymentStatus(PAYMENT_STATUS_PAID);
        int currentStatus = order.getStatus() == null ? 0 : order.getStatus();
        order.setStatus(Math.max(currentStatus, ORDER_STATUS_PENDING_APPROVAL));
        order.setExtInfo("{\"originalMallStatus\":\"PAID\",\"source\":\"b2b_mall\"}");
        order.setUpdateBy(userId);
        order.setUpdateTime(LocalDateTime.now());
        erpSaleOrderMapper.updateById(order);

        log.info("线下付款确认收款成功: paymentId={}, orderNo={}, amount={}, confirmedBy={}",
                paymentId, order.getOrderNo(), amount, userId);

        MallPaymentRecord saved = paymentRecordMapper.selectById(paymentId);
        return toDto(saved != null ? saved : payment, order, false);
    }

    // ==================== 身份 / 归属校验 ====================

    /**
     * 当前租户取值必须与租户拦截器**同一口径**（{@link MyBatisPlusConfig#getCurrentTenantIdValue()}）：
     * 平台超管切换活动租户时，会话里的 tenantId 与拦截器实际注入值可能不同，
     * 若两处各取一份，会出现「查询按 A 租户、校验按 B 租户」的误判。
     */
    private Long requireTenantId() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录后再操作");
        }
        return tenantId;
    }

    private Long currentUserId() {
        return cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
    }

    /**
     * 当前调用者的买家身份 —— 与 {@code MallOrderServiceImpl#currentCallerPartyId()} **同一口径**：
     * 会话 activePartyId → shop_user.partyId → 登录ID（下单兜底值）。
     * 两处若用不同口径，会出现「订单列表看得到、付款说无权」。
     */
    private Long currentCallerPartyId() {
        Long userId = currentUserId();
        Object activeObj = cn.dev33.satoken.stp.StpUtil.getSession().get("activePartyId");
        if (activeObj instanceof Number) {
            return ((Number) activeObj).longValue();
        }
        if (activeObj != null) {
            try {
                return Long.parseLong(activeObj.toString());
            } catch (NumberFormatException ignored) {
                // 非法会话值按后续兜底处理
            }
        }
        ShopUser user = shopUserMapper.selectById(userId);
        if (user != null && user.getPartyId() != null) {
            return user.getPartyId();
        }
        return userId;
    }

    private void assertOrderBelongsToCaller(ErpSaleOrderMall order, Long callerPartyId) {
        if (!Objects.equals(order.getCustomerId(), callerPartyId)) {
            log.warn("越权发起线下付款被拒: orderId={}, orderCustomerId={}, caller={}",
                    order.getId(), order.getCustomerId(), callerPartyId);
            throw BusinessException.forbidden("无权操作该订单");
        }
    }

    /**
     * 支付单查询：买家本人，或具备商城订单查看/收款权限的管理员可看。
     * 管理端复用已有权限码，不新造权限。
     */
    private void assertCanView(ErpSaleOrderMall order) {
        try {
            if (Objects.equals(order.getCustomerId(), currentCallerPartyId())) {
                return;
            }
        } catch (Exception ignored) {
            // 非商城会话（如 ERP 管理员）没有 shop_user 行，继续走权限判定
        }
        if (hasAnyPermission("mall:order:payment", "mall:order:list", "mall:order:detail")) {
            return;
        }
        throw BusinessException.forbidden("无权查看该支付单");
    }

    private boolean hasAnyPermission(String... codes) {
        for (String code : codes) {
            try {
                if (cn.dev33.satoken.stp.StpUtil.hasPermission(code)) {
                    return true;
                }
            } catch (Exception ignored) {
                // 无权限上下文时按无权限处理（fail-closed）
            }
        }
        return false;
    }

    private ErpSaleOrderMall requireOrderOf(MallPaymentRecord payment) {
        ErpSaleOrderMall order = erpSaleOrderMapper.selectById(payment.getOrderId());
        if (order == null) {
            throw BusinessException.notFound("支付单关联的订单不存在: " + payment.getOrderId());
        }
        assertSameTenant(order.getTenantId(), payment.getTenantId(), "订单");
        return order;
    }

    private void assertSameTenant(Long actual, Long expected, String subject) {
        if (expected == null || actual == null || !expected.equals(actual)) {
            log.warn("跨租户访问被拒: {} actualTenant={}, sessionTenant={}", subject, actual, expected);
            throw BusinessException.forbidden("无权访问该" + subject);
        }
    }

    // ==================== 订单状态 ====================

    /** 锁订单行（当前租户由租户拦截器自动注入）；不存在返回 null。 */
    private ErpSaleOrderMall lockOrder(Long orderId) {
        return erpSaleOrderMapper.selectOne(
                new LambdaQueryWrapper<ErpSaleOrderMall>()
                        .eq(ErpSaleOrderMall::getId, orderId)
                        .last("FOR UPDATE")
        );
    }

    private void assertPayable(ErpSaleOrderMall order) {
        if (order.getPaymentStatus() != null && order.getPaymentStatus() == PAYMENT_STATUS_PAID) {
            throw BusinessException.badRequest("订单已支付，无需重复付款");
        }
        if (order.getStatus() != null && order.getStatus() == ORDER_STATUS_CANCELLED) {
            throw BusinessException.badRequest("订单已取消，不能发起付款");
        }
        String mallStatus = resolveMallStatus(order);
        if (!"PENDING_PAYMENT".equals(mallStatus)) {
            throw BusinessException.badRequest("当前订单状态不可发起付款: " + mallStatus);
        }
        if (order.getTotalAmount() == null || order.getTotalAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("订单金额无效，无法发起付款");
        }
    }

    /** 与 MallOrderServiceImpl#toMallStatus 同口径：优先 extInfo.originalMallStatus，缺失时按 erp 状态推断。 */
    private String resolveMallStatus(ErpSaleOrderMall order) {
        String ext = order.getExtInfo();
        if (ext != null && ext.contains("\"originalMallStatus\"")) {
            try {
                // 用正则而不是 indexOf(':' + 2)：JSON 允许冒号后有空格，
                // 按固定偏移取值会把开头的空格/引号一并吞进来，导致状态判断错误。
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"originalMallStatus\"\\s*:\\s*\"([^\"]+)\"")
                        .matcher(ext);
                if (m.find()) {
                    return m.group(1);
                }
            } catch (Exception e) {
                log.warn("解析 extInfo.originalMallStatus 失败: orderId={}", order.getId(), e);
            }
        }
        switch (order.getStatus() == null ? 0 : order.getStatus()) {
            case 0:  return "PENDING_PAYMENT";
            case 1:  return "PAID";
            case 2:  return "APPROVED";
            case 3:  return "SHIPPED";
            case 4:
            case 5:  return "COMPLETED";
            case 6:  return "CANCELLED";
            default: return "PENDING_PAYMENT";
        }
    }

    private MallPaymentRecord findPendingOrderPayment(Long tenantId, Long orderId) {
        return paymentRecordMapper.selectOne(
                new LambdaQueryWrapper<MallPaymentRecord>()
                        .eq(MallPaymentRecord::getTenantId, tenantId)
                        .eq(MallPaymentRecord::getOrderId, orderId)
                        .eq(MallPaymentRecord::getChannel, CHANNEL_OFFLINE)
                        .eq(MallPaymentRecord::getStatus, STATUS_PENDING)
                        .last("LIMIT 1")
        );
    }

    private String normalizeRemark(String remark) {
        if (remark == null) {
            return null;
        }
        String trimmed = remark.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > REMARK_MAX_LENGTH) {
            throw BusinessException.badRequest("备注过长，最多 " + REMARK_MAX_LENGTH + " 个字符");
        }
        return trimmed;
    }

    // ==================== DTO 装配 ====================

    private OfflinePaymentDTO toDto(MallPaymentRecord payment, ErpSaleOrderMall order, boolean reused) {
        OfflinePaymentDTO dto = new OfflinePaymentDTO();
        dto.setPaymentId(payment.getId());
        dto.setOrderId(payment.getOrderId());
        dto.setOrderNo(payment.getOrderNo());
        dto.setAmount(payment.getAmount());
        dto.setChannel(payment.getChannel());
        dto.setStatus(payment.getStatus());
        dto.setStatusText(statusText(payment.getStatus()));
        dto.setRemark(payment.getRemark());
        dto.setCreatedAt(payment.getCreatedAt());
        dto.setConfirmedBy(payment.getConfirmedBy());
        dto.setConfirmedAt(payment.getConfirmedAt());
        dto.setOrderStatus(resolveMallStatus(order));
        dto.setOrderPaymentStatus(order.getPaymentStatus());
        dto.setReused(reused);
        dto.setGuidance(buildGuidance(payment, order));
        return dto;
    }

    private OfflinePaymentDTO.Guidance buildGuidance(MallPaymentRecord payment, ErpSaleOrderMall order) {
        OfflinePaymentDTO.Guidance g = new OfflinePaymentDTO.Guidance();
        String shopName = shopName(order.getTenantId());
        g.setTitle(shopName + " 线下付款");
        g.setChannelLabel("线下转账 / 业务员代收");
        g.setAmount(payment.getAmount());
        g.setOrderNo(order.getOrderNo());
        g.setStatusText(statusText(payment.getStatus()));

        List<String> tips = new ArrayList<>();
        tips.add("请通过银行转账/对公汇款，或联系业务员代收完成付款。");
        tips.add("转账时请备注订单号 " + order.getOrderNo() + "，便于财务核对。");
        tips.add("付款后请点击「刷新状态」；财务确认收款前，订单仍显示为待付款。");
        tips.add("如需对公账户信息或收款凭证，请联系业务员或商城客服。");
        g.setTips(tips);
        return g;
    }

    private String shopName(Long tenantId) {
        try {
            ShopConfig config = shopConfigMapper.selectOne(
                    new LambdaQueryWrapper<ShopConfig>().eq(ShopConfig::getTenantId, tenantId));
            if (config != null && config.getShopName() != null && !config.getShopName().isBlank()) {
                return config.getShopName();
            }
        } catch (Exception e) {
            log.warn("读取商城名称失败: tenantId={}", tenantId, e);
        }
        return "商城";
    }

    private String statusText(String status) {
        if (STATUS_CONFIRMED.equals(status)) {
            return "已确认收款";
        }
        if (STATUS_CANCELLED.equals(status)) {
            return "已取消";
        }
        if (STATUS_PENDING.equals(status)) {
            return "待财务确认";
        }
        return status;
    }
}
