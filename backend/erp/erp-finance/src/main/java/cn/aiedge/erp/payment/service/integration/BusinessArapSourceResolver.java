package cn.aiedge.erp.payment.service.integration;

import java.util.List;

/**
 * 业务单据 → 应收/应付「来源」解析端口（依赖倒置，实现在业务模块侧）。
 *
 * <p><b>为什么需要它</b>：收付款集成要把一笔业务单据对应到已建立的应收/应付以便核销，
 * 但业务单据与它产生的应收/应付既不同表、往往也不是同一个 ID。典型例子：销售侧的应收
 * 是按 {@code SALE_SHIPMENT + 出库单ID} 建立的（见
 * {@code SalesAccountingService#createReceivableOnShipment}），而收付款集成拿到的是
 * <b>销售订单ID</b>；采购侧同理（{@code PURCHASE_RECEIPT + 收货单ID} vs 采购订单ID）。
 * 解析所需的业务查询在各业务模块内部，而 {@code erp-finance} 不能反向依赖它们
 * （{@code erp-sales}/{@code erp-purchase} 均已依赖 {@code erp-finance}）。</p>
 *
 * <p><b>职责边界</b>：实现方只负责把业务单据映射到应收/应付的来源标识
 * （{@code sourceType + sourceId}）；「是否真的存在应收/应付」「是否唯一」「核销动作」
 * 仍全部由财务侧判定与执行。这样业务模块无需直接读写财务表（避免采购侧直接注入
 * {@code PayableMapper} 那样的越界）。</p>
 *
 * <p><b>缺实现时</b>：返回空列表，财务侧按「尚未建应收/应付」降级为不核销并打 debug 日志，
 * 不抛异常、不阻断单据。</p>
 */
public interface BusinessArapSourceResolver {

    /** 是否负责该业务来源类型（如 {@code SALE_ORDER}、{@code PURCHASE_ORDER}）。 */
    boolean supports(String businessSourceType);

    /** 业务单据ID → 其可能产生的应收来源；未出库/未建应收时返回空列表。 */
    List<ArapSource> resolveReceivableSources(Long businessId);

    /** 业务单据ID → 其可能产生的应付来源；未入库/未建应付时返回空列表。 */
    List<ArapSource> resolvePayableSources(Long businessId);

    /**
     * 应收/应付的来源标识，对应 {@code finance_receivable} / {@code finance_payable}
     * 的 {@code source_type + source_id} 两列。
     */
    record ArapSource(String sourceType, Long sourceId) {
    }
}
