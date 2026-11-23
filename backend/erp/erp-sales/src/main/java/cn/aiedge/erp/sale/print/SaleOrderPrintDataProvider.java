package cn.aiedge.erp.sale.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 销售订单打印数据装配器（pageCode = sale）。
 *
 * 把 SaleOrder + SaleOrderItem 组装成标准打印数据包，字段名**就是实体的属性名**，
 * 这样模板里的 {@code field} 能一眼对回实体/数据库列，排查时不用再翻译一层。
 *
 * 明细行的金额字段用实体原名 {@code amount}（不是 ql361 那套 {@code totalmoney}）。
 */
@Component
@RequiredArgsConstructor
public class SaleOrderPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="sale">}、sys_print_template.page_code 三处一致 */
    public static final String PAGE_CODE = "sale";

    private final SaleOrderMapper orderMapper;
    private final SaleOrderItemMapper itemMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        SaleOrder order = orderMapper.selectById(documentId);
        if (order == null) {
            return null;
        }
        // 单据归属 + 草稿打印校验：取到单头后、查明细前拦截，避免读出他人单据
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, order.getCreateBy(),
                PrintDocumentOwnership.isDraftStatus(order.getStatus()));
        return assemble(order);
    }

    /**
     * 组装打印数据包（不做归属校验）。
     *
     * <p>采样单独走这里：设计器字段清单只取字段结构，样例单据可能属于他人，
     * 不能因为「没有打印他人单据权限」就让整个字段清单 403。</p>
     */
    private Map<String, Object> assemble(SaleOrder order) {
        List<SaleOrderItem> items = itemMapper.selectByOrderId(order.getId());
        if (items == null) {
            items = List.of();
        }

        Map<String, Object> data = new LinkedHashMap<>();
        // ── 单据头 ──
        data.put("orderNo", order.getOrderNo());
        data.put("orderDate", order.getOrderDate());
        data.put("status", order.getStatus());
        // 归属人（实体 createBy），供打印链路后续做归属判定
        data.put("createBy", order.getCreateBy());
        data.put("saleType", order.getSaleType());
        data.put("customerCode", order.getCustomerCode());
        data.put("customerName", order.getCustomerName());
        data.put("customerLevel", order.getCustomerLevel());
        data.put("customerRemark", order.getCustomerRemark());
        data.put("warehouseName", order.getWarehouseName());
        data.put("salesmanName", order.getSalesmanName());
        data.put("deptName", order.getDeptName());
        data.put("promoterName", order.getPromoterName());
        // 收货
        data.put("receiverName", order.getReceiverName());
        data.put("receiverPhone", order.getReceiverPhone());
        data.put("contactName", order.getContactName());
        data.put("contactPhone", order.getContactPhone());
        data.put("shippingAddress", order.getShippingAddress());
        data.put("pickupAddress", order.getPickupAddress());
        // 配送
        data.put("deliveryMethod", order.getDeliveryMethod());
        data.put("deliveryRoute", order.getDeliveryRoute());
        data.put("settlementMethod", order.getSettlementMethod());
        data.put("logisticsCompany", order.getLogisticsCompany());
        data.put("waybillNo", order.getWaybillNo());
        data.put("driverName", order.getDriverName());
        data.put("deliveryVehicle", order.getDeliveryVehicle());
        data.put("freightPayer", order.getFreightPayer());
        data.put("shippingFee", order.getShippingFee());
        data.put("codAmount", order.getCodAmount());
        // 金额与结算
        data.put("productAmount", order.getProductAmount());
        data.put("discountAmount", order.getDiscountAmount());
        data.put("billAmount", order.getBillAmount());
        data.put("settledAmount", order.getSettledAmount());
        data.put("receivedAmount", order.getReceivedAmount());
        data.put("promoDiscount", order.getPromoDiscount());
        data.put("couponAmount", order.getCouponAmount());
        // 往来余额与信用（默认模板的「此前欠款/本单金额」区要用）
        data.put("prevDebt", order.getPrevDebt());
        data.put("creditLimit", order.getCreditLimit());
        data.put("availableCredit", order.getAvailableCredit());
        // 签字栏：经手人/负责人/审核人/配送人
        data.put("creatorName", order.getCreatorName());
        data.put("submitterName", order.getSubmitterName());
        data.put("auditorName", order.getAuditorName());
        // 开票与备注
        data.put("bankName", order.getBankName());
        data.put("bankAccount", order.getBankAccount());
        data.put("taxNo", order.getTaxNo());
        data.put("remark", order.getRemark());
        data.put("buyerRemark", order.getBuyerRemark());
        data.put("orderRemark", order.getOrderRemark());
        data.put("footerExtText1", order.getFooterExtText1());
        data.put("footerExtText2", order.getFooterExtText2());
        data.put("summary", order.getSummary());
        data.put("expectedShipTime", order.getExpectedShipTime());

        // ── 明细 ──
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        for (SaleOrderItem item : items) {
            rows.add(itemRow(item));
        }
        data.put("items", rows);

        // ── 跨行汇总 ──
        // 数量合计必须与「明细里实际打印出来的行」一致：历史导入/同步数据里
        // erp_sale_order.total_quantity 曾出现写成品类数（2）而明细合计是 150 的情况，
        // 直接信任表头会打出「明细 150、合计 2」的自相矛盾单据。
        // 有明细时以明细为准，没有明细才回退表头。
        data.put("totalQuantity", items.isEmpty()
                ? (order.getTotalQuantity() != null ? order.getTotalQuantity() : BigDecimal.ZERO)
                : sum(items, SaleOrderItem::getQuantity));
        data.put("totalAmount", sum(items, SaleOrderItem::getAmount));
        data.put("totalAmountWithTax", sum(items, SaleOrderItem::getAmountWithTax));
        data.put("totalTaxAmount", sum(items, SaleOrderItem::getTaxAmount));
        data.put("totalLineDiscount", sum(items, SaleOrderItem::getDiscountAmount));
        return data;
    }

    /**
     * 给模板设计器采样字段结构：取一条真实单据，复用 {@link #assemble(SaleOrder)} 的装配逻辑。
     *
     * <p>刻意不另写一套字段拼装，字段名/类型直接来自真实打印数据包，
     * 设计器下拉里的字段才能和实际打印一一对上。只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<SaleOrder> docs;
        try {
            docs = orderMapper.selectList(new QueryWrapper<SaleOrder>().last("limit 1"));
        } catch (Exception e) {
            return null;
        }
        if (docs.isEmpty()) {
            return null;
        }
        return assemble(docs.get(0));
    }

    @Override
    public String documentNo(Long documentId) {
        SaleOrder order = orderMapper.selectById(documentId);
        return order != null ? order.getOrderNo() : null;
    }

    private Map<String, Object> itemRow(SaleOrderItem item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("lineNo", item.getLineNo());
        row.put("productCode", item.getProductCode());
        row.put("itemCode", item.getItemCode());
        row.put("barcode", item.getBarcode());
        row.put("productName", item.getProductName());
        row.put("specification", item.getSpecification());
        row.put("model", item.getModel());
        row.put("brand", item.getBrand());
        row.put("origin", item.getOrigin());
        row.put("unit", item.getUnit());
        row.put("quantity", item.getQuantity());
        row.put("unitPrice", item.getUnitPrice());
        row.put("amount", item.getAmount());
        row.put("discountPercent", item.getDiscountPercent());
        row.put("discountAmount", item.getDiscountAmount());
        row.put("taxRate", item.getTaxRate());
        row.put("taxAmount", item.getTaxAmount());
        row.put("amountWithTax", item.getAmountWithTax());
        row.put("batchCode", item.getBatchCode());
        row.put("batchNumber", item.getBatchNumber());
        row.put("productionDate", item.getProductionDate());
        row.put("expiryDate", item.getExpiryDate());
        row.put("shelfLife", item.getShelfLife());
        // 赠品标记：模板列直接打 giftLabel，免得出 true/false 这种机器值
        row.put("gift", item.getGift());
        row.put("giftLabel", Boolean.TRUE.equals(item.getGift()) ? "赠品" : "");
        row.put("shippedQuantity", item.getShippedQuantity());
        row.put("remark", item.getRemark());
        return row;
    }

    private BigDecimal sum(List<SaleOrderItem> items,
                           java.util.function.Function<SaleOrderItem, BigDecimal> getter) {
        BigDecimal total = BigDecimal.ZERO;
        for (SaleOrderItem item : items) {
            BigDecimal value = getter.apply(item);
            if (Objects.nonNull(value)) {
                total = total.add(value);
            }
        }
        return total;
    }
}
