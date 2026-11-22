package cn.aiedge.crosstenant.service;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crosstenant.dto.TenantLinkDtos;
import cn.aiedge.crosstenant.mapper.TenantLinkMapper;
import cn.aiedge.crosstenant.mapper.TenantLinkProductMapper;
import cn.aiedge.crosstenant.model.TenantLink;
import cn.aiedge.crosstenant.model.TenantLinkProduct;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 租户间共享协议（双边同意）。
 *
 * <p>规则：发起方提案 → 对方批准才 ACTIVE；任一方撤销立即失效；
 * 任何开关变更都会退回 PENDING，需要对方重新确认。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantLinkService {

    public enum Feature {
        ORDERS, RECONCILIATION, INVENTORY, PRICES, PRODUCTS, CERTIFICATES, CHANNEL, ROUTE, DIVERSION
    }

    private final TenantLinkMapper linkMapper;
    private final TenantLinkProductMapper productMapper;

    public List<TenantLinkDtos.LinkVO> listMine() {
        Long me = requireTenantId();
        return linkMapper.selectList(new LambdaQueryWrapper<TenantLink>()
                        .and(w -> w.eq(TenantLink::getLowTenantId, me).or().eq(TenantLink::getHighTenantId, me))
                        .eq(TenantLink::getDeleted, 0)
                        .orderByDesc(TenantLink::getUpdateTime))
                .stream().map(this::toVO).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public TenantLinkDtos.LinkVO propose(TenantLinkDtos.ProposeRequest request) {
        Long me = requireTenantId();
        if (request == null || request.getPartnerTenantId() == null) {
            throw BusinessException.badRequest("partnerTenantId 不能为空");
        }
        if (Objects.equals(me, request.getPartnerTenantId())) {
            throw BusinessException.badRequest("不能与自己建立跨租户协议");
        }
        TenantLink link = findByPair(me, request.getPartnerTenantId());
        boolean isNew = link == null;
        LocalDateTime now = LocalDateTime.now();
        if (isNew) {
            link = new TenantLink();
            link.setId(IdWorker.getId());
            link.setLowTenantId(Math.min(me, request.getPartnerTenantId()));
            link.setHighTenantId(Math.max(me, request.getPartnerTenantId()));
            link.setDeleted(0);
            link.setCreateTime(now);
            link.setUpdateTime(now);
            link.setProposedBy(currentUserId());
        }
        applyFlags(link, request);
        link.setInitiatorTenantId(me);
        link.setInitiatorAgreed(true);
        link.setPartnerAgreed(false);
        link.setStatus(TenantLink.STATUS_PENDING);
        link.setAgreedBy(null);
        link.setAgreedAt(null);
        link.setUpdateTime(now);
        if (isNew) {
            linkMapper.insert(link);
        } else {
            linkMapper.updateById(link);
        }
        if (request.getProductIds() != null) {
            replaceProducts(link.getId(), me, request.getProductIds());
        }
        return toVO(link);
    }

    @Transactional(rollbackFor = Exception.class)
    public TenantLinkDtos.LinkVO approve(Long id) {
        Long me = requireTenantId();
        TenantLink link = requireLink(id);
        if (Objects.equals(link.getInitiatorTenantId(), me)) {
            throw BusinessException.forbidden("不能批准自己发起的协议，需要对方租户确认");
        }
        if (!isParty(link, me)) {
            throw BusinessException.forbidden("无权操作该协议");
        }
        if (!TenantLink.STATUS_PENDING.equals(link.getStatus())) {
            throw BusinessException.badRequest("协议当前状态为 " + link.getStatus() + "，不能批准");
        }
        LocalDateTime now = LocalDateTime.now();
        link.setPartnerAgreed(true);
        link.setStatus(TenantLink.STATUS_ACTIVE);
        link.setAgreedBy(currentUserId());
        link.setAgreedAt(now);
        link.setUpdateTime(now);
        linkMapper.updateById(link);
        return toVO(link);
    }

    @Transactional(rollbackFor = Exception.class)
    public TenantLinkDtos.LinkVO reject(Long id) {
        Long me = requireTenantId();
        TenantLink link = requireLink(id);
        if (!isParty(link, me) || Objects.equals(link.getInitiatorTenantId(), me)) {
            throw BusinessException.forbidden("只有对方租户可以拒绝该协议");
        }
        link.setPartnerAgreed(false);
        link.setStatus(TenantLink.STATUS_REJECTED);
        link.setUpdateTime(LocalDateTime.now());
        linkMapper.updateById(link);
        return toVO(link);
    }

    /** 任一方撤销：立即失效（不等待对方确认）。 */
    @Transactional(rollbackFor = Exception.class)
    public TenantLinkDtos.LinkVO revoke(Long id) {
        Long me = requireTenantId();
        TenantLink link = requireLink(id);
        if (!isParty(link, me)) {
            throw BusinessException.forbidden("无权操作该协议");
        }
        link.setInitiatorAgreed(false);
        link.setPartnerAgreed(false);
        link.setStatus(TenantLink.STATUS_REVOKED);
        link.setUpdateTime(LocalDateTime.now());
        linkMapper.updateById(link);
        return toVO(link);
    }

    /** 设置本方拥有的共享商品范围（覆盖式）。 */
    @Transactional(rollbackFor = Exception.class)
    public void setProducts(Long id, List<Long> productIds) {
        Long me = requireTenantId();
        TenantLink link = requireLink(id);
        if (!isParty(link, me)) {
            throw BusinessException.forbidden("无权操作该协议");
        }
        replaceProducts(id, me, productIds);
    }

    /** 某个 feature 是否已获得双方同意。 */
    public boolean isEnabled(Long tenantA, Long tenantB, Feature feature) {
        TenantLink link = findByPair(tenantA, tenantB);
        if (link == null || !TenantLink.STATUS_ACTIVE.equals(link.getStatus())) {
            return false;
        }
        Boolean flag = switch (feature) {
            case ORDERS -> link.getShareOrders();
            case RECONCILIATION -> link.getShareReconciliation();
            case INVENTORY -> link.getShareInventory();
            case PRICES -> link.getSharePrices();
            case PRODUCTS -> link.getShareProducts();
            case CERTIFICATES -> link.getShareCertificates();
            case CHANNEL -> link.getShareChannel();
            case ROUTE -> link.getShareRoute();
            case DIVERSION -> link.getShareDiversion();
        };
        return Boolean.TRUE.equals(flag) && Boolean.TRUE.equals(link.getInitiatorAgreed())
                && Boolean.TRUE.equals(link.getPartnerAgreed());
    }

    public TenantLink findByPair(Long a, Long b) {
        if (a == null || b == null || Objects.equals(a, b)) {
            return null;
        }
        long low = Math.min(a, b);
        long high = Math.max(a, b);
        return linkMapper.selectOne(new LambdaQueryWrapper<TenantLink>()
                .eq(TenantLink::getLowTenantId, low)
                .eq(TenantLink::getHighTenantId, high)
                .eq(TenantLink::getDeleted, 0));
    }

    /** 请求的商品里，真正被拥有方共享的那些。 */
    public List<Long> sharedProductIds(Long linkId, Long ownerTenantId, List<Long> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        return productMapper.selectList(new LambdaQueryWrapper<TenantLinkProduct>()
                        .eq(TenantLinkProduct::getTenantLinkId, linkId)
                        .eq(TenantLinkProduct::getOwnerTenantId, ownerTenantId)
                        .eq(TenantLinkProduct::getDeleted, 0)
                        .in(TenantLinkProduct::getProductId, requested))
                .stream().map(TenantLinkProduct::getProductId).distinct().toList();
    }

    public TenantLink requireActive(Long a, Long b, Feature feature) {
        TenantLink link = findByPair(a, b);
        if (link == null || !isEnabled(a, b, feature)) {
            throw BusinessException.forbidden("对方租户未同意共享该数据（" + feature.name() + "）");
        }
        return link;
    }

    private void replaceProducts(Long linkId, Long ownerTenantId, List<Long> productIds) {
        productMapper.delete(new LambdaQueryWrapper<TenantLinkProduct>()
                .eq(TenantLinkProduct::getTenantLinkId, linkId)
                .eq(TenantLinkProduct::getOwnerTenantId, ownerTenantId));
        if (productIds == null || productIds.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (Long productId : productIds.stream().filter(Objects::nonNull).distinct().toList()) {
            TenantLinkProduct row = new TenantLinkProduct();
            row.setTenantLinkId(linkId);
            row.setOwnerTenantId(ownerTenantId);
            row.setProductId(productId);
            row.setDeleted(0);
            row.setCreateTime(now);
            productMapper.insert(row);
        }
    }

    private void applyFlags(TenantLink link, TenantLinkDtos.ProposeRequest request) {
        link.setShareOrders(Boolean.TRUE.equals(request.getShareOrders()));
        link.setShareReconciliation(Boolean.TRUE.equals(request.getShareReconciliation()));
        link.setShareInventory(Boolean.TRUE.equals(request.getShareInventory()));
        link.setSharePrices(Boolean.TRUE.equals(request.getSharePrices()));
        link.setShareProducts(Boolean.TRUE.equals(request.getShareProducts()));
        link.setShareCertificates(Boolean.TRUE.equals(request.getShareCertificates()));
        link.setShareChannel(Boolean.TRUE.equals(request.getShareChannel()));
        link.setShareRoute(Boolean.TRUE.equals(request.getShareRoute()));
        link.setShareDiversion(Boolean.TRUE.equals(request.getShareDiversion()));
        link.setOrderSince(request.getOrderSince());
        link.setOrderStatuses(request.getOrderStatuses() == null ? null
                : request.getOrderStatuses().stream().map(String::valueOf)
                        .collect(java.util.stream.Collectors.joining(",")));
        link.setRemark(request.getRemark());
    }

    private TenantLink requireLink(Long id) {
        TenantLink link = linkMapper.selectById(id);
        if (link == null || !Integer.valueOf(0).equals(link.getDeleted())) {
            throw BusinessException.notFound("协议不存在");
        }
        return link;
    }

    private boolean isParty(TenantLink link, Long tenantId) {
        return Objects.equals(link.getLowTenantId(), tenantId) || Objects.equals(link.getHighTenantId(), tenantId);
    }

    private TenantLinkDtos.LinkVO toVO(TenantLink link) {
        Long me = SecurityUtils.getCurrentTenantId();
        TenantLinkDtos.LinkVO vo = new TenantLinkDtos.LinkVO();
        vo.setId(link.getId());
        vo.setPartnerTenantId(Objects.equals(link.getLowTenantId(), me) ? link.getHighTenantId() : link.getLowTenantId());
        vo.setStatus(link.getStatus());
        vo.setShareOrders(link.getShareOrders());
        vo.setShareReconciliation(link.getShareReconciliation());
        vo.setShareInventory(link.getShareInventory());
        vo.setSharePrices(link.getSharePrices());
        vo.setShareProducts(link.getShareProducts());
        vo.setShareCertificates(link.getShareCertificates());
        vo.setShareChannel(link.getShareChannel());
        vo.setShareRoute(link.getShareRoute());
        vo.setShareDiversion(link.getShareDiversion());
        vo.setOrderSince(link.getOrderSince());
        vo.setOrderStatuses(link.getOrderStatuses());
        vo.setInitiatorTenantId(link.getInitiatorTenantId());
        vo.setInitiatorAgreed(link.getInitiatorAgreed());
        vo.setPartnerAgreed(link.getPartnerAgreed());
        vo.setAgreedBy(link.getAgreedBy());
        vo.setAgreedAt(link.getAgreedAt());
        vo.setRemark(link.getRemark());
        vo.setUpdateTime(link.getUpdateTime());
        return vo;
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    private Long currentUserId() {
        try {
            return cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }
}
