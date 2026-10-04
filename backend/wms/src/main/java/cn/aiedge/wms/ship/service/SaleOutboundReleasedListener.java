package cn.aiedge.wms.ship.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.SaleOutboundReleasedEvent;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.enums.WmsTaskStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 销售出库单「下达」→ WMS 下推发货任务（待办 #23，wms 侧消费）。
 *
 * <h3>做什么</h3>
 * <p>ERP {@code SaleOutboundServiceImpl.approve}（审批通过＝下达）发布 {@link SaleOutboundReleasedEvent}，
 * 本监听器据此创建一张 {@code WmsShipTask} + 若干 {@code WmsShipDetail}，覆盖「不拣货直接发货」。
 * 建单复用 {@link ShipService#createTaskFromSource}（同一套幂等与数量守护）。</p>
 *
 * <h3>模块门控</h3>
 * <p>仅当租户开通 {@code wms} 时消费（与 {@code StockAbsoluteSetListener#usesWmsLedger} 同口径）：
 * 未开通 WMS 的租户没有库位账、也没有发货任务界面，下推只会凭空建行。</p>
 *
 * <h3>隔离与失败方向</h3>
 * <ul>
 *   <li>事务隔离在 {@link ShipService#createTaskFromSource}（{@code REQUIRES_NEW}）：ERP 下达与 WMS 建单
 *       分属两个事务。若共用同一事务，WMS 侧建单失败会把 ERP 事务标记为 rollback-only，即便这里 catch
 *       也救不回 → 下达必失败。独立事务后，WMS 失败只回滚它自己。</li>
 *   <li>失败只记 ERROR、**绝不抛**：WMS 是可选下游，不能让它的问题阻断 ERP 销售单据下达。
 *       漏建的发货任务可由 {@code POST /api/wms/erp/sale-outbound} 人工补推
 *       （与 {@code StockAbsoluteSetListener} 的既定失败方向一致）。</li>
 * </ul>
 *
 * @see cn.aiedge.common.event.SaleOutboundReleasedEvent
 */
@Slf4j
@Component
public class SaleOutboundReleasedListener {

    /** 决定是否启用 WMS 的模块码（与 V11.600.0 拆出的模块一致）。 */
    static final String WMS_MODULE = "wms";

    private final ShipService shipService;
    private final ModuleEntitlementResolver entitlementResolver;
    private final SecurityContext securityContext;

    public SaleOutboundReleasedListener(ShipService shipService,
                                        ModuleEntitlementResolver entitlementResolver,
                                        SecurityContext securityContext) {
        this.shipService = shipService;
        this.entitlementResolver = entitlementResolver;
        this.securityContext = securityContext;
    }

    @EventListener
    public void onSaleOutboundReleased(SaleOutboundReleasedEvent e) {
        if (e == null || e.getSaleOrderId() == null) {
            log.warn("出库单下达事件缺少销售订单 id，跳过 WMS 下推（outboundNo={}）",
                    e == null ? null : e.getOutboundNo());
            return;
        }
        if (!usesWmsLedger()) {
            return;
        }
        try {
            WmsShipTask task = new WmsShipTask();
            task.setSourceOrderId(e.getSaleOrderId());
            // 来源单号 = 出库单号：既是现场可读的来源，也是「同一出库单不重复建」的幂等判据。
            task.setSourceOrderNo(e.getOutboundNo());
            task.setWarehouseId(e.getWarehouseId());
            task.setWarehouseName(e.getWarehouseName());
            task.setCustomerId(e.getCustomerId());
            task.setCustomerName(e.getCustomerName());
            task.setStatus(WmsTaskStatus.PENDING);
            task.setRemark("销售出库单[" + e.getOutboundNo() + "]下达自动下推");

            List<WmsShipDetail> details = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            int lineNo = 1;
            for (SaleOutboundReleasedEvent.Line l : e.getItems()) {
                if (l.getProductId() == null || l.getQuantity() == null || l.getQuantity().signum() <= 0) {
                    continue;
                }
                WmsShipDetail d = new WmsShipDetail();
                d.setLineNo(lineNo++);
                d.setProductId(l.getProductId());
                d.setProductCode(l.getProductCode());
                d.setProductName(l.getProductName());
                d.setProductSpec(l.getProductSpec());
                d.setProductUnit(l.getProductUnit());
                d.setExpectedQuantity(l.getQuantity());
                d.setBatchNo(l.getBatchNo());
                d.setLocationId(l.getLocationId());
                d.setLocationCode(l.getLocationCode());
                d.setStatus(0); // 待扫描
                details.add(d);
                total = total.add(l.getQuantity());
            }
            if (details.isEmpty()) {
                log.warn("出库单[{}]下达：无有效商品行，跳过 WMS 下推发货任务", e.getOutboundNo());
                return;
            }
            task.setTotalItems(details.size());
            task.setTotalQuantity(total);
            WmsShipTask created = shipService.createTaskFromSource(task, details);
            log.info("销售出库单下达已下推 WMS 发货任务: outboundNo={}, orderId={}, shipTaskNo={}, items={}, total={}",
                    e.getOutboundNo(), e.getSaleOrderId(),
                    created == null ? null : created.getTaskNo(), details.size(), total);
        } catch (Exception ex) {
            // WMS 是可选的写入下游：失败只记 ERROR，绝不回滚 ERP 下达（独立事务保证隔离）。
            log.error("销售出库单[{}]下达下推 WMS 发货任务失败（ERP 下达不受影响，可经 "
                            + "POST /api/wms/erp/sale-outbound 补推）: orderId={}",
                    e.getOutboundNo(), e.getSaleOrderId(), ex);
        }
    }

    /**
     * 本租户是否用 WMS。取不到租户、或读开通记录失败时判 false（不下推）。
     * 与 {@code InventoryChangeEventListener#usesWmsLedger()} / {@code StockAbsoluteSetListener} 同口径。
     */
    private boolean usesWmsLedger() {
        Long tenantId = securityContext.getCurrentTenantId();
        if (tenantId == null) {
            log.warn("出库单下达：当前上下文取不到租户，跳过 WMS 下推发货任务。");
            return false;
        }
        try {
            Set<String> valid = entitlementResolver.tenantModuleCodes(tenantId);
            return entitlementResolver.isModuleOpen(valid, WMS_MODULE);
        } catch (Exception ex) {
            log.error("出库单下达：读取租户[{}]模块开通记录失败，跳过 WMS 下推发货任务。", tenantId, ex);
            return false;
        }
    }
}
