package cn.aiedge.wms.inventory.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.StockAbsoluteSetEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/**
 * {@code erp_stock} 绝对量写入后的**库位账重平衡**监听（进程内，wms 侧）。
 *
 * <h3>解决什么</h3>
 * <p>{@code StockServiceImpl.adjustToAbsolute}（库存调整单 / 盘点 {@code checkStock} /
 * sync-engine 绝对量镜像）把 {@code erp_stock} 写成绝对量，但**不发任何库存事件**
 * ⇒ wms 的库位账不跟随 ⇒ 不变式 {@code Σ wms_inventory = erp_stock} 漂移。
 * 本监听器收到 {@link StockAbsoluteSetEvent} 后只做一件事：重算该「商品 × 仓库」的
 * **仓库级平衡行**。</p>
 *
 * <h3>为什么只重平衡、绝不走 {@code applyViaErp}</h3>
 * <p>绝对量已经写进 {@code erp_stock} 了，再经增量入口写一次就是二次过账。
 * 这也正是本事件不复用 {@code InventoryChangeEvent} 的原因（见该事件类注释）。</p>
 *
 * <h3>时机与失败方向</h3>
 * <ul>
 *   <li>同线程同步 {@code @EventListener}（**不是** {@code @TransactionalEventListener(AFTER_COMMIT)}）：
 *       必须看见发布方刚写完的 {@code erp_stock} 值；AFTER_COMMIT 还来不及读且语义错位。</li>
 *   <li>失败只记 ERROR、**绝不抛** —— 抛出去会把已经写好的 {@code erp_stock} 一起回滚，
 *       就变成"可选的库位账阻断绝对量写入"（L0 之前的老毛病）。</li>
 *   <li>未开通 wms 的租户直接跳过：那种租户没有 wms 行，重平衡会凭空建行（错方向）。</li>
 * </ul>
 *
 * @see cn.aiedge.common.event.StockAbsoluteSetEvent
 */
@Slf4j
@Component
public class StockAbsoluteSetListener {

    /** 决定是否启用 WMS 库位账的模块码（与 V11.600.0 拆出的模块一致）。 */
    static final String WMS_MODULE = "wms";

    private final InventoryService inventoryService;
    private final ModuleEntitlementResolver entitlementResolver;
    private final SecurityContext securityContext;

    public StockAbsoluteSetListener(InventoryService inventoryService,
                                    ModuleEntitlementResolver entitlementResolver,
                                    SecurityContext securityContext) {
        this.inventoryService = inventoryService;
        this.entitlementResolver = entitlementResolver;
        this.securityContext = securityContext;
    }

    @EventListener
    @Transactional(rollbackFor = Exception.class)
    public void onStockAbsoluteSet(StockAbsoluteSetEvent e) {
        if (e == null || e.getProductId() == null || e.getWarehouseId() == null) {
            return;
        }
        if (!usesWmsLedger()) {
            return;
        }
        try {
            boolean ok = inventoryService.rebalanceWarehouseLevelRow(
                    e.getProductId(), e.getWarehouseId(), e.traceId(),
                    e.getSourceType(), e.getSourceId(), e.getSourceNo(),
                    e.getOperatorId(), e.getOperatorName());
            if (!ok) {
                log.error("绝对量写入后库位账重平衡未成功（erp_stock 已完成，不影响单据；库位账待对账）: "
                                + "productId={}, warehouseId={}, sourceType={}, sourceNo={}",
                        e.getProductId(), e.getWarehouseId(), e.getSourceType(), e.getSourceNo());
            }
        } catch (Exception ex) {
            // 双保险：任何逃逸异常都不能把发布方已完成的 erp_stock 写入一起回滚
            log.error("绝对量写入后库位账重平衡异常（erp_stock 已完成，不影响单据）: "
                            + "productId={}, warehouseId={}, sourceType={}, sourceNo={}",
                    e.getProductId(), e.getWarehouseId(), e.getSourceType(), e.getSourceNo(), ex);
        }
    }

    /**
     * 本租户是否用 WMS 库位账。取不到租户、或读开通记录失败时判 false（不做重平衡）。
     * 与 {@link InventoryChangeEventListener#usesWmsLedger()} 同口径。
     */
    private boolean usesWmsLedger() {
        Long tenantId = securityContext.getCurrentTenantId();
        if (tenantId == null) {
            log.warn("绝对量调整：当前上下文取不到租户，跳过库位账重平衡（erp_stock 已完成，不受影响）。");
            return false;
        }
        try {
            Set<String> valid = entitlementResolver.tenantModuleCodes(tenantId);
            return entitlementResolver.isModuleOpen(valid, WMS_MODULE);
        } catch (Exception ex) {
            log.error("绝对量调整：读取租户[{}]模块开通记录失败，跳过库位账重平衡（erp_stock 已完成）。",
                    tenantId, ex);
            return false;
        }
    }
}
