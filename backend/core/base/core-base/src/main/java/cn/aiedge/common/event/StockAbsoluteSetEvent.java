package cn.aiedge.common.event;

import java.util.UUID;

/**
 * 「{@code erp_stock} 被写成**绝对量**」通知（进程内）。
 *
 * <h3>为什么单独立一个事件，而不复用 {@link InventoryChangeEvent}</h3>
 * <p>{@link InventoryChangeEvent} 携带的是**增量**语义（{@code ChangeType.INCREASE/DECREASE}），
 * 监听方第一步会把它转成 {@code StockService.increaseStock/decreaseStock} —— 也就是会**再写一次
 * {@code erp_stock}**。而绝对量写入（{@code StockServiceImpl.adjustToAbsolute}）**自己已经把
 * {@code erp_stock} 写成目标值了**，若复用同一事件，监听器就必须按类型特判跳过第一步，
 * 早晚会有人漏判而二次过账。</p>
 *
 * <p>本事件要通知的是**另一本账**（wms 库位账的**平衡行**），语义是「我这边的绝对量变了，
 * 你去重算你自己那本账」——**不产生任何 erp 增量**。名字里带 {@code AbsoluteSet} 就是为了
 * 让这件事写在类型上，而不是靠注释。</p>
 *
 * <h3>职责</h3>
 * <ul>
 *   <li>发布方：{@code StockServiceImpl.adjustToAbsolute}（一处改，覆盖三条路径 —— 库存调整单、
 *       {@code checkStock} 盘点、sync-engine 绝对量镜像）。<b>erp-stock 只发布，不依赖 wms</b>；</li>
 *   <li>监听方：wms 的 {@code StockAbsoluteSetListener} —— 只调
 *       {@code InventoryService.rebalanceWarehouseLevelRow}（重算平衡行），
 *       **绝不走 {@code applyViaErp}</b>；失败只记 ERROR、绝不抛（抛出去会把已写好的
 *       {@code erp_stock} 一起回滚，就变成"可选的库位账阻断绝对量写入"）。</li>
 * </ul>
 *
 * <p><b>不带 quantity</b>：派生公式是 {@code 平衡行 = erpQty − Σ明细行}，重算本身就够；
 * 带上增量反而会变成"两套算法"，是漂移的来源。</p>
 */
public class StockAbsoluteSetEvent {

    /** 被写成绝对量的「商品 × 仓库」 */
    private final Long productId;
    private final Long warehouseId;

    /** 来源（用于 wms 侧流水追溯），如 STOCK_ADJUSTMENT */
    private final String sourceType;
    private final Long sourceId;
    private final String sourceNo;

    /** 操作人（用于流水） */
    private final Long operatorId;
    private final String operatorName;

    public StockAbsoluteSetEvent(Long productId, Long warehouseId,
                                 String sourceType, Long sourceId, String sourceNo,
                                 Long operatorId, String operatorName) {
        this.productId = productId;
        this.warehouseId = warehouseId;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.sourceNo = sourceNo;
        this.operatorId = operatorId;
        this.operatorName = operatorName;
    }

    public Long getProductId() { return productId; }

    public Long getWarehouseId() { return warehouseId; }

    public String getSourceType() { return sourceType; }

    public Long getSourceId() { return sourceId; }

    public String getSourceNo() { return sourceNo; }

    public Long getOperatorId() { return operatorId; }

    public String getOperatorName() { return operatorName; }

    /** 生成一个 traceId（发布方未带时由监听方兜底），与 wms_inventory_log.trace_id 同口径。 */
    public String traceId() {
        return UUID.randomUUID().toString();
    }
}
