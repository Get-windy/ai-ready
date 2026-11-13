package cn.aiedge.erp.sale.provider;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.service.PartyService;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import cn.aiedge.erp.sale.dto.SaleOrderItemDTO;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.service.ISaleOrderService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.service.ProductService;
import cn.aiedge.trade.dto.ExternalOrderDTO;
import cn.aiedge.trade.entity.ExternalSkuMapping;
import cn.aiedge.trade.mapper.ExternalSkuMappingMapper;
import cn.aiedge.trade.spi.ExternalOrderConverter;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 外部订单 → 销售订单的落库实现。
 *
 * <h2>落单口径</h2>
 * <ul>
 *   <li><b>客户</b>：渠道配置指定 {@code defaultCustomerId} 时直用；否则按渠道建/复用
 *       「渠道客户」（{@code party_code = EC_<渠道>}）。<b>不</b>按买家昵称/手机号自动建客户：
 *       平台买家不是 ERP 往来单位，按手机号猜客户会在同名/换号时把账挂错。</li>
 *   <li><b>商品</b>：外部行 → 本地商品按 {@code skuCode}（商家编码/本地 SKU）→
 *       {@code external_sku_mapping} 反查。任一行映射不到则整单失败，并指明是哪一行。</li>
 *   <li><b>金额</b>：先由销售服务按本地价格档案算出权威商品金额，再以「平台实付」为应收：
 *       {@code discountAmount = 本地商品金额 + 运费 - 促销 - 平台实付}。这样既不信任外部报文里的
 *       单价（防篡改），又能保证订单应收与平台结算一致。</li>
 *   <li><b>幂等</b>：{@code thirdPartyOrderNo = channelCode:externalOrderId}，重复导入返回已有订单。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExternalOrderSaleConverter implements ExternalOrderConverter {

    private static final Integer PARTY_TYPE_CUSTOMER = 1;
    private static final Integer PARTY_STATUS_ENABLED = 1;

    private final ISaleOrderService saleOrderService;
    private final PartyService partyService;
    private final ProductService productService;
    private final ExternalSkuMappingMapper skuMappingMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long convert(ExternalOrderConversionRequest request) {
        ExternalOrderDTO order = request.order();
        if (order == null || StrUtil.isBlank(order.getExternalOrderId())) {
            throw new BusinessException("外部订单缺少 externalOrderId，无法转换");
        }

        String idempotencyKey = request.channelCode() + ":" + order.getExternalOrderId();
        SaleOrder existing = saleOrderService.getByThirdPartyOrderNo(idempotencyKey);
        if (existing != null) {
            log.info("外部订单已导入过，复用销售订单: key={}, orderId={}", idempotencyKey, existing.getId());
            return existing.getId();
        }

        Long customerId = resolveCustomer(request);
        Long warehouseId = request.defaultWarehouseId();

        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setTenantId(request.tenantId());
        dto.setOrderDate(order.getOrderTime() != null ? order.getOrderTime().toLocalDate() : LocalDate.now());
        dto.setSaleType(1);
        dto.setOrderSource(request.orderSource());
        dto.setCustomerId(customerId);
        dto.setWarehouseId(warehouseId);
        dto.setThirdPartyOrderNo(idempotencyKey);
        dto.setReceiverName(order.getReceiverName());
        dto.setReceiverPhone(order.getReceiverPhone());
        dto.setShippingAddress(joinAddress(order));
        dto.setBuyerRemark(order.getBuyerRemark());
        dto.setShippingFee(nvl(order.getShippingFee()));
        dto.setRemark("外部订单自动导入: " + request.channelCode() + "/" + order.getExternalOrderId());
        dto.setItems(buildItems(request, order, warehouseId));

        // 先算一次权威金额（本地价格档案），再按平台实付倒推优惠差额。
        // createOrder 内部会再算一次：同一商品/客户/数量下结果一致，差额保持不变。
        saleOrderService.calculateAmount(dto);
        applyPlatformPaidAmount(dto, order);

        Long orderId = saleOrderService.createOrder(dto);
        log.info("外部订单转换成功: key={}, saleOrderId={}, billAmount={}",
                idempotencyKey, orderId, dto.getBillAmount());
        return orderId;
    }

    /**
     * 以平台实付为应收：discountAmount = 本地商品金额 + 运费 − 促销 − 平台实付。
     * 平台数据缺失实付/订单金额时不调整（保留本地算出的金额，并告警）。
     */
    private void applyPlatformPaidAmount(SaleOrderDTO dto, ExternalOrderDTO order) {
        BigDecimal platformPaid = order.getPaidAmount() != null ? order.getPaidAmount() : order.getOrderAmount();
        if (platformPaid == null) {
            log.warn("外部订单未提供实付金额，按本地价格落单: externalOrderId={}", order.getExternalOrderId());
            return;
        }
        BigDecimal promo = nvl(dto.getPromoDiscount()).add(nvl(dto.getCouponAmount()));
        BigDecimal discount = nvl(dto.getProductAmount()).add(nvl(dto.getShippingFee()))
                .subtract(promo).subtract(platformPaid);
        dto.setDiscountAmount(discount);
        // 回写最终应收：billAmount = 商品金额 + 运费 − 优惠 − 促销（与 createOrder 同公式）
        dto.setBillAmount(nvl(dto.getProductAmount()).add(nvl(dto.getShippingFee()))
                .subtract(discount).subtract(promo));
        log.info("外部订单按平台实付对齐: externalOrderId={}, platformPaid={}, localProductAmount={}, discount={}",
                order.getExternalOrderId(), platformPaid, dto.getProductAmount(), discount);
    }

    /**
     * 客户：配置优先 → 渠道客户档案（按 {@code party_code = EC_<渠道>} 复用/创建）。
     */
    private Long resolveCustomer(ExternalOrderConversionRequest request) {
        if (request.defaultCustomerId() != null) {
            Party configured = partyService.getById(request.defaultCustomerId());
            if (configured == null) {
                throw new BusinessException("渠道配置的默认客户不存在: id=" + request.defaultCustomerId());
            }
            return configured.getId();
        }

        String partyCode = "EC_" + request.channelCode();
        Party channelCustomer = partyService.getByPartyCode(partyCode);
        if (channelCustomer != null) {
            return channelCustomer.getId();
        }

        Party party = new Party();
        party.setTenantId(request.tenantId());
        party.setPartyCode(partyCode);
        party.setPartyName(StrUtil.blankToDefault(request.channelName(), request.channelCode()) + "（渠道客户）");
        party.setPartyType(PARTY_TYPE_CUSTOMER);
        party.setStatus(PARTY_STATUS_ENABLED);
        party.setRemark("外部电商渠道自动创建：订单归属客户，不按买家逐一建档");
        if (!partyService.save(party) || party.getId() == null) {
            throw new BusinessException("创建渠道客户失败: " + partyCode);
        }
        log.info("已创建渠道客户: code={}, id={}", partyCode, party.getId());
        return party.getId();
    }

    private List<SaleOrderItemDTO> buildItems(ExternalOrderConversionRequest request,
                                              ExternalOrderDTO order, Long warehouseId) {
        if (order.getItems() == null || order.getItems().isEmpty()) {
            throw new BusinessException("外部订单没有商品明细: " + order.getExternalOrderId());
        }

        List<SaleOrderItemDTO> items = new ArrayList<>(order.getItems().size());
        int lineNo = 1;
        for (ExternalOrderDTO.ExternalOrderItemDTO externalItem : order.getItems()) {
            Product product = resolveProduct(request.channelCode(), externalItem);
            if (product == null) {
                throw new BusinessException("外部商品未映射本地商品: 第" + lineNo + "行"
                        + " externalSkuId=" + externalItem.getExternalSkuId()
                        + " externalProductId=" + externalItem.getExternalProductId()
                        + " skuCode=" + externalItem.getSkuCode()
                        + " title=" + externalItem.getProductTitle()
                        + "；请先在商品档案维护 SKU 或配置 external_sku_mapping");
            }

            int quantity = externalItem.getQuantity() == null ? 0 : externalItem.getQuantity();
            if (quantity <= 0) {
                throw new BusinessException("外部订单第" + lineNo + "行数量非法: " + externalItem.getQuantity());
            }

            SaleOrderItemDTO item = new SaleOrderItemDTO();
            item.setLineNo(lineNo++);
            item.setProductId(product.getId());
            item.setSku(product.getSku());
            item.setProductCode(product.getProductCode());
            item.setProductName(product.getProductName());
            item.setUnit(product.getUnit());
            item.setQuantity(BigDecimal.valueOf(quantity));
            item.setWarehouseId(warehouseId);
            // 单价只做参考快照：createOrder 内部由 PricingService 解析权威价，
            // 平台成交差额统一在表头 discountAmount 里体现
            item.setUnitPrice(externalItem.getPaidPrice() != null
                    ? externalItem.getPaidPrice() : externalItem.getUnitPrice());
            items.add(item);
        }
        return items;
    }

    /**
     * 解析本地商品：productId/本地 SKU → 平台映射。
     */
    private Product resolveProduct(String channelCode, ExternalOrderDTO.ExternalOrderItemDTO item) {
        String skuCode = item.getSkuCode();
        if (StrUtil.isBlank(skuCode) && StrUtil.isNotBlank(item.getExternalSkuId())) {
            ExternalSkuMapping mapping = skuMappingMapper.selectOne(new LambdaQueryWrapper<ExternalSkuMapping>()
                    .eq(ExternalSkuMapping::getChannelCode, channelCode)
                    .eq(ExternalSkuMapping::getExternalSkuId, item.getExternalSkuId())
                    .last("LIMIT 1"));
            if (mapping != null) {
                skuCode = mapping.getSkuCode();
            }
        }
        if (StrUtil.isBlank(skuCode)) {
            return null;
        }

        String code = skuCode.trim();
        return productService.lambdaQuery()
                .and(w -> w.eq(Product::getSku, code).or().eq(Product::getProductCode, code))
                .last("LIMIT 1")
                .one();
    }

    private static String joinAddress(ExternalOrderDTO order) {
        String full = StrUtil.concat(true, order.getProvince(), order.getCity(),
                order.getDistrict(), order.getReceiverAddress());
        return StrUtil.isBlank(full) ? null : full.trim();
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
