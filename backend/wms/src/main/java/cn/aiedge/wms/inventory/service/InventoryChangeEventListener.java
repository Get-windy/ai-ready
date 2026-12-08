package cn.aiedge.wms.inventory.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.BatchLedgerService;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.StockService.StockChangeContext;
import cn.aiedge.wms.exception.WmsBusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

/**
 * 库存变动请求事件监听（进程内）——按**租户模块门**分流到两条过账路径。
 *
 * <h3>为什么必须分流（2026-10-02，用户裁定：ERP 是核心、WMS 是可选层）</h3>
 * <p>ERP 侧有 14 处单据（采购入库/销售出库/退货/换货/零售/其他出入库…）发布
 * {@link InventoryChangeEvent}。通道只有一个，但**账本有两套**：</p>
 * <ul>
 *   <li>{@code erp_stock} —— ERP 仓库级汇总账，属基础模块 <b>warehouse</b>，任何租户都有；</li>
 *   <li>{@code wms_inventory} —— WMS 库位/批次级明细账，属<b>可选</b>模块 <b>wms</b>（迁移 V11.600.0 拆出）。</li>
 * </ul>
 * <p>拆分之前，本监听器**无任何模块门**、无条件走
 * {@link InventoryService#increase/decrease}，于是 WMS 从「可选层」变成了
 * 「ERP 库存变动的必经中间层」：未开通 WMS 的租户 {@code wms_inventory} 无行，
 * 一出库就在 {@code InventoryServiceImpl.decrease} 抛
 * <b>「库存记录不存在，无法扣减」</b>，销售/采购流程直接中断。
 * 实测当时 devdb 的租户 {@code 2104228493089542145}（1860 行 erp_stock、0 行 wms_inventory）就是这样。</p>
 *
 * <h3>过账顺序：ERP 先裁决，库位账再跟随（2026-10-02 用户裁定）</h3>
 * <p>用户口径原话：<b>「销售及采购发生的库存变化都应该归 ERP 系统的库存管理模块管」</b>、
 * <b>「即便别的模块租户没有购买，只要用户有基础模块就不会影响用户的基础体验不断档」</b>。
 * 因此本类不再"按模块门二选一"，而是<b>固定两步</b>：</p>
 * <ol>
 *   <li><b>第一步（必经 + 裁决）</b>：{@link StockService#increaseStock}/{@link StockService#decreaseStock}
 *       写 {@code erp_stock}。可用量不足或写失败 ⇒ 抛异常拒单 —— 这是唯一的"能不能出"判定点。</li>
 *   <li><b>第二步（可选 + 跟随）</b>：租户开通 {@code wms} 时，再调
 *       {@link InventoryService#rebalanceWarehouseLevelRow} 把仓库级库位账按
 *       「ERP 当前值 − 已有库位/批次行」重算一遍（派生式，任何起点都能一次算对）；
 *       跟不上（明细超过 ERP / 无 ERP 行）只记 ERROR 返回 false，<b>绝不抛</b>
 *       —— 抛出去会把第一步已经完成的 ERP 扣减一起回滚，就又变成"可选模块阻断基础业务"。</li>
 * </ol>
 *
 * <p>为什么不是"开通 WMS 就走 WMS 那条路"：那条件等于把 WMS 库位账变成硬前置 ——
 * 只要库位账缺一行（新商品、历史库存没建档、两轨漂移），基础单据就挂。业界也是这个取向：
 * SAP 里 MM-IM 是记账口径的账本、EWM 的货物移动是<b>上报</b>给它（S/4HANA 还专门做了同步过账来
 * 避免两轨错配）；Dynamics 365 里 WMS 是<b>按仓库逐个启用</b>的，未启用的仓库直接由库存管理模块
 * 管在手量；Odoo 更是只有一个库存池，库位是同一本账的维度。见
 * {@code erp-stock-ledger-verdict-20261002} 记忆与本类改造记录。</p>
 *
 * <h3>失败方向：判不出租户 → 只走第一步（不跟随库位账）</h3>
 * <p>{@link #usesWmsLedger()} 在「租户上下文取不到」或「读开通记录异常」时判 <b>false</b>，
 * 即<b>不做第二步</b>：库位账最多漏记（可对账纠正），而 ERP 账永远正确。</p>
 *
 * <p><b>WMS 内部作业不受本类影响</b>：拣货/移库/上架仍走 {@code InventoryService.decrease/move}，
 * 那边"库位没货就拒绝"是对的（现场确实做不了）。本类只管 ERP 单据发起的变动。</p>
 */
