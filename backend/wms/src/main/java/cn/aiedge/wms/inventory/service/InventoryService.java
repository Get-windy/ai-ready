package cn.aiedge.wms.inventory.service;

import cn.aiedge.wms.entity.WmsInventory;
import cn.aiedge.wms.entity.WmsInventoryLog;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.math.BigDecimal;
import java.util.List;

public interface InventoryService {
    WmsInventory getByUniqueKey(Long productId, Long warehouseId, Long locationId, String batchNo);
    Page<WmsInventory> pageInventory(Page<WmsInventory> page, WmsInventory query);
    List<WmsInventoryLog> listLogByProductId(Long productId);
    Page<WmsInventoryLog> pageLog(Page<WmsInventoryLog> page, WmsInventoryLog query);
    // 核心操作
    /**
     * 入库过账（WMS 库存唯一写入口，同事务镜像到 ERP 轨 erp_stock）。
     *
     * @param unitPrice 本次入库的**核定成本单价**，null 表示调用方没有可靠成本
     *                  （此时数量照增、两轨的成本单价保持不动，绝不按 0 参与加权）。
     *                  采购入库必须带 —— 否则移动加权平均拿不到输入（审计 A2）。
     */
    void increase(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, String sourceNo, Long operatorId, String operatorName, BigDecimal unitPrice);
    void decrease(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, String sourceNo, Long operatorId, String operatorName);

    /**
     * 出库**物理**扣减（发货确认用）——**不镜像 erp_stock**，且目标行逐级退化。
     *
     * <p><b>为什么与 {@link #decrease} 分开（2026-10-04 裁决书 §四-裁决2/3）</b>：
     * erp_stock 的唯一记账点是出库过账（{@code SaleOutboundServiceImpl.postOutbound} → DECREASE 事件）；
     * WMS 侧只负责"货离库位"的物理移动。若这里再镜像一次，同一笔出库会把 erp_stock 扣两次。</p>
     *
     * <p><b>目标行逐级退化</b>：精确(库位+批次) → 仅库位 → 仓库级暂存桶（locationId/batchNo 均为 null）。
     * 之所以需要退化：期初建档 {@code InventoryReconcileService.initFromErp} 只产仓库级行
     * （erp_stock 无库位维度，源头就不知道该批货在哪个库位），未分配库存只能从暂存桶发出。
     * 回落命中记 WARN，绝不静默。</p>
     */
    void decreaseOutboundForShip(Long productId, Long warehouseId, Long locationId, String batchNo,
                                 BigDecimal quantity, String traceId, String sourceType,
                                 Long sourceId, String sourceNo, Long operatorId, String operatorName);
    void freeze(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);
    void unfreeze(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);
    void move(Long productId, Long warehouseId, Long fromLocationId, Long toLocationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);

    /** 查询商品在指定仓库下的可用库存批次行（有批次、可用量>0），供借出/出库按批次拣选 */
    List<WmsInventory> listAvailableBatch(Long productId, Long warehouseId);

    /**
     * 把某个「商品 × 仓库」的**仓库级平衡行**重算为 ERP 账派生值（2026-10-02 裁定；2026-10-04 定名）。
     *
     * <p><b>为什么叫「平衡行」而不是「仓库级库位账」</b>：它不是第二本账，而是
     * {@code Σ(库位/批次行) + 仓库级行 = erp_stock} 里的那个**差额项**。名字里带
     * {@code rebalance}/{@code WarehouseLevelRow}，就是为了防止后人把它当成独立账本去"按增量跟随"。</p>
     *
     * <p><b>2026-10-04 裁决（保留在事件第二步，收窄范围）</b>：本方法**只维护
     * {@code (location_id IS NULL AND batch_no IS NULL)} 那一行**，绝不触碰库位/批次行。
     * 它正是「Σ = erp_stock」不变式的保证 —— 移出常规过账路径会制造盲区
     * （无库位行的 ERP 直发、sync-engine 绝对量调整、期初导入都会漏同步）。</p>
     *
     * <h3>口径</h3>
     * <pre>
     *   仓库级(未分配库位)行 = erp_stock 当前值 − 该商品×仓库下已存在的库位/批次行合计
     * </pre>
     * <p>即：ERP 账是权威总量，库位/批次行是明细，仓库级行只是**差额（未分配部分）**。
     * 这与对账口径「Σ(该商品×仓库下所有 wms 行) = erp_stock」完全等价 ⇒ 同步一次即自愈，
     * 不需要先"期初建档"也不会重复计数。</p>
     *
     * <h3>为什么是"重算"而不是"按增量跟随"</h3>
     * <p>增量跟随要求库位账**先有正确的起点**。而实测里最危险的状态恰恰是「模块开了、
     * 库位账一行都没有」：那时按增量建行会把该商品的历史存量整块漏掉（比如 ERP 有 105、
     * 本次出 3，按增量只能得到 −3 或 3）。派生式从 ERP 反推，任何起点都能一次算对。</p>
     *
     * <h3>不做什么</h3>
     * <ul>
     *   <li><b>不写 erp_stock</b> —— 调用方已写过，本方法只读它（同事务内读得到最新值）；</li>
     *   <li><b>不抛业务异常</b> —— 差额为负（明细合计已超过 ERP）或无 ERP 行时记 ERROR 返回 false，
     *       绝不让单据挂掉；返回 false 表示"库位账待校准"，由 {@code InventoryReconcileService} 处理。
     *       差额为负时<b>不得改写成 0</b>：那会把两轨差异掩盖成"平账"，比报错更有害。</li>
     * </ul>
     *
     * <p><b>WMS 内部作业不受影响</b>：拣货/移库/上架等仍走 {@link #decrease}/{@link #move}，
     * 那边"库位没货就拒绝"是对的（现场确实做不了）。本方法只服务 ERP 单据发起的变动。</p>
     *
     * @return true=已按 ERP 重算（含本来就已经一致的情形）；false=未能重算（已记 ERROR）
     */
    boolean rebalanceWarehouseLevelRow(Long productId, Long warehouseId,
                                      String traceId, String sourceType, Long sourceId, String sourceNo,
                                      Long operatorId, String operatorName);
}
