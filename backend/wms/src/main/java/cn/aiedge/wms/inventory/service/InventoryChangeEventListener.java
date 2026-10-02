package cn.aiedge.wms.inventory.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.InventoryChangeEvent;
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
 * <h3>分流判据</h3>
 * <p>租户开通了 {@code wms} 模块 → 走 WMS 库位账（{@link InventoryService}，它会在同事务内镜像回
 * {@code erp_stock}）；未开通 → **直写 ERP 账**（{@link StockService}）。
 * 直写 ERP 与 {@code SaleOrderServiceImpl} 里既有的 ERP 直写先例同路（那条路一直没经过 WMS）。</p>
 *
 * <h3>失败方向：判不出租户 → 走 ERP 直写</h3>
 * <p>两条路失败后果不对称：</p>
 * <ul>
 *   <li>把 WMS 租户误判成非 WMS → 库位账漏记（可由 ERP 账对账纠正，且库位账本就以 erp_stock 为准）；</li>
 *   <li>把非 WMS 租户误判成 WMS → **开单直接失败**，基础业务被可选模块挡住。</li>
 * </ul>
 * <p>故 {@link #usesWmsLedger()} 在「租户上下文取不到」或「读开通记录异常」时一律判为 <b>false</b>
 * （走 ERP），并记 ERROR。这条方向与 {@code ModuleEntitlementResolver} 文档里
 * 「模块门不是数据隔离的最后一道防线」的取向不同是**刻意的**：那说的是接口层 403，
 * 而这里决定的是「账本写哪一本」，ERP 账是权威且永不缺席的那本。</p>
 *
 * <p><b>已知缺口（已立任务，非本类职责）</b>：变动明细（库存流水）目前只有 WMS 侧的
 * {@code wms_inventory_log}，走 ERP 直写的租户看不到流水 —— 需补 {@code erp_stock_log}。</p>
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

    public InventoryChangeEventListener(InventoryService inventoryService,
                                        StockService stockService,
                                        ModuleEntitlementResolver entitlementResolver,
                                        SecurityContext securityContext) {
        this.inventoryService = inventoryService;
        this.stockService = stockService;
        this.entitlementResolver = entitlementResolver;
        this.securityContext = securityContext;
    }

    @EventListener
    @Transactional(rollbackFor = Exception.class)
    public void onInventoryChange(InventoryChangeEvent e) {
        if (e.getQuantity() == null || e.getQuantity().signum() == 0) {
            return;
        }
        if (usesWmsLedger()) {
            applyViaWms(e);
        } else {
            applyViaErp(e);
        }
    }

    /**
     * 本租户是否用 WMS 库位账。取不到租户、或读开通记录失败时判 false（走 ERP 直写）。
     *
     * @see InventoryChangeEventListener 类注释「失败方向」
     */
    private boolean usesWmsLedger() {
        Long tenantId = securityContext.getCurrentTenantId();
        if (tenantId == null) {
            log.warn("库存变动分流：当前上下文取不到租户，按「未开通 WMS」处理，走 ERP 直写 erp_stock。");
            return false;
        }
        try {
            Set<String> valid = entitlementResolver.tenantModuleCodes(tenantId);
            return entitlementResolver.isModuleOpen(valid, WMS_MODULE);
        } catch (Exception ex) {
            log.error("库存变动分流：读取租户[{}]模块开通记录失败，本次退回 ERP 直写 erp_stock"
                    + "（ERP 账是权威账，误判到 WMS 会让开单直接失败）。", tenantId, ex);
            return false;
        }
    }

    /** WMS 路径：库位账 + 同事务镜像 erp_stock（成本随事件带给移动加权平均，审计 A2）。 */
    private void applyViaWms(InventoryChangeEvent e) {
        if (e.getType() == InventoryChangeEvent.ChangeType.INCREASE) {
            inventoryService.increase(e.getProductId(), e.getWarehouseId(), e.getLocationId(), e.getBatchNo(),
                    e.getQuantity(), UUID.randomUUID().toString(), e.getSourceType(), e.getSourceId(), e.getSourceNo(),
                    e.getOperatorId(), e.getOperatorName(),
                    // 成本随事件一路带到 WMS 轨与 ERP 轨，采购成本才能进库存（审计 A2）
                    e.getUnitPrice());
        } else {
            inventoryService.decrease(e.getProductId(), e.getWarehouseId(), e.getLocationId(), e.getBatchNo(),
                    e.getQuantity(), UUID.randomUUID().toString(), e.getSourceType(), e.getSourceId(), e.getSourceNo(),
                    e.getOperatorId(), e.getOperatorName());
        }
    }

    /**
     * ERP 直写路径：只写 {@code erp_stock}（仓库级汇总账），不碰 WMS 库位账。
     *
     * <p>库位/批次维度在 ERP 轨本就不存在（原镜像逻辑也会丢弃），故此处刻意忽略
     * {@code locationId} / {@code batchNo} —— 这是有意的降维，不是遗漏。</p>
     *
     * <p>返回 false 必须抛出：ERP 直写通常沿用了 WMS 侧的「唯一写入口」语义 ——
     * 允许静默失败会让单据显示成功而库存不动（审计 R2/R4 的现场）。</p>
     */
    private void applyViaErp(InventoryChangeEvent e) {
        // 来源上下文一并传下去：这条路径没有 WMS 库位账，erp_stock_log 就是这家租户
        // **唯一**的库存流水，来源单据/操作人丢了就等于流水没有查得到它的钥匙
        StockChangeContext ctx = new StockChangeContext(
                e.getSourceType(), e.getSourceId(), e.getSourceNo(),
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

    private String erpFailureMessage(String action, InventoryChangeEvent e) {
        BigDecimal qty = e.getQuantity();
        String base = String.format("ERP 库存%s失败（erp_stock，租户未开通 WMS 模块故走 ERP 直写）: "
                        + "productId=%s, warehouseId=%s, quantity=%s, 单据=%s",
                action, e.getProductId(), e.getWarehouseId(), qty, e.getSourceNo());
        if (e.getType() == InventoryChangeEvent.ChangeType.DECREASE) {
            return base + "；原因通常是该「商品×仓库」无库存行或可用量不足，请核对库存台账";
        }
        return base + "；原因通常是数量非法或库存行写入失败";
    }
}
