package cn.aiedge.integration.ai;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /ai-manifest、/ai-guide：AI 登录后读取自己的能力清单与调用方法。
 *
 * <p>AI 与人类共用同一套标准接口：清单里的 path 全部是标准 ERP/DMS 接口的绝对路径。
 * 清单按**当前账号实际权限**过滤；AI 账号就是普通操作员账号，只是不需要人类前端。</p>
 */
@Service
@RequiredArgsConstructor
public class AiManifestService {

    private final SysUserMapper sysUserMapper;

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
        // 忽略租户拦截器按主键取：登录 ID 来自已认证 Token，用户属性不应被会话租户上下文误过滤
        SysUser user = sysUserMapper.selectByIdIgnoreTenant(StpUtil.getLoginIdAsLong());
        if (user == null) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN,
                    "登录账号不存在或已被删除");
        }
        if (!Boolean.TRUE.equals(user.getAiEnabled())) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN,
                    "账号未开启 AI 操作员: " + user.getUsername());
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
        out.put("protocol", "mcp-like/v1");
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("name", "AI-Ready ERP");
        server.put("version", "v1");
        out.put("server", server);
        // 标准接口的 path 已经是绝对路径，不再需要 base_path 前缀
        out.put("base_path", "");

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
        docs.put("agent_card", "/.well-known/agent-card.json");
        docs.put("manifest", "/api/integration/v1/ai-manifest");
        docs.put("guide", "/api/integration/v1/ai-guide");
        out.put("docs", docs);

        Map<String, Object> discovery = new LinkedHashMap<>();
        discovery.put("protocol", "mcp-like/v1");
        discovery.put("agent_card", "/.well-known/agent-card.json");
        discovery.put("login", "/api/integration/v1/auth/login");
        discovery.put("manifest", "/api/integration/v1/ai-manifest");
        discovery.put("guide", "/api/integration/v1/ai-guide");
        out.put("capabilityDiscovery", discovery);

        // 自描述约定：外部 AI 只需读这份清单，不需要硬编码接口或路径
        Map<String, Object> conventions = new LinkedHashMap<>();
        conventions.put("discovery",
                "只调用 operations 中列出且当前账号有权限的能力；换一个外部 AI 系统登录同一账号，读取同一份清单即可");
        conventions.put("path", "operations[].path 均为绝对路径，不要拼 base_path");
        conventions.put("ids",
                "下单/报价先查客户拿 customerId；商品可先按 product.sku 拿 productId，也可在 items[] 直接传 sku；标准 DTO 不接受 customerCode/customerPhone");
        conventions.put("external_id",
                "销售订单 thirdPartyOrderNo；退货/换货 thirdPartyNo；重复提交返回已有单据（data.idempotent=true）；外部单号原样保存，历史 <source>:<no> 用 ?source= 回查");
        conventions.put("response",
                "多数接口返回 {code,message,data}；失败时 errorCode 为稳定字符串（如 PRODUCT_NOT_FOUND/CUSTOMER_NOT_FOUND/ORDER_STATE_INVALID）；商品分页 IPage(records/total/size/current)，客户分页 records/total/pageNum/pageSize");
        conventions.put("status",
                "订单状态码固定 DRAFT/SUBMITTED/CONFIRMED/SHIPPED/COMPLETED/CANCELLED；单笔用 order.status，增量用 order.changes?since=");
        conventions.put("pagination",
                "参数按 operation 的 params 为准：pageNum/pageSize、current/size、page/size(0 基) 都可能出现");
        conventions.put("errors",
                "401 重新登录；403 无权限转人工；404/409 按外部单号回查；5xx 记录 request_id 联系 ERP 管理员");
        conventions.put("handoff",
                "委托状态只由本系统维护（PENDING/PROCESSING/REPLIED/CLOSED）；pending 长轮询空队列返回空数组；"
                        + "ack 拿租约，超时可被重新领取，调用方按 message_id 去重；回信成功后委托自动置为 REPLIED");
        conventions.put("do_not",
                "不要传 tenant_id/X-Tenant-Id；不要本地模拟未开放能力；不要编造结果");
        out.put("conventions", conventions);

        out.put("operations", operations.stream().map(this::toMap).toList());
        return out;
    }

    private Map<String, Object> buildGuide(SysUser user, List<Operation> operations) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# 企智连 AI 操作员调用指南\n\n");
        sb.append("- 账号：").append(user.getUsername()).append('\n');
        sb.append("- 路径：下表 `path` 均为**绝对路径**（不再拼 base_path）\n");
        sb.append("- 认证：`Authorization: Bearer <token>`\n");
        sb.append("- 登录：`POST /api/integration/v1/auth/login`，body `{\"username\",\"password\"}`\n");
        sb.append("- 刷新：`POST /api/auth/refresh`\n\n");
        sb.append("## 当前账号可调用的能力\n\n");
        sb.append("| 分类 | 能力 | 方法 | 路径 | 权限 | 读写 | 幂等 | 参数/请求体 |\n");
        sb.append("|---|---|---|---|---|---|---|---|\n");
        for (Operation op : operations) {
            sb.append("| ").append(op.category())
                    .append(" | ").append(op.name())
                    .append(" | ").append(op.method())
                    .append(" | `").append(op.path()).append('`')
                    .append(" | ").append(op.permission() == null ? "-" : "`" + op.permission() + "`")
                    .append(" | ").append(op.readOnly() ? "读" : "写")
                    .append(" | ").append(op.idempotent() ? "是" : "否")
                    .append(" | ").append(joinSchema(op))
                    .append(" |\n");
        }
        sb.append("\n## 通用约定\n")
                .append("- AI 与人类共用同一套标准接口；`path` 都是绝对路径，不要拼 `base_path`。\n")
                .append("- 只调用上表列出的能力；换一个外部 AI 系统登录同一账号，读取同一份清单即可。\n")
                .append("- 下单/报价先查客户拿 `customerId`；商品可先按 SKU 拿 `productId`，也可在 `items[]` 里直接传 `sku`；标准 DTO 不接受 `customerCode/customerPhone`。\n")
                .append("- 外部单号：销售订单 `thirdPartyOrderNo`、退货/换货 `thirdPartyNo`；重复创建返回已有单据（`data.idempotent=true`）。\n")
                .append("- 外部单号**原样保存**，不自动拼 `source:`；历史数据若为 `<source>:<no>`，回查时带 `?source=`。\n")
                .append("- 创建订单响应含 `erpOrderId/orderNo/statusCode/total/createdAt/idempotent`；订单状态用 `order.status` 或 `order.changes` 查询。\n")
                .append("- 金额由服务端计算，不要自报或改价；下单前可先调 `order.quote` 报价。\n")
                .append("- 响应形态：多数接口 `{code,message,data}`；失败时 `errorCode` 为稳定字符串，可直接分支，无需解析中文 message。\n")
                .append("- 商品分页 `IPage(records/total/size/current)`；客户分页 `records/total/pageNum/pageSize`。\n")
                .append("- 分页参数以每个 operation 的 `params` 为准（`pageNum/pageSize`、`current/size`、`page/size(0 基)` 都可能出现）。\n")
                .append("- 订单/售后创建的是草稿，审批、退款、出入库由 ERP 人工完成。\n")
                .append("- 采购下单、付款、开票、对账写操作未开放；收款按 `finance:receipt:create` 的标准接口开放，权限不足时转人工。\n")
                .append("- 401 重新登录；403 无权限转人工；404/409 按外部单号回查；5xx 记录 request_id 联系 ERP 管理员。\n")
                .append("- 未开放/无权限的能力必须如实报错并转人工；禁止本地模拟或声称已完成。\n")
                .append("- 不要传 `tenant_id` 或 `X-Tenant-Id`；租户由登录会话决定。\n");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", "markdown");
        out.put("content", sb.toString());
        return out;
    }

    private String joinSchema(Operation op) {
        String[] parts = new String[2];
        int n = 0;
        if (op.params() != null && !op.params().isBlank()) {
            parts[n++] = "query: " + op.params();
        }
        if (op.body() != null && !op.body().isBlank()) {
            parts[n++] = "body: " + op.body();
        }
        return n == 0 ? "-" : String.join("<br>", java.util.Arrays.copyOf(parts, n));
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
        if (op.params() != null && !op.params().isBlank()) {
            out.put("params", op.params());
        }
        if (op.body() != null && !op.body().isBlank()) {
            out.put("body", op.body());
        }
        return out;
    }

    private record Operation(String name, String category, String method, String path,
                             String permission, boolean readOnly, boolean idempotent,
                             String params, String body) {
    }

    /**
     * 能力目录。path 全部是标准接口的绝对路径。
     * permission 为 null 表示登录即可（health 公共、handoff 创建登录即可）。
     */
    private List<Operation> catalog() {
        return List.of(
                new Operation("health", "系统", "GET", "/actuator/health", null, true, false, null, null),

                new Operation("product.list", "商品", "GET", "/api/erp/product/page", "erp:product:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, brand:string?, status:string?", null),
                new Operation("product.get_by_code", "商品", "GET", "/api/erp/product/by-code/{productCode}", "erp:product:view", true, false,
                        "productCode:string", null),
                new Operation("product.get_by_sku", "商品", "GET", "/api/erp/product/by-sku/{sku}", "erp:product:view", true, false,
                        "sku:string", null),
                new Operation("stock.get", "库存", "GET", "/api/erp/stock/by-product/{productId}", "stock:detail", true, false,
                        "productId:long", null),
                new Operation("price.get", "价格", "GET", "/api/erp/pricing/resolve", "pricing:price:view", true, false,
                        "productId:long, customerId:long?, bizType:string?, quantity:decimal?, unitId:long?", null),
                new Operation("customer.list", "客户", "GET", "/api/erp/md/customer/page", "md:customer:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, partnerType:string?", null),
                new Operation("customer.get", "客户", "GET", "/api/erp/md/customer/{id}", "md:customer:detail", true, false,
                        "id:long", null),
                new Operation("customer.frequent_products", "客户", "GET", "/api/erp/md/customer/{id}/frequent-products", "md:customer:list", true, false,
                        "id:long, limit:int?", null),
                new Operation("customer.create", "客户", "POST", "/api/erp/md/customer", "md:customer:create", false, true, null,
                        "partyCode, partyName, phone?, address?, remark?"),

                new Operation("order.quote", "开单", "POST", "/api/erp/sale/order/quote", "sale:order:create", true, false, null,
                        "customerId, warehouseId?, orderDate?, items[{productId,quantity,remark?}], shippingFee?, discountAmount?, couponIds?"),
                new Operation("order.create", "开单", "POST", "/api/erp/sale/order", "sale:order:create", false, true, null,
                        "thirdPartyOrderNo, source?, customerId, warehouseId?, orderDate?, items[{productId|sku,quantity,remark?}], receiverName?, receiverPhone?, shippingAddress?, remark?, buyerRemark?"),
                new Operation("order.get_by_third_party_no", "开单", "GET", "/api/erp/sale/order/by-third-party-no/{thirdPartyOrderNo}", "sale:order:detail", true, false,
                        "thirdPartyOrderNo:string, source:string?", null),
                new Operation("order.get", "开单", "GET", "/api/erp/sale/order/{id}", "sale:order:detail", true, false,
                        "id:long", null),
                new Operation("order.status", "开单", "GET", "/api/erp/sale/order/{id}/status", "sale:order:detail", true, true,
                        "id:long", null),
                new Operation("order.changes", "开单", "GET", "/api/erp/sale/order/changes", "sale:order:list", true, false,
                        "since:string?, pageNum:int?, pageSize:int?", null),
                new Operation("order.submit", "开单", "POST", "/api/erp/sale/order/{id}/submit", "sale:order:submit", false, true, null, null),
                new Operation("order.cancel", "开单", "POST", "/api/erp/sale/order/{id}/cancel", "sale:order:cancel", false, true,
                        "reason?", null),

                new Operation("return.create", "售后", "POST", "/api/erp/sale/return", "sale:return:create", false, true, null,
                        "thirdPartyNo, sourceOrder?, customerName?, items[{productId, returnQuantity, reason?, remark?}], remark?"),
                new Operation("return.get_by_third_party_no", "售后", "GET", "/api/erp/sale/return/by-third-party-no/{thirdPartyNo}", "sale:return:detail", true, false,
                        "thirdPartyNo:string", null),
                new Operation("return.get", "售后", "GET", "/api/erp/sale/return/{id}", "sale:return:detail", true, false,
                        "id:long", null),
                new Operation("exchange.create", "售后", "POST", "/api/erp/sale/exchange", "sale:exchange:create", false, true, null,
                        "thirdPartyNo, originalOrderNo?, originalOrderId?, customerName?, inWarehouseId?, outWarehouseId?, reason?, remark?, items[{warehouseType:1|2, productId, quantity, remark?}]"),
                new Operation("exchange.get_by_third_party_no", "售后", "GET", "/api/erp/sale/exchange/by-third-party-no/{thirdPartyNo}", "sale:exchange:detail", true, false,
                        "thirdPartyNo:string", null),
                new Operation("exchange.get", "售后", "GET", "/api/erp/sale/exchange/{id}", "sale:exchange:detail", true, false,
                        "id:long", null),

                new Operation("warehouse.list", "主数据", "GET", "/api/wms/warehouse/list-all", "wms:warehouse:view", true, false, null, null),
                new Operation("supplier.list", "主数据", "POST", "/api/supplier/page", "supplier:list", true, false, null,
                        "pageNum:int?, pageSize:int?, keyword:string?"),
                new Operation("logistics.list", "主数据", "GET", "/api/erp/party/search", "party:view", true, false,
                        "keyword:string, partyType:int=3", null),
                new Operation("handoff.create", "人工接管", "POST", "/api/feedback/submit", null, false, false, null,
                        "title, content?, type?, priority?, contactInfo?, module?"),

                // 契约链路 B2（we-x 拉取委托）。委托状态只由本系统维护：
                // PENDING / PROCESSING / REPLIED / CLOSED；领取拿租约，超时可被重新领取。
                new Operation("handoff.pending", "客户委托", "GET", "/api/integration/v1/handoffs/pending",
                        "integration:handoff:list", true, false,
                        "wait:int? (0~25 长轮询秒), limit:int? (1~50)", null),
                new Operation("handoff.ack", "客户委托", "POST", "/api/integration/v1/handoffs/{id}/ack",
                        "integration:handoff:ack", false, true, null, "lease_seconds:int? (30~600)"),
                new Operation("handoff.result", "客户委托", "POST", "/api/integration/v1/handoffs/{id}/result",
                        "integration:handoff:ack", false, true, null, "status:REPLIED|CLOSED, note:string?"),
                // 契约链路 C：回信由本系统对客发送；wex_reply_id 幂等，重复提交不重复发送
                new Operation("reply.send", "客户委托", "POST", "/api/integration/v1/replies",
                        "integration:reply:send", false, true, null,
                        "wex_reply_id, content, decided_by, handoff_no?, conversation_id?, customer_id?, decided_at?"),
                new Operation("handoff.list", "人工接管", "GET", "/api/feedback/list", "system:feedback:list", true, false,
                        "status?, type?, page:int?, pageSize:int?", null),
                new Operation("handoff.get", "人工接管", "GET", "/api/feedback/{id}", "system:feedback:detail", true, false,
                        "id:long", null),

                new Operation("purchase.inquiry.list", "采购", "GET", "/api/erp/purchase/inquiry/page", "purchase:inquiry:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, status:int?", null),
                new Operation("purchase.inquiry.get", "采购", "GET", "/api/erp/purchase/inquiry/{id}", "purchase:inquiry:detail", true, false,
                        "id:long", null),
                new Operation("purchase.quote.list", "采购", "GET", "/api/erp/purchase/quote/inquiry/{inquiryId}", "purchase:quote:detail", true, false,
                        "inquiryId:long", null),
                new Operation("purchase.order.list", "采购", "GET", "/api/erp/purchase/order/page", "purchase:order:list", true, false,
                        "current:int?, size:int?, status:int?, orderNo:string?, supplierName:string?, keyword:string?, startDate:string?, endDate:string?", null),
                new Operation("purchase.order.get", "采购", "GET", "/api/erp/purchase/order/{id}", "purchase:order:detail", true, false,
                        "id:long", null),
                new Operation("purchase.inbound.list", "采购", "GET", "/api/erp/purchase/inbound/page", "purchase:inbound:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, productKeyword:string?, supplierId:long?, warehouseId:long?, status:int?, inboundNo:string?, orderNo:string?, startDate:string?, endDate:string?", null),
                new Operation("purchase.inbound.get", "采购", "GET", "/api/erp/purchase/inbound/{id}", "purchase:inbound:detail", true, false,
                        "id:long", null),
                new Operation("purchase.inbound.items", "采购", "GET", "/api/erp/purchase/inbound/{id}/items", "purchase:inbound:list", true, false,
                        "id:long", null),

                new Operation("delivery.task.list", "配送", "GET", "/api/dms/task/page", "dms:task:list", true, false,
                        "current:int?, size:int?, taskNo:string?, orderNo:string?, status:int?, riderId:long?, keyword:string?", null),
                new Operation("delivery.task.get", "配送", "GET", "/api/dms/task/{id}", "dms:task:detail", true, false,
                        "id:long", null),
                new Operation("delivery.task.tracking", "配送", "GET", "/api/dms/tracking/task-vo/{taskId}", "dms:tracking:detail", true, false,
                        "taskId:long, maxPoints:int?", null),

                new Operation("finance.receipt.list", "财务", "GET", "/api/erp/receipt/page", "finance:receipt:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, customerId:long?, status:int?, startDate:string?, endDate:string?", null),
                new Operation("finance.receipt.get", "财务", "GET", "/api/erp/receipt/{id}", "finance:receipt:detail", true, false,
                        "id:long", null),
                new Operation("finance.receipt.create", "财务", "POST", "/api/erp/receipt", "finance:receipt:create", false, false, null,
                        "customerId, receiptType?, receiptDate, receiptAmount, orderId?, orderNo?, discountAmount?, usePrepaidAmount?, overpayAmount?, paymentMethod?, bankAccount?, bankName?, transactionNo?, remark?, items[{...}]"),
                new Operation("finance.receipt.create_from_order", "财务", "POST", "/api/erp/receipt/from-order/{orderId}", "finance:receipt:create", false, true,
                        "orderId:long", null),
                new Operation("finance.receipt.submit", "财务", "POST", "/api/erp/receipt/{id}/submit", "finance:receipt:submit", false, true,
                        "id:long", null),
                new Operation("finance.payment.list", "财务", "GET", "/api/erp/payment/page", "finance:payment:list", true, false,
                        "pageNum:int?, pageSize:int?, keyword:string?, supplierId:long?, status:int?, startDate:string?, endDate:string?", null),
                new Operation("finance.invoice.list", "财务", "GET", "/api/erp/invoice/query", "invoice:view", true, false,
                        "page:int? (0 基), size:int?, direction:string?, invoiceNumber:string?, partnerName:string?, startDate:string?, endDate:string?", null),
                new Operation("finance.reconciliation.list", "财务", "POST", "/api/erp/finance/reconciliation/list", "finance:reconciliation:view", true, false, null,
                        "reconciliationType?, targetId?, status?, startDateStart?, startDateEnd?, endDateStart?, endDateEnd?, pageNum?, pageSize?")
        );
    }
}
