package cn.aiedge.erp.b2b.support;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMall;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMallMapper;
import cn.aiedge.erp.b2b.mapper.ShopUserMapper;
import cn.aiedge.erp.b2b.model.ShopUser;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 商城买家「订单归属」守卫：售后 / 发票等买家侧申请共用的唯一判定口径。
 *
 * <p>判定与 {@code MallOrderServiceImpl#requireMyOrder} 保持一致（会话激活身份 →
 * shop_user.partyId → shop_user.id），否则会出现「订单列表看得到、提交申请却说无权」。
 * 除买家归属外还校验：租户一致、订单来源是商城（2/3）、订单未删除（{@code @TableLogic} 已兜住）。</p>
 *
 * <p>抽成一处而不是两个 Service 各写一遍：归属判定一旦分叉，迟早有一边漏校验。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MallBuyerOrderGuard {

    /** 企业客户商城订单 */
    private static final int ORDER_SOURCE_B2B_MALL = 2;

    /** 个人会员商城订单 */
    private static final int ORDER_SOURCE_MEMBER_MALL = 3;

    private final ErpSaleOrderMallMapper orderMapper;
    private final ShopUserMapper shopUserMapper;

    /** 当前登录的商城买家（shop_user.id）；未登录由 Sa-Token 拦截器先行拒绝。 */
    public Long currentBuyerId() {
        return StpUtil.getLoginIdAsLong();
    }

    /** 当前租户；取不到直接拒绝，绝不回落到租户 0。 */
    public Long currentTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录后再操作");
        }
        return tenantId;
    }

    /**
     * 当前调用者在订单上的身份标识（与 {@code MallOrderServiceImpl#currentCallerPartyId} 同口径）：
     * 会话激活身份 → shop_user.partyId → shop_user.id（下单兜底值）。
     */
    public Long currentBuyerPartyId() {
        Long userId = currentBuyerId();
        Object activeObj = StpUtil.getSession().get("activePartyId");
        Long activePartyId = activeObj instanceof Number ? ((Number) activeObj).longValue() : null;
        if (activePartyId != null) {
            return activePartyId;
        }
        ShopUser user = shopUserMapper.selectById(userId);
        if (user != null && user.getPartyId() != null) {
            return user.getPartyId();
        }
        return userId;
    }

    /**
     * 取出**属于当前买家**的商城订单，否则拒绝。
     *
     * @param orderId 订单ID
     * @return 订单实体
     */
    public ErpSaleOrderMall requireMyOrder(Long orderId) {
        if (orderId == null) {
            throw BusinessException.badRequest("请选择订单");
        }
        ErpSaleOrderMall order = orderMapper.selectById(orderId);
        if (order == null) {
            throw BusinessException.notFound("订单不存在: " + orderId);
        }

        Long tenantId = currentTenantId();
        if (!Objects.equals(order.getTenantId(), tenantId)) {
            log.warn("跨租户访问商城订单被拒: orderId={}, orderTenant={}, callerTenant={}",
                    orderId, order.getTenantId(), tenantId);
            throw BusinessException.forbidden("无权操作该订单");
        }

        Long callerPartyId = currentBuyerPartyId();
        if (!Objects.equals(order.getCustomerId(), callerPartyId)) {
            log.warn("越权访问商城订单被拒: orderId={}, orderCustomerId={}, caller={}",
                    orderId, order.getCustomerId(), callerPartyId);
            throw BusinessException.forbidden("无权操作该订单");
        }

        Integer source = order.getOrderSource();
        if (source == null
                || (source != ORDER_SOURCE_B2B_MALL && source != ORDER_SOURCE_MEMBER_MALL)) {
            throw BusinessException.forbidden("该订单不是商城订单，无法提交申请");
        }

        return order;
    }

    /**
     * 订单是否已进入可申请售后/开票的阶段。
     * erp_sale_order.status：0 草稿/待付款、1 待审批、2 已审批、3 部分出库、4 完成、5 交易完成、6 已取消。
     */
    public boolean isApplicableStatus(Integer status) {
        if (status == null) {
            return false;
        }
        return status >= 1 && status <= 5;
    }
}
