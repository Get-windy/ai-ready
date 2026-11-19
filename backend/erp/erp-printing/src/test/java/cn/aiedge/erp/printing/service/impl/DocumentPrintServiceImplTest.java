/**
 * 单据打印服务：字段清单（设计器字段选择的数据来源）。
 *
 * 纯 Mockito。这里钉两点：字段名与类型怎么从采样数据包里取出来，
 * 以及**采样的真实值绝不出现在返回结果里**——采样可能取到任意租户的单据。
 */
package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.erp.printing.engine.FormatEngine;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintConfigService;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.spi.PrintDataProviderRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("单据打印服务：字段清单")
class DocumentPrintServiceImplTest {

    @Mock
    private PrintDataProviderRegistry providerRegistry;

    @Mock
    private SysPrintTemplateMapper templateMapper;

    @Mock
    private PrintConfigService printConfigService;

    @Mock
    private FormatEngine formatEngine;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private PrintTemplateSeedService templateSeedService;

    @InjectMocks
    private DocumentPrintServiceImpl service;

    @SuppressWarnings("unchecked")
    private Map<String, Object> fieldNamed(Map<String, Object> result, String key, String name) {
        List<Map<String, Object>> list = (List<Map<String, Object>>) result.get(key);
        return list.stream().filter(f -> name.equals(f.get("field"))).findFirst().orElse(Map.of());
    }

    @Test
    @DisplayName("取到样例：单据头与明细字段分别列出，且类型正确")
    void listsHeadAndItemFields() {
        PrintDataProvider provider = mock(PrintDataProvider.class);
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("orderNo", "SO-2026-0001");
        sample.put("billAmount", new BigDecimal("12.30"));
        sample.put("urgent", true);
        sample.put("items", List.of(Map.of("productName", "商品甲", "quantity", 2)));
        when(providerRegistry.supports("sale.order")).thenReturn(true);
        when(providerRegistry.require("sale.order")).thenReturn(provider);
        when(provider.sample()).thenReturn(sample);

        Map<String, Object> result = service.pageFields("sale.order");

        assertEquals(true, result.get("supported"));
        assertEquals(true, result.get("sampled"));
        assertEquals("string", fieldNamed(result, "fields", "orderNo").get("type"));
        assertEquals("number", fieldNamed(result, "fields", "billAmount").get("type"));
        assertEquals("boolean", fieldNamed(result, "fields", "urgent").get("type"));
        // items 是明细容器，不出现在单据头字段里
        assertTrue(fieldNamed(result, "fields", "items").isEmpty());
        assertEquals("string", fieldNamed(result, "itemFields", "productName").get("type"));
        assertEquals("number", fieldNamed(result, "itemFields", "quantity").get("type"));
    }

    @Test
    @DisplayName("采样里的真实值不下发（采样可能来自任意租户）")
    void neverExposesSampleValues() throws Exception {
        PrintDataProvider provider = mock(PrintDataProvider.class);
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("customerName", "张三");
        sample.put("customerPhone", "13800000000");
        sample.put("items", List.of(Map.of("productName", "商品甲")));
        when(providerRegistry.supports("sale.order")).thenReturn(true);
        when(providerRegistry.require("sale.order")).thenReturn(provider);
        when(provider.sample()).thenReturn(sample);

        Map<String, Object> result = service.pageFields("sale.order");

        String json = new ObjectMapper().writeValueAsString(result);
        assertFalse(json.contains("张三"), "字段清单里不应带出客户姓名");
        assertFalse(json.contains("13800000000"), "字段清单里不应带出手机号");
        assertFalse(json.contains("商品甲"), "字段清单里不应带出商品名");
    }

    @Test
    @DisplayName("页面没有装配器 / 取不到样例：返回空清单，不抛异常")
    void emptyWhenUnavailable() {
        when(providerRegistry.supports("unknown")).thenReturn(false);

        Map<String, Object> result = service.pageFields("unknown");

        assertEquals(false, result.get("supported"));
        assertEquals(false, result.get("sampled"));
        assertTrue(((List<?>) result.get("fields")).isEmpty());
        assertTrue(((List<?>) result.get("itemFields")).isEmpty());

        PrintDataProvider provider = mock(PrintDataProvider.class);
        when(providerRegistry.supports("sale.order")).thenReturn(true);
        when(providerRegistry.require("sale.order")).thenReturn(provider);
        when(provider.sample()).thenReturn(null);

        Map<String, Object> empty = service.pageFields("sale.order");
        assertEquals(true, empty.get("supported"));
        assertEquals(false, empty.get("sampled"));
        assertTrue(((List<?>) empty.get("fields")).isEmpty());
    }
}
