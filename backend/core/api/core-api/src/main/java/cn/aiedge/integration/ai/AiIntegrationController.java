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

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 AI 系统调用 ERP 的**统一集成接口** v1。
 *
 * <p><b>定位</b>：不是某一个客户/某一个 AI 产品的专用接口。任何 AI 系统（AI 客服、
 * 智能销售、RPA 等）只要拿到一个本系统的普通登录账号，就能像普通用户一样调用。</p>
 *
 * <p><b>接入方式（复用现有用户体系，不引入第二套凭据）</b>：</p>
 * <ol>
 *   <li>租户管理员为 AI 建一个普通账号（{@code sys_user}），并配置角色/权限；</li>
 *   <li>AI 调 {@code POST /api/user/login}（无需图形验证码，需 username / password / tenant_id）
 *       拿到 Sa-Token；</li>
 *   <li>之后携带 {@code Authorization: Bearer <token>} 调用本组接口，或任何它有权访问的既有接口。</li>
 * </ol>
 *
 * <p><b>权限与租户</b>：本组端点用 {@code @SaCheckPermission} 复用既有权限码
 * （商品/库存/客户/销售订单），租户由 Sa-Token 会话决定；租户管理员给该账号配了什么权限，
 * AI 就能做什么，权限之外一律 403。本组接口不解析 {@code X-Tenant-Id}。</p>
 *
 * <p><b>一期范围</b>：只读（商品/库存/价格/客户）+ 下单 + 按外部单号回查。
 * 订单状态推送（事件回调）留到二期。</p>
 *
 * <p><b>响应</b>：成功 {@code {"code":"OK","message":"ok","data":...}}；
 * 失败 HTTP 4xx/5xx + {@code {"code":"<稳定错误码>","message":"...","data":null}}。</p>
 */
@RestController
@RequestMapping("/api/integration/v1")
@RequiredArgsConstructor
public class AiIntegrationController {

    private final AiIntegrationService integrationService;

