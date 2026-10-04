package cn.aiedge.base.sales;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 「销售订单发货来源」的提供方契约（SPI）。
 *
 * <h2>为什么存在（分层理由，改之前先读）</h2>
 * <p>WMS 发货单必须挂一张真实的销售订单（它是出库过账的唯一去向：{@code confirmFromWms} 的入参
 * 就是 {@code saleOrderId}）。但订单在销售模块（{@code erp/erp-sales}，表 {@code erp_sale_order}），
 * 而按本仓既定依赖方向 <b>{@code wms} 不依赖 {@code erp-sales}</b>。因此把读取口放在中间的
 * {@code core-base}，由销售模块提供实现，消费方（wms）用 {@code ObjectProvider} <b>可选注入</b>。</p>
 *
 * <p>可选注入同时解决两件事：① 依赖方向（接口在 core-base，两边各自依赖它）；
 * ② 可选模块语义（{@code erp-sales} 不在时 {@code getIfAvailable()} 返回 null，WMS 降级而非启动失败）。
 * 同层先例：{@code cn.aiedge.base.purchase.PurchaseOrderPriceProvider}、
 * {@code cn.aiedge.base.credit.TradeCreditTermProvider}。</p>
 *
 * <h2>职责边界：归属由实现方判，不由消费方判</h2>
 * <p>WMS 只拿得到 {@code saleOrderId}，无从知道它属于哪个租户，也不该知道
 * {@code erp_sale_order} 的租户字段怎么存。故<b>签名带 {@code tenantId}、由实现方比对</b>——
 * 归属校验是 ERP 的职责。这样在无会话场景（PDA、后续下推接口）也不会因为"会话租户不可用"而查不到。</p>
 *
 * <p><b>容错约定</b>：实现方<b>不得抛异常</b>。不存在 / 不属于该租户 / 状态不允许发货 一律返回
 * {@code null}（调用方据此拒绝建单）。</p>
 */
public interface SaleOrderProvider {

    /**
     * 解析一张可用于发货的销售订单。
     *
     * @param saleOrderId 销售订单 ID（发货单的 sourceOrderId）
     * @param tenantId    期望归属的租户（调用方会话租户）；实现方负责比对
     * @return 命中且状态允许发货时返回摘要；否则 {@code null}
     */
    SaleOrderBrief resolveForShip(Long saleOrderId, Long tenantId);

    /**
     * 解析一批销售订单的「订单头 + 可拣货行」，供 WMS 下达销售订单时生成拣货任务与明细。
     *
     * <p><b>与 {@link #resolveForShip} 的分工</b>：后者只回答「能不能发货」，本方法面向拣货建单，
     * 额外带出仓库/客户快照与逐行可拣数量。二者共用同一套状态口径与不抛异常约定。</p>
     *
     * <p><b>返回语义</b>：入参每个 id 至多对应一条结果，按「存在且属于该租户」筛选；不存在 /
     * 租户不符的 id <b>直接不出现在返回值里</b>（调用方按 id 比对即可区分），不返回 null 元素。</p>
     *
     * <p><b>字段口径</b>：{@code pickable} 由实现方按「可拣货状态」判定（与
     * {@code resolveForShip} 的 SHIPPABLE_STATUS 同口径），消费方据此门控、不自行复刻状态字典；
     * {@code lines} 只包含「订单量 − 已出库量 &gt; 0」的行，且 {@code pickableQuantity} 已是该差值
     * （已出库量属 ERP 存储细节，不外泄给 WMS）。状态不允许拣货时 {@code lines} 为空。</p>
     *
     * @param saleOrderIds 销售订单 ID 列表
     * @param tenantId     期望归属的租户（调用方会话租户，可为 null）；实现方负责比对
     * @return 存在且归属匹配的订单摘要列表；一条都没有时返回空列表
     */
    List<SaleOrderPickBrief> resolveForPick(List<Long> saleOrderIds, Long tenantId);

    /**
     * 发货所需的订单摘要（只暴露 WMS 用得到的字段，避免把 ERP 实体泄漏给 WMS）。
     *
     * @param statusText      状态中文（如「待发货」「已取消」），用于拒绝时给现场可读的原因
     * @param orderedQuantity 订单订货总量（{@code erp_sale_order.total_quantity}），发货数量守护的上限
     * @param shippedQuantity 已发累计（{@code erp_sale_order.shipped_quantity}），发货数量守护的已占用额度
     */
    record SaleOrderBrief(Long id, String orderNo, Long tenantId, Integer status,
                          String statusText, Long customerId, String customerName,
                          BigDecimal orderedQuantity, BigDecimal shippedQuantity) {
    }

    /**
     * 拣货建单所需的销售订单摘要（订单头快照 + 可拣货行）。
     *
     * @param pickable    状态是否允许拣货（实现方按与发货同口径的 SHIPPABLE_STATUS 判定）
     * @param statusText  状态中文，供消费方在跳过时给出可读原因
     * @param lines       可拣货行（已过滤掉未出库量 ≤ 0 的行）；不可拣货时为空列表
     */
    record SaleOrderPickBrief(Long id, String orderNo, Integer status, String statusText,
                              boolean pickable, Long customerId, String customerName,
                              Long warehouseId, String warehouseName, LocalDateTime expectedShipTime,
                              List<SaleOrderPickLine> lines) {
    }

    /**
     * 可拣货行：只暴露 WMS 建拣货明细所需字段。
     *
     * @param pickableQuantity 未出库量（订单量 − 已出库量），即应拣数量
     */
    record SaleOrderPickLine(Long productId, String productCode, String productName,
                             String productSpec, String productUnit, BigDecimal pickableQuantity) {
    }
}
