package cn.aiedge.integration.ai;

import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 集成：采购、配送、财务的只读查询。
 *
 * <p>所有接口只读；采购下单、付款、开票、对账仍由 ERP 人工操作。
 * 权限与页面完全同源，租户由 Sa-Token 会话决定。</p>
 */
@RestController
@RequestMapping("/api/integration/v1")
@RequiredArgsConstructor
public class AiOperationsController {

    private final AiOperationsQueryService service;

    // ═══════════════════════ 采购 ═══════════════════════

    @GetMapping("/purchase/inquiries")
    @SaCheckPermission("purchase:inquiry:list")
    public IntegrationApiResponse purchaseInquiries(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryPurchaseInquiries(keyword, status, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/purchase/inquiries/{id}")
    @SaCheckPermission("purchase:inquiry:detail")
    public IntegrationApiResponse purchaseInquiry(@PathVariable Long id) {
        return IntegrationApiResponse.ok(
                service.getPurchaseInquiry(id), AiRequestContext.requestId());
    }

    @GetMapping("/purchase/quotes")
    @SaCheckPermission("purchase:quote:detail")
    public IntegrationApiResponse purchaseQuotes(@RequestParam(name = "inquiry_id") Long inquiryId) {
        return IntegrationApiResponse.ok(
                service.queryPurchaseQuotes(inquiryId), AiRequestContext.requestId());
    }

    @GetMapping("/purchase/orders")
    @SaCheckPermission("purchase:order:list")
    public IntegrationApiResponse purchaseOrders(
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "order_no", required = false) String orderNo,
            @RequestParam(name = "supplier_name", required = false) String supplierName,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "start_date", required = false) String startDate,
            @RequestParam(name = "end_date", required = false) String endDate,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryPurchaseOrders(status, orderNo, supplierName, keyword, startDate, endDate, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/purchase/orders/{id}")
    @SaCheckPermission("purchase:order:detail")
    public IntegrationApiResponse purchaseOrder(@PathVariable Long id) {
        return IntegrationApiResponse.ok(
                service.getPurchaseOrder(id), AiRequestContext.requestId());
    }

    @GetMapping("/purchase/inbounds")
    @SaCheckPermission("purchase:inbound:list")
    public IntegrationApiResponse purchaseInbounds(
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "supplier_id", required = false) Long supplierId,
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "inbound_no", required = false) String inboundNo,
            @RequestParam(name = "order_no", required = false) String orderNo,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryPurchaseInbounds(keyword, supplierId, status, inboundNo, orderNo, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/purchase/inbounds/{id}")
    @SaCheckPermission("purchase:inbound:detail")
    public IntegrationApiResponse purchaseInbound(@PathVariable Long id) {
        return IntegrationApiResponse.ok(
                service.getPurchaseInbound(id), AiRequestContext.requestId());
    }

    // ═══════════════════════ 配送 ═══════════════════════

    @GetMapping("/delivery/tasks")
    @SaCheckPermission("dms:task:list")
    public IntegrationApiResponse deliveryTasks(
            @RequestParam(name = "task_no", required = false) String taskNo,
            @RequestParam(name = "order_no", required = false) String orderNo,
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "rider_id", required = false) Long riderId,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryDeliveryTasks(taskNo, orderNo, status, riderId, keyword, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/delivery/tasks/{id}")
    @SaCheckPermission("dms:task:detail")
    public IntegrationApiResponse deliveryTask(@PathVariable Long id) {
        return IntegrationApiResponse.ok(
                service.getDeliveryTask(id), AiRequestContext.requestId());
    }

    @GetMapping("/delivery/tasks/{id}/tracking")
    @SaCheckPermission("dms:tracking:detail")
    public IntegrationApiResponse deliveryTracking(
            @PathVariable Long id,
            @RequestParam(name = "max_points", required = false) Integer maxPoints) {
        return IntegrationApiResponse.ok(
                service.getDeliveryTracking(id, maxPoints), AiRequestContext.requestId());
    }

    // ═══════════════════════ 财务 ═══════════════════════

    @GetMapping("/finance/receipts")
    @SaCheckPermission("finance:receipt:list")
    public IntegrationApiResponse receipts(
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "customer_id", required = false) Long customerId,
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "start_date", required = false) String startDate,
            @RequestParam(name = "end_date", required = false) String endDate,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryReceipts(keyword, customerId, status, startDate, endDate, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/finance/payments")
    @SaCheckPermission("finance:payment:list")
    public IntegrationApiResponse payments(
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "supplier_id", required = false) Long supplierId,
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "start_date", required = false) String startDate,
            @RequestParam(name = "end_date", required = false) String endDate,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryPayments(keyword, supplierId, status, startDate, endDate, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/finance/invoices")
    @SaCheckPermission("invoice:view")
    public IntegrationApiResponse invoices(
            @RequestParam(required = false) String direction,
            @RequestParam(name = "invoice_number", required = false) String invoiceNumber,
            @RequestParam(name = "partner_name", required = false) String partnerName,
            @RequestParam(name = "start_date", required = false) String startDate,
            @RequestParam(name = "end_date", required = false) String endDate,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryInvoices(direction, invoiceNumber, partnerName, startDate, endDate, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/finance/reconciliations")
    @SaCheckPermission("finance:reconciliation:view")
    public IntegrationApiResponse reconciliations(
            @RequestParam(required = false) String type,
            @RequestParam(name = "target_id", required = false) Long targetId,
            @RequestParam(required = false) Integer status,
            @RequestParam(name = "start_date", required = false) String startDate,
            @RequestParam(name = "end_date", required = false) String endDate,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryReconciliations(type, targetId, status, startDate, endDate, pageNum, pageSize),
                AiRequestContext.requestId());
    }
}