    /** 探活：无需签名、不返回任何租户数据 */
    @GetMapping("/health")
    public IntegrationApiResponse health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("api_version", "v1");
        data.put("server_time", OffsetDateTime.now().toString());
        return IntegrationApiResponse.ok(data, "");
    }

    @GetMapping("/products")
    @SaCheckPermission("erp:product:list")
    public IntegrationApiResponse products(
            @RequestParam(name = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(name = "pageSize", defaultValue = "50") int pageSize,
            @RequestParam(required = false) String sku,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "include_disabled", defaultValue = "false") boolean includeDisabled,
            @RequestParam(name = "updated_since", required = false) String updatedSince) {
        return IntegrationApiResponse.ok(
                integrationService.listProducts(pageNum, pageSize, sku, keyword, includeDisabled, updatedSince),
                AiRequestContext.requestId());
    }

    @GetMapping("/stock")
    @SaCheckPermission("stock:detail")
    public IntegrationApiResponse stock(
            @RequestParam String sku,
            @RequestParam(name = "warehouse_id", required = false) Long warehouseId) {
        return IntegrationApiResponse.ok(
                integrationService.queryStock(sku, warehouseId),
                AiRequestContext.requestId());
    }

    @GetMapping("/prices")
    @SaCheckPermission("erp:product:view")
    public IntegrationApiResponse prices(
            @RequestParam String sku,
            @RequestParam(name = "customer_id", required = false) Long customerId) {
        return IntegrationApiResponse.ok(
                integrationService.queryPrice(sku, customerId),
                AiRequestContext.requestId());
    }

    @GetMapping("/customers")
    @SaCheckPermission("md:customer:list")
    public IntegrationApiResponse customers(
            @RequestParam(name = "customer_id", required = false) Long customerId,
            @RequestParam(name = "customer_code", required = false) String customerCode,
            @RequestParam(required = false) String phone) {
        List<AiDtos.CustomerItem> items = integrationService.findCustomers(customerId, customerCode, phone);
        return IntegrationApiResponse.ok(items, AiRequestContext.requestId());
    }

    /**
     * 报价（不落单）：与下单同一套服务端计算（单价/促销/券/运费/总额）。
     * 权限与下单相同，AI 报价后可直接用同一份明细下单。
     */
    @PostMapping("/orders/quote")
    @SaCheckPermission("sale:order:create")
    public IntegrationApiResponse quote(@RequestBody AiDtos.QuoteRequest request) {
        return IntegrationApiResponse.ok(
                integrationService.quote(request),
                AiRequestContext.requestId());
    }

    /**
     * 下单（幂等）：同一 {@code source + external_order_id} 重复提交返回已有单据，
     * {@code idempotent=true}。初始状态为草稿（status=0），不自动提交审批。
     */
    @PostMapping("/orders")
    @SaCheckPermission("sale:order:create")
    public IntegrationApiResponse createOrder(@RequestBody AiDtos.CreateOrderRequest request) {
        return IntegrationApiResponse.ok(
                integrationService.createOrder(request),
                AiRequestContext.requestId());
    }

    /** 提交审批（需 sale:order:submit；审批动作仍需人工/另一权限）。 */
    @PostMapping("/orders/{erpOrderId}/submit")
    @SaCheckPermission("sale:order:submit")
    public IntegrationApiResponse submitOrder(@PathVariable Long erpOrderId) {
        return IntegrationApiResponse.ok(
                integrationService.submitOrder(erpOrderId),
                AiRequestContext.requestId());
    }

    /**
     * 按外部单号回查（创建返回 409 且无 ERP 单号时用于对账/回写）。
     *
     * <p>{@code source} 不传时默认取当前 app_id；若下单时显式传了 source，这里必须传同一个值。</p>
     */
    @GetMapping("/orders/by-external-id/{externalOrderId}")
    @SaCheckPermission("sale:order:view")
    public IntegrationApiResponse orderByExternalId(
            @PathVariable String externalOrderId,
            @RequestParam(required = false) String source) {
        return IntegrationApiResponse.ok(
                integrationService.getOrderByExternalId(externalOrderId, source),
                AiRequestContext.requestId());
    }

    @GetMapping("/orders/{erpOrderId}/status")
    @SaCheckPermission("sale:order:view")
    public IntegrationApiResponse orderStatus(@PathVariable Long erpOrderId) {
        return IntegrationApiResponse.ok(
                integrationService.getOrderStatus(erpOrderId),
                AiRequestContext.requestId());
    }

    /** 取消订单；已取消的订单重复调用按幂等成功返回。 */
    @PostMapping("/orders/{erpOrderId}/cancel")
    @SaCheckPermission("sale:order:cancel")
    public IntegrationApiResponse cancelOrder(
            @PathVariable Long erpOrderId,
            @RequestBody(required = false) AiDtos.CancelOrderRequest request) {
        return IntegrationApiResponse.ok(
                integrationService.cancelOrder(erpOrderId, request),
                AiRequestContext.requestId());
    }

    // ═══════════════════════ 售后：退货申请 ═══════════════════════

    /** 创建退货申请单（草稿）；幂等键 source + external_return_id。 */
    @PostMapping("/after-sales/returns")
    @SaCheckPermission("sale:return:create")
    public IntegrationApiResponse createReturn(@RequestBody AiDtos.CreateReturnRequest request) {
        return IntegrationApiResponse.ok(
                integrationService.createReturn(request),
                AiRequestContext.requestId());
    }

    @GetMapping("/after-sales/returns/by-external-id/{externalReturnId}")
    @SaCheckPermission("sale:return:detail")
    public IntegrationApiResponse returnByExternalId(
            @PathVariable String externalReturnId,
            @RequestParam(required = false) String source) {
        return IntegrationApiResponse.ok(
                integrationService.getReturnByExternalId(externalReturnId, source),
                AiRequestContext.requestId());
    }

    @GetMapping("/after-sales/returns/{erpReturnId}")
    @SaCheckPermission("sale:return:detail")
    public IntegrationApiResponse returnDetail(@PathVariable Long erpReturnId) {
        return IntegrationApiResponse.ok(
                integrationService.getReturn(erpReturnId),
                AiRequestContext.requestId());
    }

    // ═══════════════════════ 售后：换货 ═══════════════════════

    /** 创建换货单（草稿）；幂等键 source + external_exchange_id。 */
    @PostMapping("/after-sales/exchanges")
    @SaCheckPermission("sale:exchange:create")
    public IntegrationApiResponse createExchange(@RequestBody AiDtos.CreateExchangeRequest request) {
        return IntegrationApiResponse.ok(
                integrationService.createExchange(request),
                AiRequestContext.requestId());
    }

    @GetMapping("/after-sales/exchanges/by-external-id/{externalExchangeId}")
    @SaCheckPermission("sale:exchange:detail")
    public IntegrationApiResponse exchangeByExternalId(
            @PathVariable String externalExchangeId,
            @RequestParam(required = false) String source) {
        return IntegrationApiResponse.ok(
                integrationService.getExchangeByExternalId(externalExchangeId, source),
                AiRequestContext.requestId());
    }

    @GetMapping("/after-sales/exchanges/{erpExchangeId}")
    @SaCheckPermission("sale:exchange:detail")
    public IntegrationApiResponse exchangeDetail(@PathVariable Long erpExchangeId) {
        return IntegrationApiResponse.ok(
                integrationService.getExchange(erpExchangeId),
                AiRequestContext.requestId());
    }
}
