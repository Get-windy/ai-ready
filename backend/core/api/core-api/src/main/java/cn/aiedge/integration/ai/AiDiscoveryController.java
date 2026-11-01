package cn.aiedge.integration.ai;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 能力发现入口（A2A Agent Card 风格）。
 *
 * <p>放在 {@code /.well-known/agent-card.json}，匿名可读：任何外部 AI 在登录前
 * 就能知道“这是什么系统、支持什么协议、去哪登录、去哪拿能力清单”。
 * 真正的工具清单 {@code /api/integration/v1/ai-manifest} 仍要求 Bearer 登录，
 * 并按账号权限过滤。</p>
 */
@RestController
public class AiDiscoveryController {

    @GetMapping({"/.well-known/agent-card.json", "/api/integration/v1/agent-card"})
    public Map<String, Object> agentCard() {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("protocolVersion", "v1");
        card.put("name", "AI-Ready ERP");
        card.put("description", "企智连 ERP 标准业务能力。AI 操作员与人类共用同一套账号、角色、权限和标准接口。");
        card.put("version", "v1");

        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("organization", "AI-Ready");
        card.put("provider", provider);

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("streaming", false);
        capabilities.put("pushNotifications", false);
        capabilities.put("extendedAgentCard", true);
        card.put("capabilities", capabilities);

        Map<String, Object> bearer = new LinkedHashMap<>();
        bearer.put("type", "http");
        bearer.put("scheme", "bearer");
        card.put("securitySchemes", Map.of("bearer", bearer));
        card.put("security", List.of(Map.of("bearer", List.of())));

        card.put("defaultInputModes", List.of("application/json"));
        card.put("defaultOutputModes", List.of("application/json"));

        card.put("skills", List.of(
                skill("sales", "销售开单", "商品、库存、价格、报价、销售订单、售后", List.of("sales", "order", "quote")),
                skill("finance", "财务", "收款、付款、发票、对账查询与收款经办", List.of("finance", "receipt", "invoice")),
                skill("master-data", "主数据", "客户、供应商、物流公司、仓库", List.of("customer", "supplier", "warehouse")),
                skill("purchase", "采购", "询价、报价、采购单、入库单（只读）", List.of("purchase")),
                skill("delivery", "配送", "配送任务、轨迹（只读）", List.of("dms", "delivery")),
                skill("handoff", "人工接管", "创建/查询人工接管工单", List.of("handoff", "feedback"))
        ));

        Map<String, Object> discovery = new LinkedHashMap<>();
        discovery.put("protocol", "mcp-like/v1");
        discovery.put("login", "/api/integration/v1/auth/login");
        discovery.put("capability_manifest", "/api/integration/v1/ai-manifest");
        discovery.put("guide", "/api/integration/v1/ai-guide");
        discovery.put("auth", "Authorization: Bearer <token>");
        card.put("capabilityDiscovery", discovery);

        return card;
    }

    private Map<String, Object> skill(String id, String name, String description, List<String> tags) {
        Map<String, Object> skill = new LinkedHashMap<>();
        skill.put("id", id);
        skill.put("name", name);
        skill.put("description", description);
        skill.put("tags", tags);
        return skill;
    }
}
