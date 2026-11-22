package cn.aiedge.crosstenant.service;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crosstenant.dto.ChannelRoutingDtos;
import cn.aiedge.crosstenant.mapper.ChannelProductAuthorizationMapper;
import cn.aiedge.crosstenant.mapper.ChannelTerritoryMapper;
import cn.aiedge.crosstenant.mapper.DiversionAlertMapper;
import cn.aiedge.crosstenant.mapper.OrderRouteMapper;
import cn.aiedge.crosstenant.mapper.TenantChannelMapper;
import cn.aiedge.crosstenant.mapper.TenantChannelMessageMapper;
import cn.aiedge.crosstenant.model.ChannelProductAuthorization;
import cn.aiedge.crosstenant.model.ChannelTerritory;
import cn.aiedge.crosstenant.model.DiversionAlert;
import cn.aiedge.crosstenant.model.OrderRoute;
import cn.aiedge.crosstenant.model.TenantChannel;
import cn.aiedge.crosstenant.model.TenantChannelMessage;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 下行业务：区域定义、商品/区域授权、订单路由；管控：串货识别与留证。
 *
 * <p>所有跨租户动作都要求 {@code tenant_link} 为 ACTIVE 且 {@code share_route} /
 * {@code share_diversion} 为真；路由不复制订单所有权，只记录履约事实。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelRouteService {

    private final ChannelTerritoryMapper territoryMapper;
    private final ChannelProductAuthorizationMapper authorizationMapper;
    private final OrderRouteMapper routeMapper;
    private final DiversionAlertMapper alertMapper;
    private final TenantLinkService tenantLinkService;
    private final SaleOrderMapper saleOrderMapper;
    private final SaleOrderItemMapper saleOrderItemMapper;
    private final PartyMapper partyMapper;
    private final TenantChannelMapper channelMapper;
    private final TenantChannelMessageMapper channelMessageMapper;

    // ───────── 区域 ─────────

    public List<ChannelTerritory> territories() {
        Long me = requireTenantId();
        return territoryMapper.selectList(new LambdaQueryWrapper<ChannelTerritory>()
                .eq(ChannelTerritory::getTenantId, me)
                .orderByAsc(ChannelTerritory::getCode));
    }

    @Transactional(rollbackFor = Exception.class)
    public ChannelTerritory saveTerritory(ChannelRoutingDtos.TerritoryRequest request) {
        Long me = requireTenantId();
        if (request == null || !StringUtils.hasText(request.getCode()) || !StringUtils.hasText(request.getName())) {
            throw BusinessException.badRequest("code、name 不能为空");
        }
        ChannelTerritory row;
        if (request.getId() != null) {
            row = territoryMapper.selectById(request.getId());
            if (row == null || !Objects.equals(row.getTenantId(), me)) {
                throw BusinessException.notFound("区域不存在");
            }
        } else {
            Long exists = territoryMapper.selectCount(new LambdaQueryWrapper<ChannelTerritory>()
                    .eq(ChannelTerritory::getTenantId, me)
                    .eq(ChannelTerritory::getCode, request.getCode()));
            if (exists != null && exists > 0) {
                throw BusinessException.badRequest("区域编码已存在：" + request.getCode());
            }
            row = new ChannelTerritory();
            row.setTenantId(me);
            row.setCreateTime(LocalDateTime.now());
        }
        row.setCode(request.getCode());
        row.setName(request.getName());
        row.setParentId(request.getParentId());
        row.setRegionNames(request.getRegionNames());
        row.setStatus(request.getStatus() == null ? 0 : request.getStatus());
        row.setUpdateTime(LocalDateTime.now());
        if (row.getId() == null) {
            territoryMapper.insert(row);
        } else {
            territoryMapper.updateById(row);
        }
        return row;
    }

    public void deleteTerritory(Long id) {
        Long me = requireTenantId();
        ChannelTerritory row = territoryMapper.selectById(id);
        if (row == null || !Objects.equals(row.getTenantId(), me)) {
            throw BusinessException.notFound("区域不存在");
        }
        territoryMapper.deleteById(id);
    }

    // ───────── 授权 ─────────

    public List<ChannelProductAuthorization> authorizations(Long dealerTenantId) {
        Long me = requireTenantId();
        return authorizationMapper.selectList(new LambdaQueryWrapper<ChannelProductAuthorization>()
                .eq(ChannelProductAuthorization::getTenantId, me)
                .eq(dealerTenantId != null, ChannelProductAuthorization::getDealerTenantId, dealerTenantId)
                .orderByDesc(ChannelProductAuthorization::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public ChannelProductAuthorization saveAuthorization(ChannelRoutingDtos.AuthorizationRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getDealerTenantId() == null || request.getProductId() == null) {
            throw BusinessException.badRequest("dealerTenantId、productId 不能为空");
        }
        if (Objects.equals(me, request.getDealerTenantId())) {
            throw BusinessException.badRequest("不能授权给自己");
        }
        tenantLinkService.requireActive(me, request.getDealerTenantId(), TenantLinkService.Feature.ROUTE);

        ChannelProductAuthorization row;
        if (request.getId() != null) {
            row = authorizationMapper.selectById(request.getId());
            if (row == null || !Objects.equals(row.getTenantId(), me)) {
                throw BusinessException.notFound("授权不存在");
            }
        } else {
            row = new ChannelProductAuthorization();
            row.setTenantId(me);
            row.setCreateTime(LocalDateTime.now());
        }
        row.setDealerTenantId(request.getDealerTenantId());
        row.setProductId(request.getProductId());
        row.setTerritoryId(request.getTerritoryId());
        row.setTerritoryCode(request.getTerritoryCode());
        row.setPricePolicy(request.getPricePolicy());
        row.setEffectiveFrom(request.getEffectiveFrom());
        row.setEffectiveTo(request.getEffectiveTo());
        row.setStatus(request.getStatus() == null ? 0 : request.getStatus());
        row.setUpdateTime(LocalDateTime.now());
        if (row.getId() == null) {
            authorizationMapper.insert(row);
        } else {
            authorizationMapper.updateById(row);
        }
        return row;
    }

    public void deleteAuthorization(Long id) {
        Long me = requireTenantId();
        ChannelProductAuthorization row = authorizationMapper.selectById(id);
        if (row == null || !Objects.equals(row.getTenantId(), me)) {
            throw BusinessException.notFound("授权不存在");
        }
        authorizationMapper.deleteById(id);
    }

    // ───────── 订单路由（下行） ─────────

    @Transactional(rollbackFor = Exception.class)
    public OrderRoute createRoute(ChannelRoutingDtos.RouteRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getDealerTenantId() == null || request.getProductId() == null) {
            throw BusinessException.badRequest("dealerTenantId、productId 不能为空");
        }
        tenantLinkService.requireActive(me, request.getDealerTenantId(), TenantLinkService.Feature.ROUTE);

        ChannelProductAuthorization auth = findAuthorization(me, request.getDealerTenantId(), request.getProductId());
        if (auth == null) {
            throw BusinessException.forbidden("该经销商未被授权销售此商品");
        }
        LocalDate today = LocalDate.now();
        if ((auth.getEffectiveFrom() != null && today.isBefore(auth.getEffectiveFrom()))
                || (auth.getEffectiveTo() != null && today.isAfter(auth.getEffectiveTo()))) {
            throw BusinessException.forbidden("授权不在有效期内");
        }
        String territoryCode = StringUtils.hasText(request.getTerritoryCode())
                ? request.getTerritoryCode() : auth.getTerritoryCode();

        OrderRoute route = new OrderRoute();
        route.setSourceTenantId(me);
        route.setDealerTenantId(request.getDealerTenantId());
        route.setSourceOrderNo(request.getSourceOrderNo());
        route.setCustomerName(request.getCustomerName());
        route.setCustomerPhone(request.getCustomerPhone());
        route.setProductId(request.getProductId());
        route.setQuantity(request.getQuantity());
        route.setAmount(request.getAmount());
        route.setShipToRegion(request.getShipToRegion());
        route.setTerritoryCode(territoryCode);
        route.setStatus(OrderRoute.STATUS_PENDING);
        route.setReason(request.getReason());
        route.setCreatedBy(loginUserId());
        route.setCreateTime(LocalDateTime.now());
        route.setUpdateTime(LocalDateTime.now());
        routeMapper.insert(route);
        log.info("[订单路由] source={} dealer={} product={} route={}", me, request.getDealerTenantId(),
                request.getProductId(), route.getId());
        return route;
    }

    public List<OrderRoute> routes(String direction) {
        Long me = requireTenantId();
        LambdaQueryWrapper<OrderRoute> wrapper = new LambdaQueryWrapper<>();
        if ("incoming".equalsIgnoreCase(direction)) {
            wrapper.eq(OrderRoute::getDealerTenantId, me);
        } else {
            wrapper.eq(OrderRoute::getSourceTenantId, me);
        }
        return routeMapper.selectList(wrapper.orderByDesc(OrderRoute::getId));
    }

    /** 经销商接受：在自己的账本生成草稿订单，并在协同管道里回复厂家。 */
    @Transactional(rollbackFor = Exception.class)
    public OrderRoute accept(Long id) {
        OrderRoute route = transition(id, OrderRoute.STATUS_PENDING, OrderRoute.STATUS_ACCEPTED, null);
        route.setResultOrderNo(createDealerOrder(route));
        routeMapper.updateById(route);
        notifyChannel(route, "经销商已接受路由单，已生成订单 " + route.getResultOrderNo());
        return route;
    }

    /** 经销商拒绝：在管道里把原因回复给厂家。 */
    @Transactional(rollbackFor = Exception.class)
    public OrderRoute reject(Long id, String reason) {
        OrderRoute route = transition(id, OrderRoute.STATUS_PENDING, OrderRoute.STATUS_REJECTED, reason);
        notifyChannel(route, "经销商拒绝路由单：" + (reason == null ? "未说明原因" : reason));
        return route;
    }

    @Transactional(rollbackFor = Exception.class)
    public OrderRoute deliver(Long id) {
        return transition(id, OrderRoute.STATUS_ACCEPTED, OrderRoute.STATUS_DELIVERED, null);
    }

    private OrderRoute transition(Long id, String from, String to, String reason) {
        Long me = requireTenantId();
        OrderRoute route = routeMapper.selectById(id);
        if (route == null) {
            throw BusinessException.notFound("路由单不存在");
        }
        if (!Objects.equals(route.getDealerTenantId(), me)) {
            throw BusinessException.forbidden("只有目标经销商可以处理该路由单");
        }
        if (!from.equals(route.getStatus())) {
            throw BusinessException.badRequest("当前状态为 " + route.getStatus() + "，不能改为 " + to);
        }
        route.setStatus(to);
        route.setReason(reason);
        LocalDateTime now = LocalDateTime.now();
        if (OrderRoute.STATUS_ACCEPTED.equals(to)) {
            route.setAcceptedAt(now);
        }
        if (OrderRoute.STATUS_DELIVERED.equals(to)) {
            route.setDeliveredAt(now);
        }
        route.setUpdateTime(now);
        routeMapper.updateById(route);
        return route;
    }

    // ───────── 串货：上报与核查（平台不判定） ─────────

    /** 发现方把线索上报给上游/厂家；平台只记录线索与证据。 */
    @Transactional(rollbackFor = Exception.class)
    public DiversionAlert reportDiversion(ChannelRoutingDtos.DiversionReportRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getTargetTenantId() == null || request.getSellerTenantId() == null) {
            throw BusinessException.badRequest("targetTenantId、sellerTenantId 不能为空");
        }
        if (Objects.equals(me, request.getTargetTenantId())) {
            throw BusinessException.badRequest("不能上报给自己");
        }
        tenantLinkService.requireActive(me, request.getTargetTenantId(), TenantLinkService.Feature.DIVERSION);

        DiversionAlert alert = new DiversionAlert();
        alert.setReporterTenantId(me);
        alert.setTargetTenantId(request.getTargetTenantId());
        alert.setSellerTenantId(request.getSellerTenantId());
        alert.setProductId(request.getProductId());
        alert.setOrderNo(request.getOrderNo());
        alert.setShipToRegion(request.getShipToRegion());
        alert.setExpectedTerritory(request.getTerritoryCode());
        alert.setReporterNote(request.getReporterNote());
        alert.setEvidence(request.getEvidence());
        alert.setStatus("REPORTED");
        alert.setCreateTime(LocalDateTime.now());
        alertMapper.insert(alert);
        log.info("[串货上报] reporter={} target={} seller={} product={}",
                me, request.getTargetTenantId(), request.getSellerTenantId(), request.getProductId());
        return alert;
    }

    /** 上游/厂家填写核查结论；平台只保存，不产生结论。 */
    @Transactional(rollbackFor = Exception.class)
    public DiversionAlert determine(Long id, ChannelRoutingDtos.DiversionDetermineRequest request) {
        Long me = requireTenantId();
        DiversionAlert alert = alertMapper.selectById(id);
        if (alert == null) {
            throw BusinessException.notFound("上报记录不存在");
        }
        if (!Objects.equals(alert.getTargetTenantId(), me)) {
            throw BusinessException.forbidden("只有上报对象（上游/厂家）可以填写核查结论");
        }
        String determination = request == null ? null : request.getDetermination();
        if (!List.of("CONFIRMED", "NOT_DIVERSION", "INCONCLUSIVE").contains(determination)) {
            throw BusinessException.badRequest("determination 只能是 CONFIRMED / NOT_DIVERSION / INCONCLUSIVE");
        }
        alert.setDetermination(determination);
        alert.setDeterminationNote(request.getNote());
        alert.setDeterminedBy(loginUserId());
        alert.setDeterminedAt(LocalDateTime.now());
        // 平台只记录「上报对象已处理」；不表达平台对合法性的判断
        alert.setStatus("HANDLED");
        alertMapper.updateById(alert);
        return alert;
    }

    public List<DiversionAlert> alerts() {
        Long me = requireTenantId();
        return alertMapper.selectList(new LambdaQueryWrapper<DiversionAlert>()
                .and(w -> w.eq(DiversionAlert::getReporterTenantId, me)
                        .or().eq(DiversionAlert::getSellerTenantId, me)
                        .or().eq(DiversionAlert::getTargetTenantId, me))
                .orderByDesc(DiversionAlert::getId));
    }

    /** 经销商接受后在经销商账本生成草稿订单（临时租户上下文，finally 清理）。 */
    private String createDealerOrder(OrderRoute route) {
        Long dealer = route.getDealerTenantId();
        MyBatisPlusConfig.setTempTenantId(dealer);
        try {
            Party customer = findOrCreateCustomer(route);
            LocalDateTime now = LocalDateTime.now();
            SaleOrder order = new SaleOrder();
            order.setTenantId(dealer);
            order.setOrderNo("XT" + System.currentTimeMillis());
            order.setOrderDate(LocalDate.now());
            order.setStatus(0);
            order.setCustomerId(customer.getId());
            order.setBillAmount(route.getAmount());
            order.setTotalQuantity(route.getQuantity());
            order.setRemark("来源租户 " + route.getSourceTenantId() + " 的路由单 " + route.getId());
            order.setCreateTime(now);
            order.setUpdateTime(now);
            saleOrderMapper.insert(order);

            SaleOrderItem item = new SaleOrderItem();
            item.setOrderId(order.getId());
            item.setLineNo(1);
            item.setProductId(route.getProductId());
            item.setQuantity(route.getQuantity());
            item.setAmount(route.getAmount());
            saleOrderItemMapper.insert(item);
            return order.getOrderNo();
        } finally {
            MyBatisPlusConfig.clearTempTenantId();
        }
    }

    private Party findOrCreateCustomer(OrderRoute route) {
        String name = StringUtils.hasText(route.getCustomerName()) ? route.getCustomerName() : "路由客户";
        Party party = partyMapper.selectOne(new LambdaQueryWrapper<Party>()
                .eq(Party::getTenantId, route.getDealerTenantId())
                .eq(Party::getPartyName, name)
                .last("LIMIT 1"));
        if (party != null) {
            return party;
        }
        LocalDateTime now = LocalDateTime.now();
        party = new Party();
        party.setTenantId(route.getDealerTenantId());
        party.setPartyCode("XT" + route.getId());
        party.setPartyName(name);
        party.setPartyType(1);
        party.setPhone(route.getCustomerPhone());
        party.setCreateTime(now);
        party.setUpdateTime(now);
        partyMapper.insert(party);
        return party;
    }

    /** 接受/拒绝的回复写进协同管道（需双方已开通管道能力）。 */
    private void notifyChannel(OrderRoute route, String content) {
        Long a = route.getSourceTenantId();
        Long b = route.getDealerTenantId();
        if (!tenantLinkService.isEnabled(a, b, TenantLinkService.Feature.CHANNEL)) {
            return;
        }
        cn.aiedge.crosstenant.model.TenantLink link = tenantLinkService.findByPair(a, b);
        if (link == null) {
            return;
        }
        TenantChannel channel = channelMapper.selectOne(new LambdaQueryWrapper<TenantChannel>()
                .eq(TenantChannel::getTenantLinkId, link.getId()));
        LocalDateTime now = LocalDateTime.now();
        if (channel == null) {
            channel = new TenantChannel();
            channel.setTenantLinkId(link.getId());
            channel.setLowTenantId(link.getLowTenantId());
            channel.setHighTenantId(link.getHighTenantId());
            channel.setStatus("OPEN");
            channel.setCreateTime(now);
            channel.setUpdateTime(now);
            channelMapper.insert(channel);
        }
        TenantChannelMessage message = new TenantChannelMessage();
        message.setChannelId(channel.getId());
        message.setSenderTenantId(b);
        message.setSenderName("系统");
        message.setMsgType("SYSTEM");
        message.setContent(content);
        message.setCreateTime(now);
        channelMessageMapper.insert(message);

        channel.setLastMessageAt(now);
        channel.setLastMessagePreview(content.length() <= 120 ? content : content.substring(0, 120));
        channel.setUpdateTime(now);
        channelMapper.updateById(channel);
    }

    private ChannelProductAuthorization findAuthorization(Long owner, Long dealer, Long productId) {
        return authorizationMapper.selectOne(new LambdaQueryWrapper<ChannelProductAuthorization>()
                .eq(ChannelProductAuthorization::getTenantId, owner)
                .eq(ChannelProductAuthorization::getDealerTenantId, dealer)
                .eq(ChannelProductAuthorization::getProductId, productId)
                .eq(ChannelProductAuthorization::getStatus, 0)
                .orderByDesc(ChannelProductAuthorization::getId)
                .last("LIMIT 1"));
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    private Long loginUserId() {
        try {
            return cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }
}
