package cn.aiedge.common.event;

import java.math.BigDecimal;

/**
 * 库存变动请求事件（进程内）—— ERP 侧单据表达"库存要变多少"的**唯一通道**。
 *
 * <h3>谁发、谁收、写到哪本账</h3>
 * <p>ERP 侧业务动作（采购入库/销售出库/退货/换货/零售/其他出入库…，共 14 处）**不直接写
 * {@code erp_stock}**，只发布本事件；收口在 {@code wms} 模块的
 * {@code InventoryChangeEventListener}，由它**按租户模块门分流到两条过账路径**：</p>
 * <ul>
 *   <li>租户开通了 {@code wms} 模块 → {@code InventoryService.increase/decrease}
 *       （库位级 {@code wms_inventory} + 同事务镜像到 {@code erp_stock}）；</li>
 *   <li>租户没开通 {@code wms} → 直接 {@code StockService.increaseStock/decreaseStock}
 *       写 {@code erp_stock}（仓库级汇总账）。</li>
 * </ul>
 *
 * <p><b>为什么是两条路（2026-10-02 用户裁定：ERP 是核心、WMS 是可选层）</b>：
 * 拆分之前监听器**无模块门**、无条件走 WMS，于是 WMS 从"可选层"变成了"必经中间层" ——
 * 没买 WMS 的租户 {@code wms_inventory} 无行，一出库就报
 * 「库存记录不存在，无法扣减」，销售/采购流程直接中断。
 * 迁移 {@code V11.600.0} 把 WMS 库内作业拆成独立模块 {@code wms}，
 * 本次监听器改造把分流判据接上。</p>
 *
 * <p><b>对发布方（ERP 单据）的约束不变</b>：仍然只发事件、不自己写 {@code erp_stock}。
 * 分流是监听器的职责 —— 单据侧不该知道租户买没买 WMS。</p>
 *
 * <p><b>已知缺口</b>：变动明细（库存流水）目前只有 WMS 侧的 {@code wms_inventory_log}；
 * 走 ERP 直写路径的租户看不到流水，需补 {@code erp_stock_log}（已立任务）。</p>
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
