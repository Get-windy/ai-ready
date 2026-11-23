package cn.aiedge.erp.purchase.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInbound;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInboundItem;
import cn.aiedge.erp.purchase.inbound.mapper.PurchaseInboundItemMapper;
import cn.aiedge.erp.purchase.inbound.mapper.PurchaseInboundMapper;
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
 * 采购入库单打印数据装配器（pageCode = purchase-inbound）。
 *
 * 金额口径按库里实测选：{@code totalAmount}（{@code total_amount}）有值，
 * {@code taxAmount} 全为 0 —— 所以模板的「金额合计」用 {@code totalAmount}，
 * 含税金额单独给 {@code totalAmountWithTax}，不要在模板里指望 taxAmount。
 *
 * 明细的入库数量是 {@code inboundQuantity}（表列 {@code inbound_quantity}），
 * 与订单数量的差额留在 {@code orderQuantity}，两个都给，模板按需选。
 */
@Component
@RequiredArgsConstructor
public class PurchaseInboundPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="purchase-inbound">} 一致 */
    public static final String PAGE_CODE = "purchase-inbound";

    private final PurchaseInboundMapper inboundMapper;
    private final PurchaseInboundItemMapper itemMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        PurchaseInbound doc = inboundMapper.selectById(documentId);
        if (doc == null) {
            return null;
        }
        // 单据归属 + 草稿打印校验：他人单据需 print:others，草稿单需 print:draft；不通过抛 403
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
    private Map<String, Object> assemble(PurchaseInbound doc) {
        Long documentId = doc.getId();
        List<PurchaseInboundItem> items = itemMapper.selectByInboundId(documentId);
        if (items == null) {
            items = List.of();
        }

        Map<String, Object> data = new LinkedHashMap<>();
        // ── 单据头 ──
        data.put("inboundNo", doc.getInboundNo());
        data.put("inboundDate", doc.getInboundDate());
        // 打印用中文，不把枚举码直接打在单据上（同步来的历史单据 inbound_type=0，
        // 打出来就是「入库类型 0」）。0/1 都是采购入库：0 是历史缺省，1 是本地默认。
        data.put("inboundType", inboundTypeText(doc.getInboundType()));
        data.put("status", doc.getStatus());
        data.put("settleStatus", doc.getSettleStatus());
        data.put("summary", doc.getSummary());
        data.put("orderNo", doc.getOrderNo());
        data.put("contractNo", doc.getContractNo());
        data.put("createByName", doc.getCreateByName());
        data.put("createTime", doc.getCreateTime());
        // 归属人字段与实体一致（createBy），供模板与后续权限判定使用
        data.put("createBy", doc.getCreateBy());
        data.put("posterName", doc.getPosterName());
        data.put("postTime", doc.getPostTime());
        data.put("approvedByName", doc.getApprovedByName());
        data.put("approvedTime", doc.getApprovedTime());
        data.put("approvedNote", doc.getApprovedNote());
        data.put("printCount", doc.getPrintCount());
        // 供应商
        data.put("supplierName", doc.getSupplierName());
        // 仓库 / 经手
        data.put("warehouseName", doc.getWarehouseName());
        data.put("purchaserName", doc.getPurchaserName());
        data.put("departmentName", doc.getDepartmentName());
        // 物流与到货
        data.put("trackingNumber", doc.getTrackingNumber());
        data.put("logisticsCompany", doc.getLogisticsCompany());
        data.put("expectedArrivalTime", doc.getExpectedArrivalTime());
        data.put("actualArrivalTime", doc.getActualArrivalTime());
        // 收货 / 质检 / 完成节点
        data.put("receivedTime", doc.getReceivedTime());
        data.put("qualityCheckedTime", doc.getQualityCheckedTime());
        data.put("qualityCheckResult", doc.getQualityCheckResult());
        data.put("warehouseConfirmedTime", doc.getWarehouseConfirmedTime());
        data.put("completedTime", doc.getCompletedTime());
        // 金额
        // 数量合计以明细为准：历史数据里表头数量与明细不一致时，打印件必须自洽
        data.put("totalQuantity", items.isEmpty()
                ? doc.getTotalQuantity() : sum(items, PurchaseInboundItem::getInboundQuantity));
        data.put("totalAmount", doc.getTotalAmount());
        data.put("taxAmount", doc.getTaxAmount());
        data.put("totalAmountWithTax", doc.getTotalAmountWithTax());
        data.put("discountAmount", doc.getDiscountAmount());
        data.put("settledAmount", doc.getSettledAmount());
        data.put("fee", doc.getFee());
        data.put("weight", doc.getWeight());
        data.put("volume", doc.getVolume());
        // 备注
        data.put("remark", doc.getRemark());
        data.put("internalNote", doc.getInternalNote());

        // ── 明细 ──
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        int fallbackLineNo = 1;
        for (PurchaseInboundItem item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("lineNo", item.getLineNo() != null ? item.getLineNo() : fallbackLineNo);
            row.put("productCode", item.getProductCode());
            row.put("productName", item.getProductName());
            row.put("productSpec", item.getProductSpec());
            row.put("productUnit", item.getProductUnit());
            row.put("orderQuantity", item.getOrderQuantity());
            row.put("inboundQuantity", item.getInboundQuantity());
            row.put("pendingQuantity", item.getPendingQuantity());
            row.put("unitPrice", item.getUnitPrice());
            row.put("lineAmount", item.getLineAmount());
            row.put("taxRate", item.getTaxRate());
            row.put("taxAmount", item.getTaxAmount());
            row.put("lineTotal", item.getLineTotal());
            row.put("batchNo", item.getBatchNo());
            row.put("productionDate", item.getProductionDate());
            row.put("validityDate", item.getValidityDate());
            row.put("warehouseLocationCode", item.getWarehouseLocationCode());
            row.put("qualityStatus", item.getQualityStatus());
            row.put("qualityNote", item.getQualityNote());
            row.put("remark", item.getRemark());
            rows.add(row);
            fallbackLineNo++;
        }
        data.put("items", rows);

        // ── 跨行汇总 ──
        data.put("totalLineAmount", sum(items, PurchaseInboundItem::getLineAmount));
        data.put("totalInboundQuantity", sum(items, PurchaseInboundItem::getInboundQuantity));
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        PurchaseInbound doc = inboundMapper.selectById(documentId);
        return doc != null ? doc.getInboundNo() : null;
    }

    /**
     * 给模板设计器采样字段结构：取一条真实采购入库单，复用 {@link #assemble(PurchaseInbound)} 的装配逻辑。
     *
     * <p>不另写字段拼装，字段名/类型直接来自真实打印数据包，设计器字段与实际打印一致。
     * <b>刻意不走 {@link #load(Long)}</b>：样例单据可能属于他人，归属校验不应拦住字段清单。
     * 只取字段名与类型，值不下发。空库或采样失败返回 null（上层显示「暂无字段清单」）。</p>
     */
    @Override
    public Map<String, Object> sample() {
        try {
            List<PurchaseInbound> docs = inboundMapper.selectList(
                    new QueryWrapper<PurchaseInbound>().last("limit 1"));
            if (docs == null || docs.isEmpty()) {
                return null;
            }
            return assemble(docs.get(0));
        } catch (Exception e) {
            return null;
        }
    }

    /** 入库类型码 → 打印文案（与前端下拉口径一致）。 */
    private String inboundTypeText(Integer type) {
        if (type == null) {
            return "采购入库";
        }
        return switch (type) {
            case 1 -> "采购入库";
            case 2 -> "退货入库";
            case 3 -> "调拨入库";
            case 4 -> "其他入库";
            default -> "采购入库";
        };
    }

    private BigDecimal sum(List<PurchaseInboundItem> items,
                           Function<PurchaseInboundItem, BigDecimal> getter) {
        BigDecimal total = BigDecimal.ZERO;
        for (PurchaseInboundItem item : items) {
            BigDecimal value = getter.apply(item);
            if (Objects.nonNull(value)) {
                total = total.add(value);
            }
        }
        return total;
    }
}
