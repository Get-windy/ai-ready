package cn.aiedge.crosstenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crosstenant.model.TenantLink;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import cn.aiedge.crosstenant.dto.CollabDtos;
import cn.aiedge.crosstenant.mapper.ProductCertificateMapper;
import cn.aiedge.crosstenant.mapper.TenantChannelMapper;
import cn.aiedge.crosstenant.mapper.TenantChannelMessageMapper;
import cn.aiedge.crosstenant.model.ProductCertificate;
import cn.aiedge.crosstenant.model.TenantChannel;
import cn.aiedge.crosstenant.model.TenantChannelMessage;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 跨租户只读数据：订单、对账汇总、库存、价格。
 *
 * <p><b>三重闸门</b>：
 * <ol>
 *   <li>双方协议 ACTIVE 且对应 feature 开关为真；</li>
 *   <li>库存/价格还必须在拥有方显式共享的商品范围内；</li>
 *   <li>只读「对方账本里关联本租户的往来单位」产生的数据，读不到对方其它客户。</li>
 * </ol>
 * 读取时用临时租户上下文，`finally` 清理，绝不写进当前会话。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CrossTenantService {

    private final TenantLinkService tenantLinkService;
    private final PartyMapper partyMapper;
    private final SaleOrderMapper saleOrderMapper;
    private final StockMapper stockMapper;
    private final ProductMapper productMapper;
    private final PricingService pricingService;
    private final ProductCertificateMapper certificateMapper;
    private final TenantChannelMapper channelMapper;
    private final TenantChannelMessageMapper channelMessageMapper;
    private final cn.aiedge.base.mapper.SysUserMapper sysUserMapper;

    public List<Map<String, Object>> orders(Long partnerTenantId, Integer limit) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.ORDERS);
        audit(me, partnerTenantId, "ORDERS");
        int size = Math.min(Math.max(1, limit == null ? 50 : limit), 200);
        return withTenant(partnerTenantId, () -> {
            List<Long> partyIds = linkedPartyIds(me);
            if (partyIds.isEmpty()) {
                return List.<Map<String, Object>>of();
            }
            LambdaQueryWrapper<SaleOrder> wrapper = new LambdaQueryWrapper<SaleOrder>()
                    .in(SaleOrder::getCustomerId, partyIds);
            applyOrderScope(wrapper, link);
            return saleOrderMapper.selectList(wrapper
                            .orderByDesc(SaleOrder::getId)
                            .last("LIMIT " + size))
                    .stream().map(this::orderView).toList();
        });
    }

    /** 对账概览：按状态汇总订单数与金额，给出未收金额。 */
    public Map<String, Object> reconciliation(Long partnerTenantId) {
        Long me = requireTenantId();
        tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.RECONCILIATION);
        audit(me, partnerTenantId, "RECONCILIATION");
        return withTenant(partnerTenantId, () -> {
            List<Long> partyIds = linkedPartyIds(me);
            Map<String, Object> out = new LinkedHashMap<>();
            if (partyIds.isEmpty()) {
                out.put("orderCount", 0);
                out.put("billAmount", BigDecimal.ZERO);
                out.put("receivedAmount", BigDecimal.ZERO);
                out.put("openAmount", BigDecimal.ZERO);
                out.put("byStatus", List.of());
                return out;
            }
            LambdaQueryWrapper<SaleOrder> wrapper = new LambdaQueryWrapper<SaleOrder>()
                    .in(SaleOrder::getCustomerId, partyIds);
            applyOrderScope(wrapper, tenantLinkService.findByPair(me, partnerTenantId));
            List<SaleOrder> list = saleOrderMapper.selectList(wrapper);
            Map<Integer, BigDecimal> billByStatus = new LinkedHashMap<>();
            Map<Integer, Integer> countByStatus = new LinkedHashMap<>();
            BigDecimal bill = BigDecimal.ZERO;
            BigDecimal received = BigDecimal.ZERO;
            for (SaleOrder order : list) {
                BigDecimal b = nvl(order.getBillAmount());
                BigDecimal r = nvl(order.getReceivedAmount());
                bill = bill.add(b);
                received = received.add(r);
                billByStatus.merge(order.getStatus(), b, BigDecimal::add);
                countByStatus.merge(order.getStatus(), 1, Integer::sum);
            }
            List<Map<String, Object>> byStatus = new ArrayList<>();
            billByStatus.forEach((status, amount) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("status", status);
                row.put("count", countByStatus.getOrDefault(status, 0));
                row.put("billAmount", amount);
                byStatus.add(row);
            });
            out.put("orderCount", list.size());
            out.put("billAmount", bill);
            out.put("receivedAmount", received);
            out.put("openAmount", bill.subtract(received));
            out.put("byStatus", byStatus);
            return out;
        });
    }

    public List<Map<String, Object>> inventory(Long partnerTenantId, List<Long> productIds) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.INVENTORY);
        List<Long> allowed = requireSharedProducts(link, partnerTenantId, productIds);
        audit(me, partnerTenantId, "INVENTORY");
        return withTenant(partnerTenantId, () -> stockMapper.selectList(
                        new LambdaQueryWrapper<Stock>().in(Stock::getProductId, allowed))
                .stream().map(s -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("productId", s.getProductId());
                    row.put("productName", s.getProductName());
                    row.put("productCode", s.getProductCode());
                    row.put("warehouseName", s.getWarehouseName());
                    row.put("availableQuantity", s.getAvailableQuantity());
                    row.put("unit", s.getUnit());
                    return row;
                }).toList());
    }

    public List<Map<String, Object>> prices(Long partnerTenantId, List<Long> productIds) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.PRICES);
        List<Long> allowed = requireSharedProducts(link, partnerTenantId, productIds);
        audit(me, partnerTenantId, "PRICES");
        return withTenant(partnerTenantId, () -> {
            List<Long> partyIds = linkedPartyIds(me);
            Long customerId = partyIds.isEmpty() ? null : partyIds.get(0);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Long productId : allowed) {
                PricingResult resolved = pricingService.resolve(productId, customerId, "SALE", null, null);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("productId", productId);
                row.put("resolved", resolved.resolved());
                row.put("price", resolved.price());
                row.put("source", resolved.source());
                out.add(row);
            }
            return out;
        });
    }

    /** 商品信息（代卖/铺货）：只读，且必须在对方共享的商品范围内。 */
    public List<Map<String, Object>> products(Long partnerTenantId, List<Long> productIds) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.PRODUCTS);
        List<Long> allowed = requireSharedProducts(link, partnerTenantId, productIds);
        audit(me, partnerTenantId, "PRODUCTS");
        return withTenant(partnerTenantId, () -> productMapper.selectList(
                        new LambdaQueryWrapper<Product>().in(Product::getId, allowed))
                .stream().map(p -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("productId", p.getId());
                    row.put("productCode", p.getProductCode());
                    row.put("productName", p.getProductName());
                    row.put("spec", p.getSpec());
                    row.put("unit", p.getUnit());
                    row.put("barcode", p.getBarcode());
                    row.put("imageUrl", p.getImageUrl());
                    row.put("standardPrice", p.getStandardPrice());
                    row.put("wholesalePrice", p.getWholesalePrice());
                    return row;
                }).toList());
    }

    /** 检测报告（随货通行）：按共享商品读取。 */
    public List<Map<String, Object>> certificates(Long partnerTenantId, List<Long> productIds) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.CERTIFICATES);
        List<Long> allowed = requireSharedProducts(link, partnerTenantId, productIds);
        audit(me, partnerTenantId, "CERTIFICATES");
        return withTenant(partnerTenantId, () -> certificateMapper.selectList(
                        new LambdaQueryWrapper<ProductCertificate>()
                                .in(ProductCertificate::getProductId, allowed)
                                .eq(ProductCertificate::getShareToPartners, true)
                                .orderByDesc(ProductCertificate::getId))
                .stream().map(this::certificateView).toList());
    }

    /** 登记本方商品的检测报告/资质。 */
    public Map<String, Object> createCertificate(CollabDtos.CertificateRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getProductId() == null
                || !StringUtils.hasText(request.getTitle()) || !StringUtils.hasText(request.getFileUrl())) {
            throw BusinessException.badRequest("productId、title、fileUrl 不能为空");
        }
        ProductCertificate cert = new ProductCertificate();
        cert.setTenantId(me);
        cert.setProductId(request.getProductId());
        cert.setBatchNo(request.getBatchNo());
        cert.setCertType(StringUtils.hasText(request.getCertType()) ? request.getCertType() : "INSPECTION");
        cert.setTitle(request.getTitle());
        cert.setIssuer(request.getIssuer());
        cert.setFileUrl(request.getFileUrl());
        cert.setIssueDate(request.getIssueDate());
        cert.setExpiryDate(request.getExpiryDate());
        cert.setShareToPartners(!Boolean.FALSE.equals(request.getShareToPartners()));
        cert.setCreateTime(LocalDateTime.now());
        cert.setUpdateTime(LocalDateTime.now());
        certificateMapper.insert(cert);
        return certificateView(cert);
    }

    public List<Map<String, Object>> myCertificates() {
        Long me = requireTenantId();
        return certificateMapper.selectList(new LambdaQueryWrapper<ProductCertificate>()
                        .eq(ProductCertificate::getTenantId, me)
                        .orderByDesc(ProductCertificate::getId))
                .stream().map(this::certificateView).toList();
    }

    /** 协同管道：协议生效后自动创建（一对租户一条线程）。 */
    public Map<String, Object> channel(Long partnerTenantId) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.CHANNEL);
        TenantChannel channel = getOrCreateChannel(link);
        return channelView(channel, me);
    }

    public List<Map<String, Object>> channelMessages(Long partnerTenantId, Long beforeId, Integer limit) {
        Long me = requireTenantId();
        TenantLink link = tenantLinkService.requireActive(me, partnerTenantId, TenantLinkService.Feature.CHANNEL);
        TenantChannel channel = getOrCreateChannel(link);
        int size = Math.min(Math.max(1, limit == null ? 50 : limit), 200);
        return channelMessageMapper.selectList(new LambdaQueryWrapper<TenantChannelMessage>()
                        .eq(TenantChannelMessage::getChannelId, channel.getId())
                        .lt(beforeId != null && beforeId > 0, TenantChannelMessage::getId, beforeId)
                        .orderByDesc(TenantChannelMessage::getId)
                        .last("LIMIT " + size))
                .stream().map(this::channelMessageView).toList();
    }

    /** 在管道里发一条消息；可带商品/订单/批次/附件，平台不预定义处理流程。 */
    public Map<String, Object> sendChannelMessage(CollabDtos.ChannelMessageRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getPartnerTenantId() == null
                || (!StringUtils.hasText(request.getContent()) && !StringUtils.hasText(request.getAttachmentUrl()))) {
            throw BusinessException.badRequest("partnerTenantId 与 content/attachmentUrl 不能同时为空");
        }
        TenantLink link = tenantLinkService.requireActive(me, request.getPartnerTenantId(),
                TenantLinkService.Feature.CHANNEL);
        TenantChannel channel = getOrCreateChannel(link);
        Long userId = loginUserId();
        TenantChannelMessage message = new TenantChannelMessage();
        message.setChannelId(channel.getId());
        message.setSenderTenantId(me);
        message.setSenderUserId(userId);
        message.setSenderName(userName(userId));
        message.setMsgType(StringUtils.hasText(request.getMsgType()) ? request.getMsgType() : "TEXT");
        message.setRefProductId(request.getProductId());
        message.setRefOrderNo(request.getOrderNo());
        message.setRefBatchNo(request.getBatchNo());
        message.setContent(request.getContent());
        message.setAttachmentUrl(request.getAttachmentUrl());
        message.setCreateTime(LocalDateTime.now());
        channelMessageMapper.insert(message);

        LocalDateTime now = LocalDateTime.now();
        channel.setLastMessageAt(now);
        channel.setLastMessagePreview(preview(request.getContent(), message.getMsgType()));
        channel.setUpdateTime(now);
        channelMapper.updateById(channel);
        log.info("[协同管道] tenant={} partner={} channel={} type={}",
                me, request.getPartnerTenantId(), channel.getId(), message.getMsgType());
        return channelMessageView(message);
    }

    private TenantChannel getOrCreateChannel(TenantLink link) {
        TenantChannel channel = channelMapper.selectOne(new LambdaQueryWrapper<TenantChannel>()
                .eq(TenantChannel::getTenantLinkId, link.getId()));
        if (channel != null) {
            return channel;
        }
        LocalDateTime now = LocalDateTime.now();
        channel = new TenantChannel();
        channel.setTenantLinkId(link.getId());
        channel.setLowTenantId(link.getLowTenantId());
        channel.setHighTenantId(link.getHighTenantId());
        channel.setStatus("OPEN");
        channel.setCreateTime(now);
        channel.setUpdateTime(now);
        channelMapper.insert(channel);
        return channel;
    }

    private Map<String, Object> channelView(TenantChannel channel, Long me) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", channel.getId());
        out.put("partnerTenantId", Objects.equals(channel.getLowTenantId(), me)
                ? channel.getHighTenantId() : channel.getLowTenantId());
        out.put("status", channel.getStatus());
        out.put("lastMessageAt", channel.getLastMessageAt());
        out.put("lastMessagePreview", channel.getLastMessagePreview());
        return out;
    }

    private Map<String, Object> channelMessageView(TenantChannelMessage message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", message.getId());
        out.put("senderTenantId", message.getSenderTenantId());
        out.put("senderName", message.getSenderName());
        out.put("msgType", message.getMsgType());
        out.put("productId", message.getRefProductId());
        out.put("orderNo", message.getRefOrderNo());
        out.put("batchNo", message.getRefBatchNo());
        out.put("content", message.getContent());
        out.put("attachmentUrl", message.getAttachmentUrl());
        out.put("createTime", message.getCreateTime());
        return out;
    }

    private String preview(String content, String msgType) {
        String text = StringUtils.hasText(content) ? content : "[" + msgType + "]";
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 120);
    }

    private String userName(Long userId) {
        if (userId == null) {
            return null;
        }
        cn.aiedge.base.entity.SysUser user = sysUserMapper.selectByIdIgnoreTenant(userId);
        if (user == null) {
            return null;
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }

    /** 订单共享范围：起始日期 + 状态白名单。 */
    private void applyOrderScope(LambdaQueryWrapper<SaleOrder> wrapper, TenantLink link) {
        if (link == null) {
            return;
        }
        if (link.getOrderSince() != null) {
            wrapper.ge(SaleOrder::getOrderDate, link.getOrderSince());
        }
        if (StringUtils.hasText(link.getOrderStatuses())) {
            List<Integer> statuses = Arrays.stream(link.getOrderStatuses().split(","))
                    .map(String::trim).filter(s -> !s.isEmpty())
                    .map(Integer::valueOf).toList();
            if (!statuses.isEmpty()) {
                wrapper.in(SaleOrder::getStatus, statuses);
            }
        }
    }

    private Map<String, Object> certificateView(ProductCertificate cert) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", cert.getId());
        row.put("productId", cert.getProductId());
        row.put("batchNo", cert.getBatchNo());
        row.put("certType", cert.getCertType());
        row.put("title", cert.getTitle());
        row.put("issuer", cert.getIssuer());
        row.put("fileUrl", cert.getFileUrl());
        row.put("issueDate", cert.getIssueDate());
        row.put("expiryDate", cert.getExpiryDate());
        return row;
    }

    // ───────── 内部 ─────────

    /** 对方租户账本里，关联「我」的往来单位。必须在临时租户上下文内调用。 */
    private List<Long> linkedPartyIds(Long myTenantId) {
        return partyMapper.selectList(new LambdaQueryWrapper<Party>()
                        .eq(Party::getLinkedTenantId, myTenantId))
                .stream().map(Party::getId).filter(Objects::nonNull).toList();
    }

    private List<Long> requireSharedProducts(TenantLink link, Long ownerTenantId, List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            throw BusinessException.badRequest("库存/价格共享必须指定商品（productIds）");
        }
        List<Long> allowed = tenantLinkService.sharedProductIds(link.getId(), ownerTenantId, productIds);
        if (allowed.isEmpty()) {
            throw BusinessException.forbidden("请求的商品不在对方共享范围内");
        }
        return allowed;
    }

    private <T> T withTenant(Long tenantId, Supplier<T> action) {
        MyBatisPlusConfig.setTempTenantId(tenantId);
        try {
            return action.get();
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    private Map<String, Object> orderView(SaleOrder order) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("orderNo", order.getOrderNo());
        row.put("status", order.getStatus());
        row.put("billAmount", order.getBillAmount());
        row.put("receivedAmount", order.getReceivedAmount());
        row.put("orderDate", order.getOrderDate());
        return row;
    }

    private void audit(Long me, Long partner, String feature) {
        log.info("[跨租户读取] tenant={} partner={} feature={} user={}",
                me, partner, feature, cn.dev33.satoken.stp.StpUtil.getLoginIdDefaultNull());
    }

    private Long loginUserId() {
        try {
            return cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    private BigDecimal nvl(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
