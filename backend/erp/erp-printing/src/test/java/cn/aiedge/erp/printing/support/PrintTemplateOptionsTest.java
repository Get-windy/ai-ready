package cn.aiedge.erp.printing.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模板顶层选项解析：routing / copies / summarize。
 */
@DisplayName("模板顶层选项解析")
class PrintTemplateOptionsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("无 routing 的模板：routingConfigured=false，视为无条件模板")
    void noRouting() throws Exception {
        PrintTemplateOptions options = PrintTemplateOptions.parse("{\"sections\":{}}", objectMapper);
        assertFalse(options.isRoutingConfigured());
        assertNull(options.getRoutingRule());
        assertTrue(options.getCopies().isEmpty());
        assertNull(options.getSummarizeMode());
    }

    @Test
    @DisplayName("routing 配置存在即标记；非法配置保持 configured=true 但规则为空（按不命中）")
    void routingConfiguredButInvalid() throws Exception {
        PrintTemplateOptions valid = PrintTemplateOptions.parse(
                "{\"routing\":{\"match\":\"all\",\"conditions\":[{\"field\":\"customerId\",\"op\":\"eq\",\"value\":1}]}}",
                objectMapper);
        assertTrue(valid.isRoutingConfigured());
        assertTrue(TemplateRouting.matches(valid.getRoutingRule(), Map.of("customerId", 1)));

        PrintTemplateOptions invalid = PrintTemplateOptions.parse(
                "{\"routing\":{\"conditions\":[{\"field\":\"x\",\"op\":\"like\",\"value\":1}]}}",
                objectMapper);
        assertTrue(invalid.isRoutingConfigured());
        assertNull(invalid.getRoutingRule());
        assertFalse(TemplateRouting.matches(invalid.getRoutingRule(), Map.of("x", 1)));
    }

    @Test
    @DisplayName("copies：按顺序解析 name/label，缺 label 回落 name，全空的联次跳过")
    void copies() throws Exception {
        PrintTemplateOptions options = PrintTemplateOptions.parse("""
                {"copies":[
                  {"name":"客户联","label":"客户联（白）"},
                  {"name":"存根联"},
                  {"label":"财务联"},
                  {}
                ]}
                """, objectMapper);

        List<PrintTemplateOptions.CopySpec> copies = options.getCopies();
        assertEquals(3, copies.size());
        assertEquals("客户联", copies.get(0).getName());
        assertEquals("客户联（白）", copies.get(0).getLabel());
        assertEquals("客户联（白）", copies.get(0).displayName());
        assertEquals("存根联", copies.get(1).displayName());
        assertEquals("财务联", copies.get(2).displayName());
    }

    @Test
    @DisplayName("copies 不是数组 / 为空：按单联处理")
    void copiesEmptyOrInvalid() throws Exception {
        assertTrue(PrintTemplateOptions.parse("{\"copies\":[]}", objectMapper).getCopies().isEmpty());
        assertTrue(PrintTemplateOptions.parse("{\"copies\":\"客户联\"}", objectMapper).getCopies().isEmpty());
    }

    @Test
    @DisplayName("summarize.mode 统一大写；未知取值忽略")
    void summarizeMode() throws Exception {
        assertEquals("PRODUCT_ATTR", PrintTemplateOptions.parse(
                "{\"summarize\":{\"mode\":\"product_attr\"}}", objectMapper).getSummarizeMode());
        assertEquals("BATCH_EXPIRY", PrintTemplateOptions.parse(
                "{\"summarize\":{\"mode\":\"BATCH_EXPIRY\"}}", objectMapper).getSummarizeMode());
        assertEquals("NONE", PrintTemplateOptions.parse(
                "{\"summarize\":{\"mode\":\"none\"}}", objectMapper).getSummarizeMode());
        assertNull(PrintTemplateOptions.parse(
                "{\"summarize\":{\"mode\":\"BY_COLOR\"}}", objectMapper).getSummarizeMode());
        assertNull(PrintTemplateOptions.parse(
                "{\"summarize\":{}}", objectMapper).getSummarizeMode());
    }

    @Test
    @DisplayName("坏 JSON：降级为空选项，不抛异常")
    void invalidJsonFallsBack() {
        PrintTemplateOptions options = PrintTemplateOptions.parse("{not-json", objectMapper);
        assertFalse(options.isRoutingConfigured());
        assertTrue(options.getCopies().isEmpty());
        assertNull(options.getSummarizeMode());
    }
}
