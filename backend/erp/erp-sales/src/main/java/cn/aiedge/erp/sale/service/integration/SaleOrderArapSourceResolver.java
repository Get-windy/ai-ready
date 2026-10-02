package cn.aiedge.erp.sale.service.integration;

import cn.aiedge.erp.payment.service.integration.BusinessArapSourceResolver;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 销售侧「业务单据 → 应收来源」解析实现，实现财务侧定义的
 * {@link BusinessArapSourceResolver} 端口。
 *
 * <p>收付款集成（{@code PaymentBusinessIntegrationService#createReceiptFromSale}）拿到的是
 * <b>销售订单ID</b>，而销售侧的应收是按 <b>{@code SALE_SHIPMENT + 销售出库单ID}</b> 建立的
 * （见 {@link SalesAccountingService#createReceivableOnShipment}）。本类负责用既有的
 * {@link SaleOutboundMapper#selectByOrderId(Long)} 把订单映射到出库单，再交出候选应收来源；
 * 「是否有应收、是否唯一、是否核销」仍由财务侧判定，本类不读写任何财务表。</p>
 *
 * <p>一张订单可能分多次出库 ⇒ 交出<b>全部</b>非取消出库单作为候选，绝不替财务侧猜一张。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SaleOrderArapSourceResolver implements BusinessArapSourceResolver {

    /** 销售出库单「已取消」状态（口径见 {@code SaleOutbound.status}）。 */
    private static final int OUTBOUND_STATUS_CANCELLED = 12;

    /** 销售应收的来源类型（与 SalesAccountingService 记账口径一致）。 */
    private static final String AR_SOURCE_TYPE_SALE_SHIPMENT = "SALE_SHIPMENT";

    /** 本端口负责的业务来源类型：销售订单。 */
    private static final String BUSINESS_SOURCE_TYPE_SALE_ORDER = "SALE_ORDER";

    private final SaleOutboundMapper saleOutboundMapper;

    @Override
    public boolean supports(String businessSourceType) {
        return BUSINESS_SOURCE_TYPE_SALE_ORDER.equals(businessSourceType);
    }

    @Override
    public List<ArapSource> resolveReceivableSources(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        List<SaleOutbound> outbounds = saleOutboundMapper.selectByOrderId(orderId);
        if (outbounds == null || outbounds.isEmpty()) {
            log.debug("销售订单尚未出库，无应收来源: orderId={}", orderId);
            return List.of();
        }
        List<ArapSource> sources = new ArrayList<>();
        for (SaleOutbound outbound : outbounds) {
            if (outbound.getId() == null) {
                continue;
            }
            if (outbound.getStatus() != null && outbound.getStatus() == OUTBOUND_STATUS_CANCELLED) {
                continue;   // 已取消出库单的应收已被 cancelBySource 作废，不再作为核销候选
            }
            sources.add(new ArapSource(AR_SOURCE_TYPE_SALE_SHIPMENT, outbound.getId()));
        }
        return sources;
    }

    @Override
    public List<ArapSource> resolvePayableSources(Long orderId) {
        // 销售订单不产生应付，返回空即可。
        return List.of();
    }
}
