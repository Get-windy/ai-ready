package cn.aiedge.erp.sale.provider;

import cn.aiedge.base.sales.SaleOrderProvider;
import cn.aiedge.base.sales.SaleOrderProvider.SaleOrderPickBrief;
import cn.aiedge.base.sales.SaleOrderProvider.SaleOrderPickLine;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 销售订单「可拣货行展开 + 建单摘要组装」的唯一实现处（待办 #33）。
 *
 * <h3>为什么单独抽出来</h3>
 * <p>「可拣行 = 订单量 − 已出库量，过滤 ≤ 0」这条口径有<b>两个消费方</b>：</p>
 * <ul>
 *   <li>HTTP 下达路径：{@link SaleOrderShipProvider#resolveForPick}（WMS 经
 *       {@code POST /api/wms/erp/sale-order} 拉取）；</li>
 *   <li>事件主通道：{@code SaleOrderServiceImpl.approve} 审批通过后直接组装
 *       {@link cn.aiedge.common.event.SaleOrderReadyForPickEvent} 的载荷。</li>
 * </ul>
 * <p>两条路径必须共用同一份展开逻辑，否则早晚出现「HTTP 建单数量」与「事件建单数量」不一致。
 * 本仓硬红线：不许出现第二份口径实现。故把展开与摘要组装收拢到本类。</p>
 *
 * <h3>边界（刻意不放到这里的东西）</h3>
 * <p>租户归属校验、{@code id} 是否存在过滤、{@code pickable} 状态门控的<b>判定</b>仍留在
 * {@link SaleOrderShipProvider}（那是 provider 的职责）；本类只负责「给定一张已通过归属/存在校验的订单，
 * 把它的订单头快照与可拣行组装成摘要」。</p>
 *
 * <p><b>状态文案字典也收拢在此</b>（{@link #statusText}）：原先散在 {@code SaleOrderShipProvider} 的两处
 * 调用都改为引用这里，避免同一套状态字典被抄成两份。</p>
 */
@Service
@RequiredArgsConstructor
public class SaleOrderPickBriefFactory {

    private final SaleOrderItemMapper saleOrderItemMapper;

    /**
     * 展开订单的可拣货行：只保留「未出库量 = 订单量 − 已出库量 &gt; 0」的行。
     *
     * <p>已出库量取明细列 {@code shipped_quantity}（由出库侧按「Σ 未取消出库明细」单一维护，
     * 与 {@link SaleOrderShipProvider#resolveForShip} 的已发累计同口径）；历史遗留列
     * {@code shipped_quantity_detail} 不参与计算。订单量或已出库量为空按 0 处理，二者之差 ≤ 0 的行不建明细。</p>
     *
     * <p>本方法迁移自 {@code SaleOrderShipProvider#loadPickLines}（原为私有方法），逻辑逐字保留。</p>
     */
    public List<SaleOrderPickLine> expandPickableLines(Long orderId) {
        List<SaleOrderPickLine> lines = new ArrayList<>();
        for (SaleOrderItem it : saleOrderItemMapper.selectByOrderId(orderId)) {
            if (it.getProductId() == null) {
                continue;
            }
            BigDecimal ordered = it.getQuantity() != null ? it.getQuantity() : BigDecimal.ZERO;
            BigDecimal shipped = it.getShippedQuantity() != null ? it.getShippedQuantity() : BigDecimal.ZERO;
            BigDecimal pickableQuantity = ordered.subtract(shipped);
            if (pickableQuantity.signum() <= 0) {
                continue;
            }
            lines.add(new SaleOrderPickLine(it.getProductId(), it.getProductCode(), it.getProductName(),
                    it.getSpecification(), it.getUnit(), pickableQuantity));
        }
        return lines;
    }

    /**
     * 用订单头快照 + 可拣行组装建单摘要（HTTP 路径与审批事件路径共用）。
     *
     * @param order    已通过存在/归属校验的销售订单
     * @param pickable 状态是否允许拣货（由 provider 按 SHIPPABLE_STATUS 判定后传入；
     *                 不可拣货时不展开明细，返回空行列表）
     */
    public SaleOrderPickBrief buildPickBrief(SaleOrder order, boolean pickable) {
        List<SaleOrderPickLine> lines = pickable ? expandPickableLines(order.getId()) : List.of();
        return new SaleOrderPickBrief(order.getId(), order.getOrderNo(), order.getStatus(),
                statusText(order.getStatus()), pickable, order.getCustomerId(), order.getCustomerName(),
                order.getWarehouseId(), order.getWarehouseName(), order.getExpectedShipTime(), lines);
    }

    /** 与 {@code SaleOrderServiceImpl} 的状态字典保持同一口径（唯一字典，勿在别处再抄一份）。 */
    public static String statusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case 0 -> "草稿";
            case 1 -> "待审核";
            case 2 -> "待发货";
            case 3 -> "部分发货";
            case 4 -> "发货完成";
            case 5 -> "交易完成";
            case 6 -> "已取消";
            default -> "未知(" + status + ")";
        };
    }
}
