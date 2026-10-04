package cn.aiedge.erp.sale.provider;

import cn.aiedge.base.sales.SaleOrderProvider;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * {@link SaleOrderProvider} 的销售模块实现（WMS 发货来源校验）。
 *
 * <p><b>归属与状态由本类判定</b>（见接口注释）：WMS 只传 id + 期望租户，本类负责比对租户、
 * 判断状态是否允许发货。这样 WMS 不需要知道 {@code erp_sale_order} 的存储细节。</p>
 *
 * <p><b>约定：不抛异常</b>。查不到 / 租户不符 / 状态不允许 一律返回 {@code null}，
 * 让 WMS 侧以「来源不合法」拒绝建单，而不是把读库异常放大成 500。</p>
 *
 * @see cn.aiedge.base.sales.SaleOrderProvider
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SaleOrderShipProvider implements SaleOrderProvider {

    /**
     * 允许发货的订单状态。
     * <p>{@code SaleOrderServiceImpl} 的状态字典：0 草稿 / 1 待审核 / 2 待发货 / 3 部分发货 /
     * 4 发货完成 / 5 交易完成 / 6 已取消。只有 **2、3** 是"还可以（继续）发货"的状态；
     * 0/1 未生效、4/5 已终态、6 已取消。</p>
     */
    private static final Set<Integer> SHIPPABLE_STATUS = Set.of(2, 3);

    private final SaleOrderMapper saleOrderMapper;
    /** 已发累计按订单明细汇总（见 {@link #resolveForShip} 注释）。 */
    private final SaleOrderItemMapper saleOrderItemMapper;
    /** 可拣行展开 + 摘要组装的唯一实现（待办 #33）：本类与 approve 事件路径共用，杜绝第二份口径。 */
    private final SaleOrderPickBriefFactory pickBriefFactory;

    @Override
    public SaleOrderBrief resolveForShip(Long saleOrderId, Long tenantId) {
        if (saleOrderId == null) {
            return null;
        }
        try {
            SaleOrder order = saleOrderMapper.selectById(saleOrderId);
            if (order == null) {
                log.warn("发货来源校验：销售订单[{}]不存在", saleOrderId);
                return null;
            }
            if (tenantId != null && order.getTenantId() != null
                    && !tenantId.equals(order.getTenantId())) {
                log.warn("发货来源校验：销售订单[{}]不属于当前租户（订单租户={}, 期望租户={}）",
                        saleOrderId, order.getTenantId(), tenantId);
                return null;
            }
            Integer status = order.getStatus();
            if (status == null || !SHIPPABLE_STATUS.contains(status)) {
                log.warn("发货来源校验：销售订单[{}]状态为「{}」（code={}），不允许发货",
                        saleOrderId, SaleOrderPickBriefFactory.statusText(status), status);
                return null;
            }
            // 数量守护取数（待办 #20）：订货总量 = 订单头 total_quantity；已发累计 = **Σ 订单明细
            // shipped_quantity**（待办 #27）。刻意不取订单头 shipped_quantity：该头字段只有 ERP 订单级
            // 路径（confirmShipment）写，WMS 回写路径不写 ⇒ 纯 WMS 发货后头部不增长，按它取数会让超发校验偏低。
            // 明细字段由出库侧按「Σ 未取消出库明细」单一维护（见 SaleOutboundServiceImpl#updateSourceOrderFulfillment），
            // 是所有发货路径共用的权威口径。
            BigDecimal shippedTotal = BigDecimal.ZERO;
            for (SaleOrderItem it : saleOrderItemMapper.selectByOrderId(order.getId())) {
                if (it.getShippedQuantity() != null) {
                    shippedTotal = shippedTotal.add(it.getShippedQuantity());
                }
            }
            // 空值由消费方（WMS）按「未知不误拦」处理，本处原样带出，不在这里补 0（保持"未知"语义）。
            return new SaleOrderBrief(order.getId(), order.getOrderNo(), order.getTenantId(),
                    status, SaleOrderPickBriefFactory.statusText(status),
                    order.getCustomerId(), order.getCustomerName(),
                    order.getTotalQuantity(), shippedTotal);
        } catch (Exception e) {
            // 约定：不抛异常。读失败按"来源不合法"处理（宁可拒绝建单，也不要放行一个没校验的来源）
            log.error("发货来源校验：读取销售订单[{}]失败", saleOrderId, e);
            return null;
        }
    }

    @Override
    public List<SaleOrderPickBrief> resolveForPick(List<Long> saleOrderIds, Long tenantId) {
        List<SaleOrderPickBrief> result = new ArrayList<>();
        if (saleOrderIds == null) {
            return result;
        }
        for (Long saleOrderId : saleOrderIds) {
            if (saleOrderId == null) {
                continue;
            }
            try {
                SaleOrder order = saleOrderMapper.selectById(saleOrderId);
                if (order == null) {
                    log.warn("拣货来源解析：销售订单[{}]不存在", saleOrderId);
                    continue;
                }
                if (tenantId != null && order.getTenantId() != null
                        && !tenantId.equals(order.getTenantId())) {
                    log.warn("拣货来源解析：销售订单[{}]不属于当前租户（订单租户={}, 期望租户={}）",
                            saleOrderId, order.getTenantId(), tenantId);
                    continue;
                }
                Integer status = order.getStatus();
                boolean pickable = status != null && SHIPPABLE_STATUS.contains(status);
                // 订单头快照 + 可拣行组装收拢在 SaleOrderPickBriefFactory（与 approve 事件路径共用同一份
                // 展开逻辑，见该类注释）；状态不允许拣货时工厂返回空行列表，省一次明细查询。
                result.add(pickBriefFactory.buildPickBrief(order, pickable));
            } catch (Exception e) {
                // 约定：不抛异常。单张订单读失败不影响同批其它订单的解析（消费方据"未返回"跳过该单）。
                log.error("拣货来源解析：读取销售订单[{}]失败", saleOrderId, e);
            }
        }
        return result;
    }
}
