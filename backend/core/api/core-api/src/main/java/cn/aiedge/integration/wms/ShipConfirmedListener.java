package cn.aiedge.integration.wms;

import cn.aiedge.common.event.ShipConfirmedEvent;
import cn.aiedge.erp.sale.outbound.service.SaleOutboundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * WMS 发货确认 → ERP 出库过账编排（2026-10-04 库存扣减点归一）。
 *
 * <p><b>解决的问题：</b>WMS {@code confirmShip} 只做库位级物理扣减，{@code erp_stock} 的记账
 * 必须在 ERP 域完成。WMS 不能直接依赖 {@code erp-sales}（依赖方向），故由 core-api 这一
 * 既定跨模块编排层监听 {@link ShipConfirmedEvent} 并调用
 * {@code SaleOutboundService#confirmFromWms}。</p>
 *
 * <p><b>为什么监听器放 core-api：</b>同 {@code PurchaseReceiptBackfillListener} ——
 * core-api 聚合全部模块依赖，是跨模块编排的唯一定位；WMS 侧只发事件、不注入 ERP Service。</p>
 *
 * <p><b>为什么不用 HTTP：</b>{@code /api/erp/sale-out/confirm} 带
 * {@code @SaCheckPermission}，机机调用无登录态必然 401/403；且 {@code wms_event_outbox}
 * 的派发器已于 2026-09-23 移除。进程内事件无鉴权问题、同事务强一致。</p>
 *
 * <p><b>幂等：</b>真正的幂等闸在 {@code postOutbound}（{@code erp_sale_outbound.stock_posted}），
 * 本监听器可被重复触发而不重复扣账。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipConfirmedListener {

    private final SaleOutboundService saleOutboundService;

    @EventListener
    @Transactional(rollbackFor = Exception.class)
    public void onShipConfirmed(ShipConfirmedEvent ev) {
        if (ev == null || ev.getSaleOrderId() == null) {
            log.warn("发货确认事件缺少销售订单 id，跳过 ERP 出库过账（sourceNo={}）",
                    ev == null ? null : ev.getSourceNo());
            return;
        }
        var outbound = saleOutboundService.confirmFromWms(ev.getSaleOrderId());
        log.info("WMS 发货确认已回写 ERP 出库单: sourceNo={}, orderId={}, outboundId={}, stockPosted={}",
                ev.getSourceNo(), ev.getSaleOrderId(),
                outbound == null ? null : outbound.getId(),
                outbound == null ? null : outbound.getStockPosted());
    }
}
