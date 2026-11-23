package cn.aiedge.erp.sale.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.entity.SaleOutboundItem;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundItemMapper;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * 销售出库单打印数据装配器（pageCode = sale-outbound）。
 *
 * <p>单据头上的客户/仓库/经手人/部门都是**快照列**（实体上就有名称），不需要回表取名。</p>
 *
 * <p>⚠️ 明细的「出库数量」要用 {@code outboundQuantity}（落库列 {@code outbound_quantity}），
 * <b>不是</b> {@code quantity} —— 后者在 {@link SaleOutboundItem} 上是
 * {@code @TableField(exist = false)} 的临时别名（表里根本没有这一列），
 * 直接查库时它是 null，打出来就是空数量。</p>
 * <p>明细金额字段同样是实体的原名 {@code lineAmount}（不是 amount）。</p>
 */
@Component
@RequiredArgsConstructor
public class SaleOutboundPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="sale-outbound">}、sys_print_template.page_code 一致 */
    public static final String PAGE_CODE = "sale-outbound";

    private final SaleOutboundMapper outboundMapper;
    private final SaleOutboundItemMapper itemMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        SaleOutbound doc = outboundMapper.selectById(documentId);
        if (doc == null) {
            return null;
        }
        // 单据归属 + 草稿打印校验：取到单头后、查明细前拦截，避免读出他人单据
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, doc.getCreateBy(),
                PrintDocumentOwnership.isDraftStatus(doc.getStatus()));
        return assemble(doc);
    }

    /**
     * 组装打印数据包（不做归属校验）。
     *
     * <p>采样单独走这里：设计器字段清单只取字段结构，样例单据可能属于他人，
     * 不能因为「没有打印他人单据权限」就让整个字段清单 403。</p>
     */
    private Map<String, Object> assemble(SaleOutbound doc) {
        List<SaleOutboundItem> items = itemMapper.selectByOutboundId(doc.getId());
        if (items == null) {
            items = List.of();
        }

        Map<String, Object> data = new LinkedHashMap<>();
        // ── 单据头 ──
        data.put("outboundNo", doc.getOutboundNo());
        data.put("outboundDate", doc.getOutboundDate());
        data.put("orderNo", doc.getOrderNo());
        data.put("status", doc.getStatus());
        // 归属人（实体 createBy），供打印链路后续做归属判定
        data.put("createBy", doc.getCreateBy());
        data.put("outboundType", doc.getOutboundType());
        data.put("generationMethod", doc.getGenerationMethod());
        data.put("summary", doc.getSummary());
        data.put("creatorName", doc.getCreatorName());
        data.put("auditorName", doc.getAuditorName());
        data.put("bookkeeperName", doc.getBookkeeperName());
        data.put("bookkeepingTime", doc.getBookkeepingTime());
        data.put("printCount", doc.getPrintCount());
        // 客户与开票
        data.put("customerCode", doc.getCustomerCode());
        data.put("customerName", doc.getCustomerName());
        data.put("customerLevel", doc.getCustomerLevel());
        data.put("contactName", doc.getContactName());
        data.put("customerRemark", doc.getCustomerRemark());
        data.put("bankName", doc.getBankName());
        data.put("bankAccount", doc.getBankAccount());
        data.put("taxNo", doc.getTaxNo());
        // 仓库 / 经手
        data.put("warehouseName", doc.getWarehouseName());
        data.put("salesPersonName", doc.getSalesPersonName());
        data.put("departmentName", doc.getDepartmentName());
        data.put("location", doc.getLocation());
        data.put("region", doc.getRegion());
        // 收货
        data.put("receiverName", doc.getReceiverName());
        data.put("receiverPhone", doc.getReceiverPhone());
        data.put("shippingAddress", doc.getShippingAddress());
        // 配送
        data.put("deliveryMethod", doc.getDeliveryMethod());
        data.put("logisticsCompany", doc.getLogisticsCompany());
        data.put("logisticsBranch", doc.getLogisticsBranch());
        data.put("trackingNumber", doc.getTrackingNumber());
        data.put("waybillNo", doc.getWaybillNo());
        data.put("deliveryOrderNo", doc.getDeliveryOrderNo());
        data.put("deliveryDriver", doc.getDeliveryDriver());
        data.put("freightPayer", doc.getFreightPayer());
        data.put("freight", doc.getFreight());
        data.put("codAmount", doc.getCodAmount());
        // 金额
        // 数量合计以明细为准：保证打印件与明细行自洽（历史数据表头可能陈旧）
        data.put("totalQuantity", items.isEmpty()
                ? doc.getTotalQuantity() : sum(items, SaleOutboundItem::getOutboundQuantity));
        data.put("totalAmount", doc.getTotalAmount());
        data.put("promoDiscount", doc.getPromoDiscount());
        data.put("couponAmount", doc.getCouponAmount());
        data.put("directDiscount", doc.getDirectDiscount());
        data.put("otherFee", doc.getOtherFee());
        data.put("roundingAmount", doc.getRoundingAmount());
        data.put("settledAmount", doc.getSettledAmount());
        data.put("settlementMethod", doc.getSettlementMethod());
        data.put("settlementStatus", doc.getSettlementStatus());
        // 欠款与信用
        data.put("prevArrears", doc.getPrevArrears());
        data.put("currentArrears", doc.getCurrentArrears());
        data.put("arrearsBalance", doc.getArrearsBalance());
        data.put("creditLimit", doc.getCreditLimit());
        data.put("availableCredit", doc.getAvailableCredit());
        // 其他
        data.put("totalWeight", doc.getTotalWeight());
        data.put("totalVolume", doc.getTotalVolume());
        data.put("returnQuantity", doc.getReturnQuantity());
        data.put("returnAmount", doc.getReturnAmount());
        data.put("boxCount", doc.getBoxCount());
        data.put("expectedShipTime", doc.getExpectedShipTime());
        data.put("actualShipTime", doc.getActualShipTime());
        data.put("remark", doc.getRemark());
        data.put("internalNote", doc.getInternalNote());
        data.put("buyerRemark", doc.getBuyerRemark());

        // ── 明细（行号为空时按顺序补）──
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        int fallbackLineNo = 1;
        for (SaleOutboundItem item : items) {
            Map<String, Object> row = itemRow(item);
            if (row.get("lineNo") == null) {
                row.put("lineNo", fallbackLineNo);
            }
            fallbackLineNo++;
            rows.add(row);
        }
        data.put("items", rows);

        // ── 跨行汇总 ──
        data.put("totalLineAmount", sum(items, SaleOutboundItem::getLineAmount));
        data.put("totalOutboundQuantity", sum(items, SaleOutboundItem::getOutboundQuantity));
        return data;
    }

    /**
     * 给模板设计器采样字段结构：取一条真实出库单，复用 {@link #assemble(SaleOutbound)} 的装配逻辑。
     *
     * <p>不另写字段拼装，字段名/类型直接来自真实打印数据包，
     * 设计器下拉才能和实际打印（含 productUnit / outboundQuantity 这些易混字段）完全一致。
     * 只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<SaleOutbound> docs;
        try {
            docs = outboundMapper.selectList(new QueryWrapper<SaleOutbound>().last("limit 1"));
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
        SaleOutbound doc = outboundMapper.selectById(documentId);
        return doc != null ? doc.getOutboundNo() : null;
    }

    private Map<String, Object> itemRow(SaleOutboundItem item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("lineNo", item.getLineNo());
        row.put("productCode", item.getProductCode());
        row.put("productName", item.getProductName());
        row.put("specification", item.getSpecification());
        row.put("model", item.getModel());
        row.put("brand", item.getBrand());
        row.put("origin", item.getOrigin());
        // 单位在这张实体上叫 productUnit（表列 product_unit）
        row.put("productUnit", item.getProductUnit());
        row.put("location", item.getLocation());
        row.put("orderNo", item.getOrderNo());
        row.put("orderQuantity", item.getOrderQuantity());
        // 出库数量：必须用 outboundQuantity（quantity 是 exist=false 的临时别名）
        row.put("outboundQuantity", item.getOutboundQuantity());
        row.put("unitPrice", item.getUnitPrice());
        row.put("lineAmount", item.getLineAmount());
        row.put("discountRate", item.getDiscountRate());
        row.put("discountedAmount", item.getDiscountedAmount());
        row.put("taxRate", item.getTaxRate());
        row.put("batchNo", item.getBatchNo());
        row.put("shelfLife", item.getShelfLife());
        row.put("productionDate", item.getProductionDate());
        row.put("expiryDate", item.getExpiryDate());
        row.put("remark", item.getRemark());
        return row;
    }

    private BigDecimal sum(List<SaleOutboundItem> items,
                           Function<SaleOutboundItem, BigDecimal> getter) {
        BigDecimal total = BigDecimal.ZERO;
        for (SaleOutboundItem item : items) {
            BigDecimal value = getter.apply(item);
            if (Objects.nonNull(value)) {
                total = total.add(value);
            }
        }
        return total;
    }
}