@Slf4j
@Component
public class InventoryChangeEventListener {

    /** 决定是否启用 WMS 库位账的模块码（与迁移 V11.600.0 拆出的模块一致）。 */
    static final String WMS_MODULE = "wms";

    private final InventoryService inventoryService;
    private final StockService stockService;
    private final ModuleEntitlementResolver entitlementResolver;
    private final SecurityContext securityContext;
    /** 批次台账（{@code batch_number} / {@code batch_flow_record}）唯一写入口。 */
    private final BatchLedgerService batchLedgerService;

    public InventoryChangeEventListener(InventoryService inventoryService,
                                        StockService stockService,
                                        ModuleEntitlementResolver entitlementResolver,
                                        SecurityContext securityContext,
                                        BatchLedgerService batchLedgerService) {
        this.inventoryService = inventoryService;
        this.stockService = stockService;
        this.entitlementResolver = entitlementResolver;
        this.securityContext = securityContext;
        this.batchLedgerService = batchLedgerService;
    }

    @EventListener
    @Transactional(rollbackFor = Exception.class)
    public void onInventoryChange(InventoryChangeEvent e) {
        if (e.getQuantity() == null || e.getQuantity().signum() == 0) {
            return;
        }
        // 第一步：ERP 账（裁决者，必经）
        applyViaErp(e);
        // 第一步的批次维度：与 erp_stock 同一事务，批次账不能脱离仓库账单独变动。
        // 未开启批次特性或批次号为空时本方法内部静默跳过（强制必填是单据校验的职责）。
        applyBatchLedger(e);
        // 第二步：库位账跟随（可选，不阻断）
        if (usesWmsLedger()) {
            followUpWmsLedger(e);
        }
    }

    /**
     * 本租户是否用 WMS 库位账。取不到租户、或读开通记录失败时判 false（不做第二步跟随）。
     *
     * @see InventoryChangeEventListener 类注释「失败方向」
     */
    private boolean usesWmsLedger() {
        Long tenantId = securityContext.getCurrentTenantId();
        if (tenantId == null) {
            log.warn("库存变动：当前上下文取不到租户，跳过库位账跟随（ERP 账已完成，不受影响）。");
            return false;
        }
        try {
            Set<String> valid = entitlementResolver.tenantModuleCodes(tenantId);
            return entitlementResolver.isModuleOpen(valid, WMS_MODULE);
        } catch (Exception ex) {
            log.error("库存变动：读取租户[{}]模块开通记录失败，跳过库位账跟随"
                    + "（ERP 账已完成；库位账最多漏记，可对账纠正）。", tenantId, ex);
            return false;
        }
    }

    /**
     * 第二步：让仓库级库位账跟随本事件（按同一增量，不镜像 ERP、不抛业务异常）。
     *
     * <p>外面再包一层 catch 是刻意的双保险：本方法跑在 {@link #onInventoryChange} 的事务里，
     * 任何逃逸的异常都会把第一步的 ERP 过账一起回滚 —— 那就违背了「可选层不许阻断基础业务」。</p>
     */
    private void followUpWmsLedger(InventoryChangeEvent e) {
        try {
            // 派生式：把仓库级库位账按「ERP 当前值 − 已有库位/批次行」重算一遍。
            // 不传本次增量 —— 派生结果与增量无关，且这样对"库位账还是空的"那种历史状态也能一次算对。
            boolean ok = inventoryService.rebalanceWarehouseLevelRow(
                    e.getProductId(), e.getWarehouseId(),
                    UUID.randomUUID().toString(), e.getSourceType(), e.getSourceId(), e.getSourceNo(),
                    e.getOperatorId(), e.getOperatorName());
            if (!ok) {
                log.error("库位账未能跟随本次变动（ERP 账已按权威口径完成，不影响单据）: "
                                + "productId={}, warehouseId={}, quantity={}, 单据={}, 类型={}",
                        e.getProductId(), e.getWarehouseId(), e.getQuantity(), e.getSourceNo(), e.getType());
            }
        } catch (Exception ex) {
            log.error("库位账跟随异常（ERP 账已按权威口径完成，不影响单据）: productId={}, warehouseId={}, 单据={}",
                    e.getProductId(), e.getWarehouseId(), e.getSourceNo(), ex);
        }
    }

