package cn.aiedge.integration.ai;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.util.List;

/**
 * 外部 AI 集成接口的请求/响应模型（对外字段统一 snake_case）。
 *
 * <p>金额类字段一律用 {@link BigDecimal}，避免 double 精度问题；数量允许小数，
 * 与 ERP 多单位/称重商品口径保持一致。</p>
 */
public final class AiDtos {

    private AiDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateOrderRequest(
            /** 外部 AI 系统的订单号（幂等键的一部分，必填） */
            String externalOrderId,
            /** 外部系统标识；为空时取当前 app_id。与 external_order_id 共同组成幂等键 */
            String source,
            Long customerId,
            String customerPhone,
            String customerCode,
            Long warehouseId,
            /** 下单日期，ISO 格式 yyyy-MM-dd；为空时取服务端当天 */
            String orderDate,
            List<OrderItemRequest> items,
            String remark,
            String buyerRemark,
            String receiverName,
            String receiverPhone,
            String shippingAddress
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OrderItemRequest(
            String sku,
            BigDecimal quantity,
            String remark
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProductItem(
            Long productId,
            String sku,
            String productCode,
            String productName,
            String spec,
            String unit,
            String barcode,
            String brand,
            String imageUrl,
            String status,
            BigDecimal standardPrice,
            BigDecimal wholesalePrice,
            BigDecimal retailPrice,
            String updatedAt
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record StockItem(
            String sku,
            Long productId,
            Long warehouseId,
            String warehouseName,
            boolean found,
            BigDecimal quantity,
            BigDecimal availableQuantity,
            BigDecimal frozenQuantity,
            String unit
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PriceItem(
            String sku,
            Long productId,
            boolean found,
            BigDecimal price,
            String currency,
            String source,
            BigDecimal standardPrice,
            BigDecimal wholesalePrice,
            BigDecimal retailPrice
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CustomerItem(
            Long customerId,
            String customerCode,
            String customerName,
            String phone,
            boolean customer,
            BigDecimal creditLimit,
            BigDecimal currentDebt,
            BigDecimal availableCredit,
            Integer status
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OrderItemView(
            Integer lineNo,
            String sku,
            String productName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal amount,
            String unit
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OrderView(
            Long erpOrderId,
            String erpOrderNo,
            String externalOrderId,
            String source,
            String thirdPartyOrderNo,
            Integer statusCode,
            String status,
            Long customerId,
            String customerName,
            Long warehouseId,
            BigDecimal billAmount,
            BigDecimal totalQuantity,
            String orderDate,
            String createdAt,
            boolean idempotent,
            List<OrderItemView> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OrderStatus(
            Long erpOrderId,
            String erpOrderNo,
            String externalOrderId,
            String source,
            Integer statusCode,
            String status,
            String updatedAt
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PageData<T>(
            List<T> items,
            int page,
            int size,
            long total
    ) {
    }

    // ═══════════════════════ 订单生命周期 ═══════════════════════

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CancelOrderRequest(String reason) {
    }

    // ═══════════════════════ 售后：退货申请 ═══════════════════════

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateReturnRequest(
            /** 外部 AI 系统的售后单号（幂等键的一部分，必填） */
            String externalReturnId,
            /** 外部系统标识；为空时取当前登录账号用户名 */
            String source,
            /** 原销售订单：erp_order_id 与 external_order_id 二选一 */
            Long erpOrderId,
            String externalOrderId,
            Long customerId,
            Long warehouseId,
            String reason,
            String remark,
            List<ReturnItemRequest> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReturnItemRequest(
            String sku,
            BigDecimal quantity,
            String reason,
            String remark
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReturnItemView(
            Integer lineNo,
            String sku,
            String productName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineAmount,
            String reason
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReturnView(
            Long erpReturnId,
            String returnNo,
            String externalReturnId,
            String source,
            String thirdPartyNo,
            Integer statusCode,
            String status,
            Long customerId,
            String customerName,
            Long warehouseId,
            BigDecimal totalQuantity,
            BigDecimal totalAmount,
            String createdAt,
            boolean idempotent,
            List<ReturnItemView> items
    ) {
    }

    // ═══════════════════════ 售后：换货 ═══════════════════════

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateExchangeRequest(
            String externalExchangeId,
            String source,
            Long erpOrderId,
            String externalOrderId,
            Long customerId,
            Long inWarehouseId,
            Long outWarehouseId,
            String reason,
            String remark,
            /** 换入：客户退回的商品 */
            List<ExchangeItemRequest> inItems,
            /** 换出：发给客户的新商品 */
            List<ExchangeItemRequest> outItems
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ExchangeItemRequest(
            String sku,
            BigDecimal quantity,
            String remark
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ExchangeItemView(
            Integer warehouseType,
            String direction,
            String sku,
            String productName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal amount,
            String remark
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ExchangeView(
            Long erpExchangeId,
            String exchangeNo,
            String externalExchangeId,
            String source,
            String thirdPartyNo,
            Integer statusCode,
            String status,
            Long customerId,
            String customerName,
            Long inWarehouseId,
            Long outWarehouseId,
            BigDecimal totalAmount,
            String createdAt,
            boolean idempotent,
            List<ExchangeItemView> items
    ) {
    }

    // ═══════════════════════ 报价（不落单） ═══════════════════════

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuoteRequest(
            Long customerId,
            String customerPhone,
            String customerCode,
            Long warehouseId,
            List<QuoteItemRequest> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuoteItemRequest(
            String sku,
            BigDecimal quantity
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuoteItemView(
            String sku,
            String productName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal amount
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuoteView(
            Long customerId,
            String customerName,
            BigDecimal productAmount,
            BigDecimal promoDiscount,
            BigDecimal couponAmount,
            BigDecimal discountAmount,
            BigDecimal shippingFee,
            BigDecimal billAmount,
            BigDecimal totalQuantity,
            BigDecimal creditLimit,
            BigDecimal currentDebt,
            BigDecimal availableCredit,
            boolean creditOk,
            String currency,
            List<QuoteItemView> items
    ) {
    }

    // ═══════════════════════ 客户建档 / 人工接管 ═══════════════════════

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateCustomerRequest(
            /** 客户编码：租户内稳定唯一，作为幂等键 */
            String partyCode,
            String partyName,
            String phone,
            String address,
            String remark
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateHandoffRequest(
            String title,
            String content,
            /** complaint / consult / other，默认 complaint */
            String type,
            /** high / normal / low，默认 normal */
            String priority,
            String contactInfo,
            Long orderId
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AiLoginRequest(
            String username,
            String password,
            Long tenantId
    ) {
    }
}
