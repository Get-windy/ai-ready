package cn.aiedge.integration.ai;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.service.SysUserService;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /ai-manifest、/ai-guide：AI 登录后读取自己的能力清单与调用方法。
 *
 * <p>清单按**当前账号实际权限**过滤，相对路径全部基于 {@code /api/integration/v1}；
 * 调用方只需要配置自己的 base URL，不需要在服务端写死域名。</p>
 */
@Service
@RequiredArgsConstructor
public class AiManifestService {

    private final SysUserService userService;

    public Map<String, Object> manifest() {
        SysUser user = currentAiUser();
        return buildManifest(user, filteredOperations());
    }

    public Map<String, Object> guide() {
        SysUser user = currentAiUser();
        List<Operation> operations = filteredOperations();
        return buildGuide(user, operations);
    }

    private SysUser currentAiUser() {
        SysUser user = userService.getById(StpUtil.getLoginIdAsLong());
        if (user == null || !Boolean.TRUE.equals(user.getAiEnabled())) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN,
                    "当前账号不是 AI 操作员账号");
        }
        return user;
    }

    private List<Operation> filteredOperations() {
        return catalog().stream()
                .filter(op -> op.permission() == null || StpUtil.hasPermission(op.permission()))
                .toList();
    }

    private Map<String, Object> buildManifest(SysUser user, List<Operation> operations) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "v1");
        out.put("base_path", "/api/integration/v1");

        Map<String, Object> account = new LinkedHashMap<>();
        account.put("username", user.getUsername());
        account.put("tenant_id", MyBatisPlusConfig.getCurrentTenantIdValue());
        account.put("ai", true);
        out.put("account", account);

        Map<String, Object> auth = new LinkedHashMap<>();
        auth.put("type", "bearer");
        auth.put("header", "Authorization: Bearer <token>");
        auth.put("login", "/api/integration/v1/auth/login");
        auth.put("refresh", "/api/auth/refresh");
        out.put("auth", auth);

        Map<String, Object> docs = new LinkedHashMap<>();
        docs.put("guide", "/api/integration/v1/ai-guide");
        out.put("docs", docs);

        out.put("operations", operations.stream().map(this::toMap).toList());
        return out;
    }

    private Map<String, Object> buildGuide(SysUser user, List<Operation> operations) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# 企智连 AI 操作员调用指南\n\n");
        sb.append("- 账号：").append(user.getUsername()).append('\n');
        sb.append("- base_path：`/api/integration/v1`（相对路径，前面拼你们配置的 base URL）\n");
        sb.append("- 认证：`Authorization: Bearer <token>`\n");
        sb.append("- 登录：`POST /api/integration/v1/auth/login`，body `{\"username\",\"password\",\"tenantId\"}`\n");
        sb.append("- 刷新：`POST /api/auth/refresh`\n\n");
        sb.append("## 当前账号可调用的能力\n\n");
        sb.append("| 分类 | 能力 | 方法 | 路径（相对 base_path） | 权限 | 读写 | 幂等 | 参数/请求体 |\n");
        sb.append("|---|---|---|---|---|---|---|---|\n");
        for (Operation op : operations) {
            sb.append("| ").append(op.category())
                    .append(" | ").append(op.name())
                    .append(" | ").append(op.method())
                    .append(" | `").append(op.path()).append("`")
                    .append(" | ").append(op.permission() == null ? "-" : "`" + op.permission() + "`")
                    .append(" | ").append(op.readOnly() ? "读" : "写")
                    .append(" | ").append(op.idempotent() ? "是" : "否")
                    .append(" | ").append(joinSchema(op))
                    .append(" |\n");
        }
        sb.append("\n## 通用约定\n")
                .append("- 只调用上表列出的能力；未列出的一律没有。\n")
                .append("- 所有金额（单价、优惠、运费、总额、信用）由服务端计算，不要自报或改价。\n")
                .append("- 写操作使用外部单号做幂等：订单 `external_order_id`、退货 `external_return_id`、换货 `external_exchange_id`。\n")
                .append("- 订单/售后创建的是草稿，审批、退款、出入库由 ERP 人工完成。\n")
                .append("- 采购下单、付款、开票、对账写操作未开放；配送调度写操作未开放。\n")
                .append("- 错误码以 `code` 为准：401 重新登录、403 权限不足、409 冲突/幂等、422 业务校验失败、429 退避、5xx 可重试。\n")
                .append("- 不要传 `tenant_id` 或 `X-Tenant-Id`；租户由登录会话决定。\n");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", "markdown");
        out.put("content", sb.toString());
        return out;
    }

    private String joinSchema(Operation op) {
        List<String> parts = new ArrayList<>(2);
        if (op.params() != null && !op.params().isBlank()) {
            parts.add("query: " + op.params());
        }
        if (op.body() != null && !op.body().isBlank()) {
            parts.add("body: " + op.body());
        }
        return parts.isEmpty() ? "-" : String.join("<br>", parts);
    }

    private Map<String, Object> toMap(Operation op) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", op.name());
        out.put("category", op.category());
        out.put("method", op.method());
        out.put("path", op.path());
        out.put("permission", op.permission());
        out.put("read_only", op.readOnly());
        out.put("idempotent", op.idempotent());
        if (op.params() != null) {
            out.put("params", op.params());
        }
        if (op.body() != null) {
            out.put("body", op.body());
        }
        return out;
    }

    private record Operation(String name, String category, String method, String path,
                             String permission, boolean readOnly, boolean idempotent,
                             String params, String body) {
    }

    /**
     * 能力目录。path 均为相对 {@code /api/integration/v1} 的路径。
     * permission 为 null 表示登录即可（health 公共、handoff 创建登录即可）。
     */
    private List<Operation> catalog() {
        return List.of(
                new Operation("health", "系统", "GET", "/health", null, true, false, null, null),

                new Operation("product.list", "商品", "GET", "/products", "erp:product:list", true, false,
                        "pageNum:int?, pageSize:int?, sku:string?, keyword:string?, include_disabled:boolean?, updated_since:string?", null),
                new Operation("stock.get", "库存", "GET", "/stock", "stock:detail", true, false,
                        "sku:string, warehouse_id:long?", null),
                new Operation("price.get", "价格", "GET", "/prices", "erp:product:view", true, false,
                        "sku:string, customer_id:long?", null),
                new Operation("customer.find", "客户", "GET", "/customers", "md:customer:list", true, false,
                        "customer_id:long?, customer_code:string?, phone:string?", null),

                new Operation("order.quote", "开单", "POST", "/orders/quote", "sale:order:create", true, false, null,
                        "customer_id?, customer_phone?, customer_code?, warehouse_id?, items[{sku,quantity}]"),
                new Operation("order.create", "开单", "POST", "/orders", "sale:order:create", false, true, null,
                        "external_order_id, source?, customer_id?, customer_phone?, customer_code?, warehouse_id?, order_date?, items[{sku,quantity,remark?}], receiver_name?, receiver_phone?, shipping_address?, remark?, buyer_remark?"),
                new Operation("order.submit", "开单", "POST", "/orders/{erp_order_id}/submit", "sale:order:submit", false, true, null, null),
                new Operation("order.cancel", "开单", "POST", "/orders/{erp_order_id}/cancel", "sale:order:cancel", false, true, null,
                        "reason?"),
                new Operation("order.get_by_external_id", "开单", "GET", "/orders/by-external-id/{external_order_id}", "sale:order:view", true, false,
                        "source:string?", null),
                new Operation("order.status", "开单", "GET", "/orders/{erp_order_id}/status", "sale:order:view", true, false, null, null),

                new Operation("return.create", "售后", "POST", "/after-sales/returns", "sale:return:create", false, true, null,
                        "external_return_id, source?, erp_order_id?, external_order_id?, customer_id?, warehouse_id?, reason?, remark?, items[{sku,quantity,reason?,remark?}]"),
                new Operation("return.get_by_external_id", "售后", "GET", "/after-sales/returns/by-external-id/{external_return_id}", "sale:return:detail", true, false,
                        "source:string?", null),
                new Operation("return.get", "售后", "GET", "/after-sales/returns/{erp_return_id}", "sale:return:detail", true, false, null, null),
                new Operation("exchange.create", "售后", "POST", "/after-sales/exchanges", "sale:exchange:create", false, true, null,
                        "external_exchange_id, source?, erp_order_id?, external_order_id?, customer_id?, in_warehouse_id?, out_warehouse_id?, reason?, remark?, in_items[{sku,quantity,remark?}], out_items[{sku,quantity,remark?}]"),
                new Operation("exchange.get_by_external_id", "售后", "GET", "/after-sales/exchanges/by-external-id/{external_exchange_id}", "sale:exchange:detail", true, false,
                        "source:string?", null),
                new Operation("exchange.get", "售后", "GET", "/after-sales/exchanges/{erp_exchange_id}", "sale:exchange:detail", true, false, null, null),

                new Operation("customer.create", "主数据", "POST", "/partners/customers", "md:customer:create", false, true, null,
                        "party_code, party_name, phone?, address?, remark?"),
                new Operation("supplier.list", "主数据", "GET", "/partners/suppliers", "supplier:list", true, false,
                        "keyword?, supplier_code?, supplier_name?, pageNum?, pageSize?", null),
                new Operation("logistics.list", "主数据", "GET", "/partners/logistics", "party:view", true, false,
                        "keyword?, pageNum?, pageSize?", null),
                new Operation("warehouse.list", "主数据", "GET", "/warehouses", "wms:warehouse:view", true, false, null, null),
                new Operation("handoff.create", "人工接管", "POST", "/handoffs", null, false, false, null,
                        "title, content?, type?, priority?, contact_info?, order_id?"),
                new Operation("handoff.list", "人工接管", "GET", "/handoffs", "system:feedback:list", true, false,
                        "status?, type?, pageNum?, pageSize?", null),
                new Operation("handoff.get", "人工接管", "GET", "/handoffs/{handoff_id}", "system:feedback:detail", true, false, null, null),

                new Operation("purchase.inquiry.list", "采购", "GET", "/purchase/inquiries", "purchase:inquiry:list", true, false,
                        "keyword?, status?, pageNum?, pageSize?", null),
                new Operation("purchase.inquiry.get", "采购", "GET", "/purchase/inquiries/{id}", "purchase:inquiry:detail", true, false, null, null),
                new Operation("purchase.quote.list", "采购", "GET", "/purchase/quotes", "purchase:quote:detail", true, false,
                        "inquiry_id:long", null),
                new Operation("purchase.order.list", "采购", "GET", "/purchase/orders", "purchase:order:list", true, false,
                        "status?, order_no?, supplier_name?, keyword?, start_date?, end_date?, pageNum?, pageSize?", null),
                new Operation("purchase.order.get", "采购", "GET", "/purchase/orders/{id}", "purchase:order:detail", true, false, null, null),
                new Operation("purchase.inbound.list", "采购", "GET", "/purchase/inbounds", "purchase:inbound:list", true, false,
                        "keyword?, supplier_id?, status?, inbound_no?, order_no?, pageNum?, pageSize?", null),
                new Operation("purchase.inbound.get", "采购", "GET", "/purchase/inbounds/{id}", "purchase:inbound:detail", true, false, null, null),

                new Operation("delivery.task.list", "配送", "GET", "/delivery/tasks", "dms:task:list", true, false,
                        "task_no?, order_no?, status?, rider_id?, keyword?, pageNum?, pageSize?", null),
                new Operation("delivery.task.get", "配送", "GET", "/delivery/tasks/{id}", "dms:task:detail", true, false, null, null),
                new Operation("delivery.task.tracking", "配送", "GET", "/delivery/tasks/{id}/tracking", "dms:tracking:detail", true, false,
                        "max_points:int?", null),

                new Operation("finance.receipt.list", "财务", "GET", "/finance/receipts", "finance:receipt:list", true, false,
                        "keyword?, customer_id?, status?, start_date?, end_date?, pageNum?, pageSize?", null),
                new Operation("finance.payment.list", "财务", "GET", "/finance/payments", "finance:payment:list", true, false,
                        "keyword?, supplier_id?, status?, start_date?, end_date?, pageNum?, pageSize?", null),
                new Operation("finance.invoice.list", "财务", "GET", "/finance/invoices", "invoice:view", true, false,
                        "direction?, invoice_number?, partner_name?, start_date?, end_date?, pageNum?, pageSize?", null),
                new Operation("finance.reconciliation.list", "财务", "GET", "/finance/reconciliations", "finance:reconciliation:view", true, false,
                        "type?, target_id?, status?, start_date?, end_date?, pageNum?, pageSize?", null)
        );
    }
}
