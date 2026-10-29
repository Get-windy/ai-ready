package cn.aiedge.integration.ai;

import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 集成：主数据与人工接管。
 *
 * <p>客户建档使用 {@code party_code} 作为幂等键；供应商/物流/仓库为只读；
 * 人工接管创建的是 ERP 反馈工单（投诉/咨询），由人工处理，AI 不负责审批/关闭。</p>
 */
@RestController
@RequestMapping("/api/integration/v1")
@RequiredArgsConstructor
public class AiMasterDataController {

    private final AiMasterDataService service;

    /** 客户建档；相同 party_code 重复提交返回已有客户。 */
    @PostMapping("/partners/customers")
    @SaCheckPermission("md:customer:create")
    public IntegrationApiResponse createCustomer(@RequestBody AiDtos.CreateCustomerRequest request) {
        return IntegrationApiResponse.ok(service.createCustomer(request), AiRequestContext.requestId());
    }

    @GetMapping("/partners/suppliers")
    @SaCheckPermission("supplier:list")
    public IntegrationApiResponse suppliers(
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "supplier_code", required = false) String supplierCode,
            @RequestParam(name = "supplier_name", required = false) String supplierName,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.querySuppliers(keyword, supplierCode, supplierName, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/partners/logistics")
    @SaCheckPermission("party:view")
    public IntegrationApiResponse logistics(
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryLogistics(keyword, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/warehouses")
    @SaCheckPermission("wms:warehouse:view")
    public IntegrationApiResponse warehouses() {
        return IntegrationApiResponse.ok(service.listWarehouses(), AiRequestContext.requestId());
    }

    /** 人工接管/投诉：创建 ERP 反馈工单。 */
    @PostMapping("/handoffs")
    public IntegrationApiResponse createHandoff(@RequestBody AiDtos.CreateHandoffRequest request) {
        return IntegrationApiResponse.ok(service.createHandoff(request), AiRequestContext.requestId());
    }

    @GetMapping("/handoffs")
    @SaCheckPermission("system:feedback:list")
    public IntegrationApiResponse handoffs(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return IntegrationApiResponse.ok(
                service.queryHandoffs(status, type, pageNum, pageSize),
                AiRequestContext.requestId());
    }

    @GetMapping("/handoffs/{handoffId}")
    @SaCheckPermission("system:feedback:detail")
    public IntegrationApiResponse handoff(@PathVariable String handoffId) {
        return IntegrationApiResponse.ok(service.getHandoff(handoffId), AiRequestContext.requestId());
    }
}