    /**
     * 第一步：写 {@code erp_stock}（仓库级汇总账）—— **唯一裁决点**。
     *
     * <p>{@code erp_stock} 是「商品 × 仓库」的单行汇总账，库位/批次维度不在这一层：
     * {@code locationId} 留给 WMS 库位账；{@code batchNo} / 日期由紧随其后的
     * {@link #applyBatchLedger(InventoryChangeEvent)} 写入批次台账（{@code batch_number}）。
     * 这是有意的维度拆分，不是遗漏。</p>
     *
     * <p>返回 false 必须抛出：允许静默失败会让单据显示成功而库存不动（审计 R2/R4 的现场）。</p>
     */
    private void applyViaErp(InventoryChangeEvent e) {
        // 来源上下文一并传下去：这条路径没有 WMS 库位账，erp_stock_log 就是这家租户
        // **唯一**的库存流水，来源单据/操作人丢了就等于流水没有查得到它的钥匙
        StockChangeContext ctx = new StockChangeContext(
                e.getSourceType(), e.getSourceId(), e.getSourceItemId(), e.getSourceNo(),
                UUID.randomUUID().toString(), e.getOperatorId(), e.getOperatorName());
        boolean ok;
        String action;
        if (e.getType() == InventoryChangeEvent.ChangeType.INCREASE) {
            ok = stockService.increaseStock(e.getProductId(), e.getWarehouseId(), e.getQuantity(), e.getUnitPrice(), ctx);
            action = "入账";
        } else {
            ok = stockService.decreaseStock(e.getProductId(), e.getWarehouseId(), e.getQuantity(), ctx);
            action = "扣减";
        }
        if (!ok) {
            throw new WmsBusinessException(erpFailureMessage(action, e));
        }
    }

    /**
     * 批次维度过账：INCREASE → 批次入库，DECREASE → 批次出库。
     *
     * <p>与 {@link #applyViaErp} 同事务：批次可用量不足时抛出的业务异常会连同
     * {@code erp_stock} 的扣减一起回滚，不会出现"仓库账扣了、批次账没扣"的漂移。
     * 批次不存在（过渡期存量单据）只记 warning 跳过，不阻断业务。</p>
     */
    private void applyBatchLedger(InventoryChangeEvent e) {
        BatchLedgerService.Entry entry = new BatchLedgerService.Entry(
                e.getProductId(), e.getWarehouseId(), e.getLocationId(), e.getBatchNo(),
                e.getQuantity(), e.getProductionDate(), e.getValidityDate(),
                e.getSourceType(), e.getSourceId(), e.getSourceItemId(), e.getSourceNo(),
                e.getOperatorId(), e.getOperatorName());
        if (e.getType() == InventoryChangeEvent.ChangeType.INCREASE) {
            batchLedgerService.applyInbound(entry);
        } else {
            batchLedgerService.applyOutbound(entry);
        }
    }

    private String erpFailureMessage(String action, InventoryChangeEvent e) {
        BigDecimal qty = e.getQuantity();
        String base = String.format("ERP 库存%s失败（erp_stock 是唯一权威账本，此处为过账的裁决点）: "
                        + "productId=%s, warehouseId=%s, quantity=%s, 单据=%s",
                action, e.getProductId(), e.getWarehouseId(), qty, e.getSourceNo());
        if (e.getType() == InventoryChangeEvent.ChangeType.DECREASE) {
            return base + "；原因通常是该「商品×仓库」无库存行或可用量不足，请核对库存台账";
        }
        return base + "；原因通常是数量非法或库存行写入失败";
    }
}
