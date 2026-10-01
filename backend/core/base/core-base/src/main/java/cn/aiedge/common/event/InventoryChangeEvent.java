package cn.aiedge.common.event;

import java.math.BigDecimal;

/**
 * 库存变动请求事件（进程内）。
 * <p>用途：ERP 侧业务动作（其他出入库/采购入库等）不再直接写 {@code erp_stock}，
 * 而是发布本事件；WMS 侧 {@code InventoryChangeEventListener} 监听后统一经
 * {@code InventoryService.increase/decrease} 过账（唯一写入口，双写 wms_inventory + 镜像 erp_stock）。</p>
 * <p>约束：erp 侧不再直写 erp_stock（A 方案红线），库存变动只能走 InventoryService。</p>
 */
public class InventoryChangeEvent {

    public enum ChangeType { INCREASE, DECREASE }

    private final ChangeType type;
    private final Long productId;
    private final Long warehouseId;
    private final Long locationId;
    private final String batchNo;
    private final BigDecimal quantity;
    private final String sourceType;
    private final Long sourceId;
    private final String sourceNo;
    private final Long operatorId;
    private final String operatorName;

    /**
     * 本次入库的**核定成本单价**（仅 INCREASE 有意义；DECREASE 传 null）。
     *
     * <p><b>为什么必须有这个字段（审计 A2，2026-10-01）</b>：事件原先只带数量，
     * WMS 监听到之后一路 {@code increase(productId, warehouseId, quantity)} —— 成本在事件里
     * 就丢了。后果是 {@code erp_stock.unit_price} 永远保持建行时的值（多数行为 NULL/0），
     * 而 {@code StockServiceImpl.recordStockIn} 里那套移动加权平均**拿不到输入**：
     * 采购价再准，也进不了库存账，进而毛利只能退回去取商品档案价（审计 A3）。
     * 这里把成本随事件一起带过去，是「采购成本入库存」这条链的第一个缺口。</p>
     *
     * <p><b>null 的语义</b>：调用方**没有可靠成本**（例如销售出库、退货回冲、换货出库）。
     * 此时库存数量照常增减，但 {@code unit_price} 保持不动 —— 绝不能按 0 参与加权，
     * 那会把已算对的移动平均单价稀释成错数。</p>
     */
    private final BigDecimal unitPrice;

    public InventoryChangeEvent(ChangeType type, Long productId, Long warehouseId, Long locationId,
                                String batchNo, BigDecimal quantity, String sourceType, Long sourceId,
                                String sourceNo, Long operatorId, String operatorName, BigDecimal unitPrice) {
        this.type = type;
        this.productId = productId;
        this.warehouseId = warehouseId;
        this.locationId = locationId;
        this.batchNo = batchNo;
        this.quantity = quantity;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.sourceNo = sourceNo;
        this.operatorId = operatorId;
        this.operatorName = operatorName;
        this.unitPrice = unitPrice;
    }

    public ChangeType getType() { return type; }
    public Long getProductId() { return productId; }
    public Long getWarehouseId() { return warehouseId; }
    public Long getLocationId() { return locationId; }
    public String getBatchNo() { return batchNo; }
    public BigDecimal getQuantity() { return quantity; }
    public String getSourceType() { return sourceType; }
    public Long getSourceId() { return sourceId; }
    public String getSourceNo() { return sourceNo; }
    public Long getOperatorId() { return operatorId; }
    public String getOperatorName() { return operatorName; }
    public BigDecimal getUnitPrice() { return unitPrice; }
}
