package cn.aiedge.integration.ai;

import cn.aiedge.dms.task.dto.DmsTaskDetailDTO;
import cn.aiedge.dms.task.dto.DmsTaskQuery;
import cn.aiedge.dms.task.entity.DmsTask;
import cn.aiedge.dms.task.service.TaskService;
import cn.aiedge.dms.tracking.dto.TrackingVO;
import cn.aiedge.dms.tracking.service.TrackingService;
import cn.aiedge.erp.finance.reconciliation.dto.ReconciliationQueryRequest;
import cn.aiedge.erp.finance.reconciliation.dto.ReconciliationVO;
import cn.aiedge.erp.finance.reconciliation.service.IReconciliationService;
import cn.aiedge.erp.invoice.model.entity.Invoice;
import cn.aiedge.erp.invoice.service.InvoiceService;
import cn.aiedge.erp.payment.entity.Payment;
import cn.aiedge.erp.payment.entity.Receipt;
import cn.aiedge.erp.payment.service.PaymentService;
import cn.aiedge.erp.payment.service.ReceiptService;
import cn.aiedge.erp.purchase.dto.PurchaseOrderDTO;
import cn.aiedge.erp.purchase.dto.PurchaseOrderListDTO;
import cn.aiedge.erp.purchase.entity.PurchaseInquiry;
import cn.aiedge.erp.purchase.entity.PurchaseSupplierQuote;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundQuery;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInbound;
import cn.aiedge.erp.purchase.inbound.service.PurchaseInboundService;
import cn.aiedge.erp.purchase.service.PurchaseInquiryService;
import cn.aiedge.erp.purchase.service.PurchaseOrderService;
import cn.aiedge.erp.purchase.service.PurchaseQuoteService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 集成：采购、配送、财务的只读查询（全部委托既有 Service）。
 *
 * <p>写操作（采购下单、付款、开票、对账）仍由 ERP 人工完成；本类只把“客户问得到”的
 * 状态与台账开放给 AI。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiOperationsQueryService {

    private final PurchaseInquiryService purchaseInquiryService;
    private final PurchaseQuoteService purchaseQuoteService;
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseInboundService purchaseInboundService;
    private final TaskService taskService;
    private final TrackingService trackingService;
    private final ReceiptService receiptService;
    private final PaymentService paymentService;
    private final InvoiceService invoiceService;
    private final IReconciliationService reconciliationService;

    // ═══════════════════════════ 采购：询价 / 报价 / 订单 / 入库 ═══════════════════════════

    public Map<String, Object> queryPurchaseInquiries(String keyword, String status, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        Page<PurchaseInquiry> result = purchaseInquiryService.pageInquiries(safePage, safeSize, keyword, status);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(i -> AiMaps.pick(i, "id", "inquiryNo", "title", "inquiryType", "status",
                        "urgencyLevel", "deadlineDate", "publishDate", "quoteCount", "budget",
                        "relatedOrderId", "createdAt"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> getPurchaseInquiry(Long id) {
        PurchaseInquiry inquiry = purchaseInquiryService.getInquiryById(id);
        if (inquiry == null) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "询价单不存在");
        }
        Map<String, Object> out = AiMaps.pick(inquiry, "id", "inquiryNo", "title", "inquiryType",
                "status", "requirementDesc", "urgencyLevel", "deadlineDate", "publishDate",
                "quoteCount", "budget", "relatedOrderId", "createdAt");
        out.put("items", AiMaps.pickList(inquiry.getItems(), "id", "lineNo", "productId",
                "productCode", "productName", "unit", "quantity", "remark"));
        return out;
    }

    public List<Map<String, Object>> queryPurchaseQuotes(Long inquiryId) {
        List<PurchaseSupplierQuote> quotes = purchaseQuoteService.getQuotesByInquiry(inquiryId);
        return quotes.stream()
                .map(q -> AiMaps.pick(q, "id", "quoteNo", "inquiryId", "supplierId", "supplierCode",
                        "supplierName", "contactPerson", "quoteStatus", "quoteDate", "validUntil",
                        "totalAmount", "taxAmount", "paymentTerms", "deliveryTerms", "totalScore",
                        "isRecommended"))
                .toList();
    }

    public Map<String, Object> queryPurchaseOrders(Integer status, String orderNo, String supplierName,
                                                   String keyword, String startDate, String endDate,
                                                   int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        Page<PurchaseOrderListDTO> result = purchaseOrderService.pageOrders(
                safePage, safeSize, status, orderNo, supplierName, keyword, startDate, endDate);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(o -> AiMaps.pick(o, "id", "orderNo", "orderDate", "status", "supplierName",
                        "supplierCode", "warehouseName", "billAmount", "settledAmount",
                        "totalQuantity", "receivedQuantity", "unreceiveQuantity",
                        "expectedReceiveTime", "remark"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> getPurchaseOrder(Long id) {
        PurchaseOrderDTO dto = purchaseOrderService.getOrderDetail(id);
        if (dto == null || dto.getOrder() == null) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "采购订单不存在");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order", AiMaps.pick(dto.getOrder(), "id", "orderNo", "orderDate", "status",
                "supplierId", "warehouseId", "productAmount", "billAmount", "settledAmount",
                "totalQuantity", "expectedReceiveTime", "purchaseType", "sourceBillNo", "remark"));
        out.put("items", AiMaps.pickList(dto.getItems(), "lineNo", "productId", "productCode",
                "productName", "unit", "quantity", "unitPrice", "amount"));
        return out;
    }

    public Map<String, Object> queryPurchaseInbounds(String keyword, Long supplierId, Integer status,
                                                     String inboundNo, String orderNo,
                                                     int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        PurchaseInboundQuery query = new PurchaseInboundQuery();
        query.setPageNum(safePage);
        query.setPageSize(safeSize);
        query.setKeyword(keyword);
        query.setSupplierId(supplierId);
        query.setStatus(status);
        query.setInboundNo(inboundNo);
        query.setOrderNo(orderNo);

        Page<PurchaseInbound> result = purchaseInboundService.pageList(query);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(i -> AiMaps.pick(i, "id", "inboundNo", "orderId", "orderNo", "supplierId",
                        "supplierName", "inboundDate", "status", "totalQuantity", "totalAmount",
                        "warehouseId", "warehouseName", "expectedArrivalTime", "actualArrivalTime",
                        "logisticsCompany", "trackingNumber", "remark"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> getPurchaseInbound(Long id) {
        PurchaseInbound inbound = purchaseInboundService.getById(id);
        if (inbound == null) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "采购入库单不存在");
        }
        Map<String, Object> out = AiMaps.pick(inbound, "id", "inboundNo", "orderId", "orderNo",
                "supplierId", "supplierName", "inboundDate", "status", "totalQuantity", "totalAmount",
                "warehouseId", "warehouseName", "expectedArrivalTime", "actualArrivalTime",
                "logisticsCompany", "trackingNumber", "remark");
        out.put("items", AiMaps.pickList(purchaseInboundService.getItems(id), "lineNo", "productId",
                "productCode", "productName", "unit", "orderQuantity", "inboundQuantity", "unitPrice"));
        return out;
    }

    // ═══════════════════════════ 配送 ═══════════════════════════

    public Map<String, Object> queryDeliveryTasks(String taskNo, String orderNo, Integer status,
                                                  Long riderId, String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        DmsTaskQuery query = new DmsTaskQuery();
        query.setTaskNo(taskNo);
        query.setOrderNo(orderNo);
        query.setStatusList(status == null ? null : List.of(status));
        query.setRiderId(riderId);
        query.setKeyword(keyword);

        Page<DmsTask> result = taskService.pageQuery(query, safePage, safeSize);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(t -> AiMaps.pick(t, "id", "taskNo", "orderNo", "sourceBillNo", "status",
                        "customerId", "customerName", "customerPhone", "customerAddress",
                        "riderId", "riderName", "deliveryDate", "totalQuantity", "goodsAmount",
                        "collectOnDelivery", "priority", "remark"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> getDeliveryTask(Long id) {
        DmsTaskDetailDTO detail = taskService.getDetail(id);
        if (detail == null) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "配送任务不存在");
        }
        return AiMaps.pick(detail, "id", "taskNo", "orderNo", "sourceBillNo", "status",
                "customerId", "customerName", "customerPhone", "customerAddress", "riderId",
                "riderName", "vehicleName", "deliveryDate", "deadlineTime", "totalQuantity",
                "goodsAmount", "collectOnDelivery", "pickupTime", "deliveryTime", "completedTime", "remark");
    }

    public List<Map<String, Object>> getDeliveryTracking(Long taskId, Integer maxPoints) {
        List<TrackingVO> list = trackingService.trackByTaskVO(taskId, maxPoints);
        return AiMaps.pickList(list, "id", "taskId", "taskNo", "riderId", "riderName",
                "customerName", "lat", "lng", "speed", "directionText", "accuracy", "address", "reportTime");
    }

    // ═══════════════════════════ 财务：收款 / 付款 / 发票 / 对账 ═══════════════════════════

    public Map<String, Object> queryReceipts(String keyword, Long customerId, Integer status,
                                             String startDate, String endDate, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        Page<Receipt> result = receiptService.pageList(
                keyword, customerId, null, status, null, startDate, endDate,
                null, null, null, null, null, null, safePage, safeSize);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(r -> AiMaps.pick(r, "id", "receiptNo", "customerId", "customerName",
                        "orderId", "orderNo", "receiptDate", "status", "receiptAmount",
                        "verifiedAmount", "pendingAmount", "paymentMethod"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> queryPayments(String keyword, Long supplierId, Integer status,
                                             String startDate, String endDate, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        Page<Payment> result = paymentService.pageList(
                keyword, supplierId, null, status, null, startDate, endDate,
                null, null, null, null, null, null, null, null, null, null, null, null,
                safePage, safeSize);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(p -> AiMaps.pick(p, "id", "paymentNo", "supplierId", "supplierName",
                        "orderId", "orderNo", "paymentDate", "status", "paymentAmount",
                        "verifiedAmount", "pendingAmount", "paymentMethod"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public Map<String, Object> queryInvoices(String direction, String invoiceNumber, String partnerName,
                                             String startDate, String endDate, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        LocalDate start = parseDate(startDate, "start_date");
        LocalDate end = parseDate(endDate, "end_date");
        // InvoiceService 内部已按会话租户过滤（tenant_id 为 VARCHAR）
        org.springframework.data.domain.Page<Invoice> result = invoiceService.getInvoicesByDirection(
                direction, invoiceNumber, partnerName, null, start, end,
                PageRequest.of(safePage - 1, safeSize));
        List<Map<String, Object>> items = result.getContent().stream()
                .map(inv -> AiMaps.pick(inv, "invoiceNumber", "invoiceType", "invoiceStatus",
                        "paymentStatus", "invoiceDate", "dueDate", "customerId", "customerName",
                        "supplierId", "supplierName", "totalAmount", "paidAmount", "unpaidAmount",
                        "overdueDays"))
                .toList();
        return page(items, safePage, safeSize, result.getTotalElements());
    }

    public Map<String, Object> queryReconciliations(String type, Long targetId, Integer status,
                                                    String startDate, String endDate,
                                                    int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        ReconciliationQueryRequest query = new ReconciliationQueryRequest();
        query.setReconciliationType(type);
        query.setTargetId(targetId);
        query.setStatus(status);
        query.setStartDateStart(parseDate(startDate, "start_date"));
        query.setEndDateEnd(parseDate(endDate, "end_date"));
        query.setPageNum(safePage);
        query.setPageSize(safeSize);

        Page<ReconciliationVO> result = reconciliationService.pageReconciliations(query);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(r -> AiMaps.pick(r, "id", "reconciliationNo", "reconciliationType",
                        "targetId", "targetName", "startDate", "endDate", "systemBalance",
                        "actualBalance", "difference", "status", "differenceReason",
                        "handlerName", "createTime"))
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    // ═══════════════════════════ 内部方法 ═══════════════════════════

    private Map<String, Object> page(List<Map<String, Object>> items, int page, int size, long total) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        return out;
    }

    private LocalDate parseDate(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (Exception e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    field + " 需为 yyyy-MM-dd 格式");
        }
    }
}
