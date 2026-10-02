package cn.aiedge.base.purchase;

import java.math.BigDecimal;

/**
 * 「采购订单行单价」的提供方契约（SPI）。
 *
 * <h2>本接口为什么存在（分层理由，改之前先读）</h2>
 * WMS 收货确认要把成本随库存事件传给 {@code InventoryService.increase}（审计 A2 的移动加权入口），
 * 而「采购订单价」只存在于采购模块（{@code erp/erp-purchase}，表 {@code erp_purchase_order_item}）。
 * 按本仓既定依赖方向：{@code wms} 不依赖 {@code erp-purchase}（避免业务模块互相耦合，
 * 参照 {@code PurchaseReceiptBackfillListener} 的说明），因此把读取口放在中间的 {@code core-base}，
 * 由采购模块提供实现，消费方（wms）用 {@code ObjectProvider} 可选注入。
 *
 * <p>同层先例：{@code cn.aiedge.base.credit.TradeCreditTermProvider}
 * （契约在 core-base、实现在业务模块、消费方可选注入，实现缺失时行为与接入前一致）。</p>
 *
 * <p><b>容错约定</b>：实现方<b>不得抛异常</b>。取不到价（订单不存在、行不存在、单价为空）
 * 一律返回 {@code null} —— 让库存侧保持原单价，而不是把「读价失败」放大成「收货失败」，
 * 也绝不能返回 0（0 会被当成有效成本参与移动加权，把已算对的平均单价稀释成错数）。</p>
 */
public interface PurchaseOrderPriceProvider {

    /**
     * 取采购订单下某商品行的采购单价（不含税，对应 {@code erp_purchase_order_item.unit_price}）。
     *
     * @param purchaseOrderId 采购订单 ID（收货任务的 sourceOrderId）
     * @param productId       商品 ID（收货明细的商品）
     * @return 单价；订单/商品为空、无匹配行、单价缺失或非正数时返回 {@code null}（调用方视为"无可靠成本"）
     */
    BigDecimal resolveUnitPrice(Long purchaseOrderId, Long productId);
}
