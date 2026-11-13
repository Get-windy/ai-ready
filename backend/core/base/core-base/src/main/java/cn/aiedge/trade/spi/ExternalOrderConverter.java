package cn.aiedge.trade.spi;

import cn.aiedge.trade.dto.ExternalOrderDTO;

/**
 * 外部订单 → 内部销售订单的转换契约（SPI）。
 *
 * <h2>为什么放在 core-base 而不是直接调用销售服务</h2>
 * <p>外部订单接入（{@code cn.aiedge.trade}）在 {@code core-base}，销售订单在
 * {@code erp/erp-sales}；按本仓依赖方向 <b>core-base 不能依赖 erp-sales</b>。
 * 因此把转换口放在中间层，由销售模块提供实现，接入层用 {@code ObjectProvider} 可选注入。
 * 同层先例：{@code cn.aiedge.base.sales.SaleOrderProvider}。</p>
 *
 * <h2>契约</h2>
 * <ul>
 *   <li><b>幂等</b>：同一 {@code (channelCode, externalOrderId)} 只建一张销售订单；
 *       重复调用返回已有订单 ID（实现方按 {@code thirdPartyOrderNo = channelCode:externalOrderId} 判重）。</li>
 *   <li><b>失败必须抛异常</b>：商品未映射、客户无法确定、金额异常等一律抛
 *       {@code BusinessException}，由接入层把 {@code external_order_raw.process_status}
 *       置为失败并记录原因。<b>禁止返回 0 / 时间戳等伪造 ID</b>。</li>
 *   <li><b>不静默丢行</b>：任何一行外部明细无法映射到本地商品，整单失败并说明是哪一行。</li>
 * </ul>
 */
public interface ExternalOrderConverter {

    /**
     * 转换并落库为内部销售订单。
     *
     * @return 内部销售订单 ID（真实主键）
     */
    Long convert(ExternalOrderConversionRequest request);

    /**
     * 转换入参。
     *
     * @param channelCode        渠道编码（TAOBAO / JD / ERP_API ...）
     * @param channelName        渠道名称（用于自动创建渠道客户档案）
     * @param orderSource        订单来源（erp_sale_order.order_source 口径）
     * @param tenantId           归属租户（取 external_order_raw.tenant_id）
     * @param defaultCustomerId  渠道配置指定的默认客户；为空时由实现方创建/复用「渠道客户」
     * @param defaultWarehouseId 渠道配置指定的默认仓库，可为空
     * @param order              已解析的外部订单
     */
    record ExternalOrderConversionRequest(String channelCode,
                                          String channelName,
                                          Integer orderSource,
                                          Long tenantId,
                                          Long defaultCustomerId,
                                          Long defaultWarehouseId,
                                          ExternalOrderDTO order) {
    }
}
