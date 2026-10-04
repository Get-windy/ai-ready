package cn.aiedge.common.event;

import cn.aiedge.base.sales.SaleOrderProvider.SaleOrderPickBrief;

/**
 * 销售订单「审批通过 → 可拣货」→ WMS 建拣货任务请求事件（进程内）。
 *
 * <p><b>用途：</b>ERP 销售订单审批通过（{@code SaleOrderServiceImpl.approve}，状态写入 2 待发货/3 部分发货）后，
 * 需要让仓库据此生成拣货波次/任务/明细。WMS 不依赖 {@code erp-sales}（依赖方向要求），
 * 故由 ERP 侧发布本事件、WMS 侧 {@code @EventListener} 同线程消费。</p>
 *
 * <p><b>为什么是「主通道」而不是继续调用方轮询 + HTTP：</b>{@code approve} 命中工作流引擎时接口立即返回，
 * 订单 {@code status} 由异步回调回写（实测差约 80ms）；调用方紧接着走
 * {@code POST /api/wms/erp/sale-order} 下达会拿到「状态不允许拣货」。
 * 事件发在 {@code approve} 内（两条路径 —— 同步审批与工作流回调 —— 都汇到该方法），
 * 状态写入之后立即发布，天然避开这个竞态窗口。
 * HTTP 端点仍保留，作为兜底/重放/外部系统入口（见 WMS 侧监听器类注释）。</p>
 *
 * <p><b>为什么载荷直接带 {@link SaleOrderPickBrief}（而不是只带订单 id 回头查）：</b>
 * 若只带 id、由监听器回头查，事件就退化成「通知」，监听器会重新踩一遍「读状态」的时序问题；
 * 并且建单所需的订单头快照与「可拣行」（订单量 − 已出库量）在发布方刚写入状态下是最新鲜的，
 * 直接带上即消除了竞态窗口。</p>
 *
 * <p><b>契约</b>：{@link SaleOrderPickBrief} 来自 core-base 的
 * {@link cn.aiedge.base.sales.SaleOrderProvider}，WMS 本就依赖该契约，不引入新的跨模块类型。</p>
 *
 * <p><b>事务性：</b>监听方为同线程同步监听（{@code @EventListener}，不加 {@code @Async}），
 * 但 WMS 侧以独立事务（{@code REQUIRES_NEW}）消费、失败只记 ERROR、绝不回滚 ERP 审批
 * （见 WMS 监听器注释）。</p>
 */
public class SaleOrderReadyForPickEvent {

    /**
     * 审批通过订单的建单摘要（订单头快照 + 可拣货行）。
     * <p>单张订单一个事件 —— {@code approve} 一次只处理一张订单，无需批量语义。</p>
     */
    private final SaleOrderPickBrief brief;

    public SaleOrderReadyForPickEvent(SaleOrderPickBrief brief) {
        this.brief = brief;
    }

    public SaleOrderPickBrief getBrief() {
        return brief;
    }
}
