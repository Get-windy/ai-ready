package cn.aiedge.erp.stock.service;

import cn.aiedge.erp.stock.controller.initial.InitialStockDTO;
import cn.aiedge.erp.stock.entity.Stock;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;

/**
 * 库存管理Service接口
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public interface StockService extends IService<Stock> {

    /**
     * 查询库存详情
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @return 库存详情
     */
    Stock getStockDetail(Long productId, Long warehouseId);

    /**
     * 库存变动的**来源上下文**，只用于写 {@code erp_stock_log} 流水（不影响库存计算）。
     *
     * <p><b>为什么单独抽出这个参数</b>：`increaseStock/decreaseStock` 原先只收
     * 「商品 + 仓库 + 数量 + 成本」，来源单据与操作人在调用链上**被丢掉了** ——
     * 而流水账相对汇总账的唯一增量价值恰恰是"这笔变动是谁为哪张单做的"。
     * 用一条 record 打包传递，比再加 5 个形参更不容易在调用点漏参。</p>
     *
     * @param sourceType 来源单据类型（PURCHASE_INBOUND / SALE_OUTBOUND / SALE_RETURN_DOC / STOCK_DAMAGE …）
     * @param sourceId   来源单据 id
     * @param sourceNo   来源单据号
     * @param traceId    跨轨 trace（与 {@code wms_inventory_log.trace_id} 对应，便于对账）
     * @param operatorId 操作人 id
     * @param operatorName 操作人姓名
     */
    record StockChangeContext(String sourceType, Long sourceId, Long sourceItemId, String sourceNo,
                              String traceId, Long operatorId, String operatorName) {
        /** 调用方拿不到来源信息时用它（流水会缺来源字段，但不影响库存计算）。 */
        public static StockChangeContext empty() {
            return new StockChangeContext(null, null, null, null, null, null, null);
        }
    }

    /**
     * 库存增加（仓库级汇总账）。
     *
     * <p><b>两个调用入口，语义同一套</b>：
     * ① WMS 轨的镜像（{@code InventoryServiceImpl.increase} 在本轨更新成功后调它）；
     * ② **未开通 {@code wms} 模块的租户的直写路径**（{@code InventoryChangeEventListener}
     * 按模块门分流后直接调它，见 {@code InventoryChangeEvent} 类注释）。
     * 两者都走同一把行锁、同一套移动加权平均与字段留痕 —— 不存在两条实现。</p>
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @param quantity 增加数量
     * @param unitPrice 本次入库的**核定成本单价**；null 表示调用方没有可靠成本 ——
     *                  此时数量照增、{@code unit_price} 保持不动（绝不按 0 参与移动加权，
     *                  那样会把已算对的平均成本稀释成错数）。采购入库必须带（审计 A2）。
     * @param context 来源上下文（写流水用）；拿不到就传 {@link StockChangeContext#empty()}
     * @return 操作结果
     */
    boolean increaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity,
                          java.math.BigDecimal unitPrice, StockChangeContext context);

    /** 同上，不带来源上下文（流水里来源字段留空）。 */
    default boolean increaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity,
                                  java.math.BigDecimal unitPrice) {
        return increaseStock(productId, warehouseId, quantity, unitPrice, StockChangeContext.empty());
    }

    /**
     * 库存减少（仓库级汇总账）。调用入口同 {@link #increaseStock}（WMS 镜像 / 未开通 WMS 的直写）。
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @param quantity 减少数量
     * @param context 来源上下文（写流水用）
     * @return 操作结果；库存行不存在或可用量不足时返回 false（调用方必须处理，不得静默）
     */
    boolean decreaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity,
                          StockChangeContext context);

    /** 同上，不带来源上下文。 */
    default boolean decreaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity) {
        return decreaseStock(productId, warehouseId, quantity, StockChangeContext.empty());
    }

    /**
     * 库存入库回写（记账）：增加库存并按核定成本单价做移动加权平均。
     * 入参 stock 承载本次入库信息：productId/warehouseId/quantity/unitPrice(核定成本)/batchNo/
     * productionDate/validityDate/productCode/productName/unit。
     * 业界实践：盘盈/溢余入库按核定成本单价入账；若同批次已有库存，采用移动加权平均更新单价。
     *
     * @param stock 本次入库移动载体
     * @param context 来源上下文（写 {@code erp_stock_log} 流水用）
     * @return 操作结果
     */
    boolean recordStockIn(Stock stock, StockChangeContext context);

    /** 同上，不带来源上下文。 */
    default boolean recordStockIn(Stock stock) {
        return recordStockIn(stock, StockChangeContext.empty());
    }

    /**
     * 库存出库回写（记账）：按批次扣减库存，可用量不足则失败。
     * 入参 stock 承载：productId/warehouseId/quantity/batchNo。
     *
     * @param stock 本次出库移动载体
     * @param context 来源上下文（写 {@code erp_stock_log} 流水用）
     * @return 操作结果
     */
    boolean recordStockOut(Stock stock, StockChangeContext context);

    /** 同上，不带来源上下文。 */
    default boolean recordStockOut(Stock stock) {
        return recordStockOut(stock, StockChangeContext.empty());
    }

    /**
     * 库存冻结
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @param quantity 冻结数量
     * @return 操作结果
     */
    boolean freezeStock(Long productId, Long warehouseId, java.math.BigDecimal quantity);

    /**
     * 库存解冻
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @param quantity 解冻数量
     * @return 操作结果
     */
    boolean unfreezeStock(Long productId, Long warehouseId, java.math.BigDecimal quantity);

    /**
     * 库存盘点
     *
     * @param productId 产品ID
     * @param warehouseId 仓库ID
     * @param actualQuantity 实际数量
     * @return 操作结果
     */
    boolean checkStock(Long productId, Long warehouseId, java.math.BigDecimal actualQuantity);

    /**
     * 把某个「商品×仓库」的数量**直接置为绝对量**（第三种库存语义：外部镜像 / 手工调整）。
     *
     * <p><b>为什么单独开这一个方法（2026-10-02，T2/D2）</b>：事件式入口（{@link #increaseStock} /
     * {@link #decreaseStock}）收的是**增减量**，而同步引擎拿到的是外部系统的**绝对量**。
     * 此前没有绝对量入口，同步引擎就自己 `UPDATE erp_stock` —— 绕过行锁、绕过乐观锁、
     * 没有单据与审计（审计 R2/R4 的现场）。现在**绝对量只有这一个写入口**：
     * 行锁 {@code SELECT ... FOR UPDATE} + {@code @Version} 乐观锁 + 字段级留痕，
     * 并返回 {@code before/after/diff} 供调整单落账。</p>
     *
     * <p>{@link #checkStock} 已改为委托本方法（避免出现两套"绝对量写入"实现）。</p>
     *
     * @param productId   商品
     * @param warehouseId 仓库
     * @param qtyAfter    目标绝对量（可为 0；负数视为非法，返回 null）
     * @return 写入结果（含 before/after/diff）；参数非法时返回 null
     */
    StockAdjustResult adjustToAbsolute(Long productId, Long warehouseId, BigDecimal qtyAfter);

    /**
     * 绝对量写入，并同步更新库存行的**成本单价**。
     *
     * <p>外链同步的库存调整明细带 {@code unit_cost}（源系统 {@code costprice}），
     * 若只写数量、不写成本，查库存/库存流水的「成本单价/成本金额」会全是 0。
     * {@code unitCost} 为空时保持原成本单价不变（手工调整通常没有可靠成本）。</p>
     */
    StockAdjustResult adjustToAbsolute(Long productId, Long warehouseId, BigDecimal qtyAfter, BigDecimal unitCost);

    /**
     * 绝对量写入的结果，供调用方（库存调整单）记录 {@code qty_before / qty_after / diff_qty}。
     *
     * @param stockId  被写入（或新建）的 erp_stock 行 id
     * @param qtyBefore 写入前的账簿数量（新建行时为 0）
     * @param qtyAfter  写入后的数量（= 请求的绝对量）
     * @param diff      {@code qtyAfter - qtyBefore}（可为负）
     * @param created   true = 本次新建了库存行
     */
    record StockAdjustResult(Long stockId, BigDecimal qtyBefore, BigDecimal qtyAfter,
                             BigDecimal diff, boolean created) {
    }

    /**
     * 库存预警检查
     *
     * @return 预警列表
     */
    List<Stock> checkStockAlert();

    /**
     * 库存预警**条数**（口径与 {@link #checkStockAlert()} 完全一致）。
     *
     * <p><b>为什么要单独开一个方法，而不是让调用方 size()</b>：{@code checkStockAlert()} 把命中行
     * **连全部列**拉回 JVM 且**没有 LIMIT**（`QueryWrapper.lt(available_quantity, 阈值).eq(deleted,0)`），
     * 而工作台只要一个数字 —— {@code DashboardController} 里那句 {@code checkStockAlert().size()}
     * 在 2026-10-05 的日志里是 {@code /api/dashboard/stats} 占比可观的纯浪费。
     * 计数交给 {@code COUNT(*)}，不要在应用层数行。</p>
     */
    long countStockAlerts();

    /**
     * 根据产品ID查询库存汇总
     *
     * @param productId 产品ID
     * @return 库存汇总
     */
    Stock getStockByProductId(Long productId);

    /**
     * 保存期初库存数据
     *
     * @param initialStockList 期初库存数据列表
     */
    void saveInitialStock(List<InitialStockDTO> initialStockList);

    /**
     * 更新期初库存数据
     *
     * @param initialStockDTO 期初库存数据
     */
    void updateInitialStock(InitialStockDTO initialStockDTO);

    /**
     * 删除单条期初库存记录
     * <p>
     * ⚠️ 只允许删除 {@code is_initial = 1} 的期初行：本页是「erp_stock 中期初行的唯一维护入口」，
     * 日常库存行（is_initial = 0）不属于本页管辖，误删会破坏日常库存台账。
     *
     * @param id 期初库存记录ID
     * @return true=删除成功；false=记录不存在或不是期初行
     */
    boolean deleteInitialStock(Long id);
}
