package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.engine.FormatEngine;
import cn.aiedge.erp.printing.entity.SetPrintConfig;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintConfigService;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.spi.PrintDataProviderRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 打印服务渲染：条件路由、多联、汇总。
 *
 * <p>不连库：装配器、模板 Mapper、打印设置、渲染引擎全部 Mock；模板 JSON 用真实 ObjectMapper
 * 解析，保证测的是服务层的真实分派逻辑而不是桩。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("单据打印渲染：路由 / 多联 / 汇总")
class DocumentPrintServiceImplRenderTest {

    @Mock
    private PrintDataProviderRegistry providerRegistry;

    @Mock
    private SysPrintTemplateMapper templateMapper;

    @Mock
    private PrintConfigService printConfigService;

    @Mock
    private FormatEngine formatEngine;

    @Mock
    private PrintTemplateSeedService templateSeedService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private DocumentPrintServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new DocumentPrintServiceImpl(providerRegistry, templateMapper,
                printConfigService, formatEngine, objectMapper, templateSeedService);
    }

    // ── 夹具 ────────────────────────────────────────────────────────────

    private static SysPrintTemplate template(long id, String name, boolean isDefault,
                                             String updatedAt, String json) {
        SysPrintTemplate template = new SysPrintTemplate();
        template.setTemplateId(id);
        template.setTemplateName(name);
        template.setIsDefault(isDefault);
        template.setUpdatedAt(updatedAt == null ? null : LocalDateTime.parse(updatedAt));
        template.setTemplateJson(json);
        template.setPaperSize("A4");
        return template;
    }

    private static String conditionalJson(String field, String op, Object value) throws Exception {
        Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", field);
        condition.put("op", op);
        condition.put("value", value);
        Map<String, Object> routing = new LinkedHashMap<>();
        routing.put("match", "all");
        routing.put("conditions", List.of(condition));
        return new ObjectMapper().writeValueAsString(Map.of("routing", routing));
    }

    private void stubTemplates(SysPrintTemplate... templates) {
        when(templateMapper.selectList(any())).thenReturn(List.of(templates));
    }

    private void stubProvider(Map<String, Object> data) {
        PrintDataProvider provider = mock(PrintDataProvider.class);
        when(providerRegistry.require("sale")).thenReturn(provider);
        when(provider.load(1L)).thenReturn(data);
        // 条件模板全部不匹配时会先抛业务异常，render 到不了 documentNo
        lenient().when(provider.documentNo(1L)).thenReturn("SO-20261020-001");
    }

    private static Map<String, Object> baseData() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", "SO-20261020-001");
        data.put("customerId", 10L);
        data.put("items", new ArrayList<>());
        return data;
    }

    private static Map<String, Object> item(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return row;
    }

    private SetPrintConfig config(Integer attrSummary, Integer batchSummary) {
        SetPrintConfig config = new SetPrintConfig();
        config.setAttrSummaryPrint(attrSummary);
        config.setBatchSummaryPrint(batchSummary);
        return config;
    }

    private Map<String, Object> renderAndCaptureData() throws Exception {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(formatEngine).renderToHtml(anyString(), captor.capture());
        return objectMapper.readValue(captor.getValue(), Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> rendered) {
        return (List<Map<String, Object>>) rendered.get("items");
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    // ── A. 条件路由 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("条件命中优先于排在前面的无条件模板")
    void routingHitWinsOverUnconditional() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(
                // 默认模板 + 无条件，按库序本来排第一
                template(1, "普通模板", true, "2026-10-01T10:00:00", "{}"),
                template(2, "大客户模板", false, "2026-09-01T10:00:00",
                        conditionalJson("customerId", "eq", 10)));

        DocumentPrintResult result = service.render("sale", 1L, null);

        assertEquals(2L, result.getTemplateId());
    }

    @Test
    @DisplayName("多个条件模板命中：默认优先，其次最近更新")
    void multipleRoutingHitsPreferDefaultThenLatest() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(
                template(1, "默认旧模板", true, "2026-01-01T10:00:00",
                        conditionalJson("customerId", "eq", 10)),
                template(2, "新版非默认", false, "2026-10-01T10:00:00",
                        conditionalJson("customerId", "eq", 10)));

        DocumentPrintResult result = service.render("sale", 1L, null);
        assertEquals(1L, result.getTemplateId());

        // 都不是默认时取最近更新
        stubTemplates(
                template(1, "旧", false, "2026-01-01T10:00:00",
                        conditionalJson("customerId", "eq", 10)),
                template(2, "新", false, "2026-10-01T10:00:00",
                        conditionalJson("customerId", "eq", 10)));
        assertEquals(2L, service.render("sale", 1L, null).getTemplateId());
    }

    @Test
    @DisplayName("调用方指定 templateId：不评估路由，直接使用")
    void explicitTemplateIdBypassesRouting() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(
                template(1, "不匹配的条件模板", false, "2026-10-01T10:00:00",
                        conditionalJson("customerId", "eq", 999)));

        DocumentPrintResult result = service.render("sale", 1L, 1L);
        assertEquals(1L, result.getTemplateId());
    }

    @Test
    @DisplayName("条件都不匹配且没有无条件模板：业务异常，不是 500")
    void noMatchingTemplate() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        stubTemplates(template(1, "不匹配", true, "2026-10-01T10:00:00",
                conditionalJson("customerId", "eq", 999)));

        assertThrows(cn.aiedge.common.exception.BusinessException.class,
                () -> service.render("sale", 1L, null));
    }

    @Test
    @DisplayName("非法 routing 按不命中处理，不会把打印接口打成 500")
    void invalidRoutingIgnored() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(
                template(1, "非法条件", true, "2026-10-01T10:00:00",
                        "{\"routing\":{\"conditions\":[{\"field\":\"customerId\",\"op\":\"like\",\"value\":1}]}}"),
                template(2, "无条件兜底", false, "2026-01-01T10:00:00", "{}"));

        assertEquals(2L, service.render("sale", 1L, null).getTemplateId());
    }

    // ── B. 多联打印 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("多联：按 copies 顺序渲染，联间分页、最后一联不分页，copyName 注入数据")
    void rendersMultipleCopiesWithPageBreaks() throws Exception {
        Map<String, Object> data = baseData();
        stubProvider(data);
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenAnswer(invocation ->
                "<html><head><style>.x{}</style></head><body>"
                        + invocation.getArgument(1) + "</body></html>");
        stubTemplates(template(1, "三联单", true, "2026-10-01T10:00:00", """
                {"copies":[
                  {"name":"客户联","label":"客户联（白）"},
                  {"name":"存根联","label":"存根联（红）"}
                ]}
                """));

        DocumentPrintResult result = service.render("sale", 1L, null);

        verify(formatEngine, times(2)).renderToHtml(anyString(), anyString());
        assertEquals(1, count(result.getHtml(), "page-break-after:always"));
        assertTrue(result.getHtml().contains("客户联（白）"));
        assertTrue(result.getHtml().contains("存根联（红）"));
        assertEquals(List.of("客户联（白）", "存根联（红）"), result.getCopies());
        // 只保留一份完整文档头
        assertEquals(1, count(result.getHtml(), "<html>"));
    }

    @Test
    @DisplayName("未配置 copies：保持单联，不注入 copyName")
    void singleCopyUnchanged() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(template(1, "单联", true, "2026-10-01T10:00:00", "{}"));

        DocumentPrintResult result = service.render("sale", 1L, null);

        verify(formatEngine, times(1)).renderToHtml(anyString(), anyString());
        assertEquals(0, count(result.getHtml(), "page-break-after"));
        assertNull(result.getCopies());
        assertFalse(renderAndCaptureData().containsKey("copyName"));
    }

    // ── C. 汇总打印 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("打印设置开关：属性商品汇总替换 items 并暴露 summaryItems")
    void summaryByConfigSwitch() throws Exception {
        Map<String, Object> data = baseData();
        data.put("items", new ArrayList<>(List.of(
                item("lineNo", 1, "productId", 1L, "lineAttribute", "红",
                        "quantity", new BigDecimal("1"), "amount", new BigDecimal("10")),
                item("lineNo", 2, "productId", 1L, "lineAttribute", "红",
                        "quantity", new BigDecimal("2"), "amount", new BigDecimal("20")))));
        stubProvider(data);
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(1, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(template(1, "属性汇总", true, "2026-10-01T10:00:00", "{}"));

        service.render("sale", 1L, null);

        Map<String, Object> rendered = renderAndCaptureData();
        assertEquals(1, items(rendered).size());
        // JSON 反序列化后数字是 Integer，按数值比较
        assertEquals(3, ((Number) items(rendered).get(0).get("quantity")).intValue());
        assertEquals(30, ((Number) items(rendered).get(0).get("amount")).intValue());
        assertNotNull(rendered.get("summaryItems"));
    }

    @Test
    @DisplayName("模板 summarize 优先于打印设置：模板指定 PRODUCT_ATTR 时即使开关关闭也汇总")
    void templateSummaryOverridesConfig() throws Exception {
        Map<String, Object> data = baseData();
        data.put("items", new ArrayList<>(List.of(
                item("productId", 1L, "lineAttribute", "红", "quantity", 1),
                item("productId", 1L, "lineAttribute", "红", "quantity", 2))));
        stubProvider(data);
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(template(1, "属性汇总", true, "2026-10-01T10:00:00",
                "{\"summarize\":{\"mode\":\"PRODUCT_ATTR\"}}"));

        service.render("sale", 1L, null);

        assertEquals(1, items(renderAndCaptureData()).size());
    }

    @Test
    @DisplayName("模板显式 NONE：即使打印设置开关打开也不汇总")
    void templateNoneOverridesConfig() throws Exception {
        Map<String, Object> data = baseData();
        data.put("items", new ArrayList<>(List.of(
                item("productId", 1L, "lineAttribute", "红", "quantity", 1),
                item("productId", 1L, "lineAttribute", "红", "quantity", 2))));
        stubProvider(data);
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(1, 0));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(template(1, "不汇总", true, "2026-10-01T10:00:00",
                "{\"summarize\":{\"mode\":\"NONE\"}}"));

        service.render("sale", 1L, null);

        Map<String, Object> rendered = renderAndCaptureData();
        assertEquals(2, items(rendered).size());
        assertNull(rendered.get("summaryItems"));
    }

    @Test
    @DisplayName("汇总开启但明细为空：正常渲染，不抛异常")
    void summaryWithEmptyItems() throws Exception {
        stubProvider(baseData());
        when(printConfigService.getOrCreate(any(), any())).thenReturn(config(0, 1));
        when(formatEngine.renderToHtml(anyString(), anyString())).thenReturn("<html><body>x</body></html>");
        stubTemplates(template(1, "批次汇总", true, "2026-10-01T10:00:00", "{}"));

        DocumentPrintResult result = service.render("sale", 1L, null);

        assertEquals("<html><body>x</body></html>", result.getHtml());
        assertTrue(items(renderAndCaptureData()).isEmpty());
    }
}
