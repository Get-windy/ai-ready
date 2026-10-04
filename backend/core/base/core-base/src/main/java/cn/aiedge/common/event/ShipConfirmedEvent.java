package cn.aiedge.common.event;

/**
 * WMS 发货确认 → ERP 出库过账请求事件（进程内）。
 *
 * <p><b>用途：</b>WMS {@code confirmShip} 完成「库位级物理扣减」后，需要让 ERP 侧的销售出库单
 * 推进为已发货并触发 {@code erp_stock} 过账。WMS 不直接依赖 {@code erp-sales}
 * （模块依赖方向要求），故发布本事件，由 core-api 的编排层监听并调用
 * {@code SaleOutboundService#confirmFromWms}。</p>
 *
 * <p><b>为什么不用 {@code wms_event_outbox}：</b>那条 HTTP 派发通道在 2026-09-23 已被移除
 * （端点带 Sa-Token 登录拦截、内部调用必然 401，且接收端是空壳）。跨模块联动一律走进程内
 * Spring 事件——先例 {@link PurchaseReceiptBackfillEvent}、{@link InventoryChangeEvent}。</p>
 *
 * <p><b>事务性：</b>监听方为同线程同步监听（{@code @EventListener} + {@code @Transactional}），
 * 异常会传播回发布方事务 ⇒ 发货确认与出库过账强一致。</p>
 */
public class ShipConfirmedEvent {

    /** 关联的销售订单主键（WMS 侧 {@code WmsShipTask.sourceOrderId}）。 */
    private final Long saleOrderId;

    /** 来源发货任务单号，仅用于日志追踪。 */
    private final String sourceNo;

    public ShipConfirmedEvent(Long saleOrderId, String sourceNo) {
        this.saleOrderId = saleOrderId;
        this.sourceNo = sourceNo;
    }

    public Long getSaleOrderId() { return saleOrderId; }

    public String getSourceNo() { return sourceNo; }
}
