package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.OfflinePaymentCreateRequest;
import cn.aiedge.erp.b2b.dto.OfflinePaymentDTO;

/**
 * 商城线下付款 / 账期确认服务。
 *
 * <p>闭环：买家发起（PENDING）→ 财务确认到账（CONFIRMED）→ 订单 paymentStatus=2、status=1（待审批）。
 * 在线渠道未配置凭据前，这是唯一真实的付款通路；不伪造在线支付成功。</p>
 */
public interface MallOfflinePaymentService {

    /**
     * 买家发起线下付款意向。同一订单已有 PENDING 支付单时直接复用，不重复建单。
     *
     * @return 支付单 + 付款指引
     */
    OfflinePaymentDTO createOfflinePayment(OfflinePaymentCreateRequest request);

    /** 查询支付单状态 + 关联订单状态（买家本人或具备商城订单查看权限的管理员）。 */
    OfflinePaymentDTO getPaymentStatus(Long paymentId);

    /** 查询某订单最近一张支付单；没有则返回 {@code null}（不代表订单未付款，需以订单状态为准）。 */
    OfflinePaymentDTO getLatestOrderPayment(Long orderId);

    /** 财务待确认收款列表（当前租户 PENDING 支付单，按创建时间倒序，最多 limit 条）。 */
    java.util.List<OfflinePaymentDTO> listPending(int limit);

    /**
     * 财务/管理员确认收款。
     *
     * <p>幂等：同一支付单重复确认返回同一结果；已取消/金额不符/订单已收款但支付单仍待确认
     * 一律拒绝。成功后在**同一事务**内把订单置为 paymentStatus=2、status=1（待审批）。</p>
     */
    OfflinePaymentDTO confirmReceipt(Long paymentId);
}
