package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.PrintTemplateSeedRow;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.PrintTemplateSeedMapper;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 打印模板种子服务测试（纯内存 Fake Mapper，不连数据库）。
 *
 * <p>覆盖：幂等、overwrite 语义、默认标记、租户隔离、覆盖统计、pageCode 过滤。</p>
 */
@DisplayName("打印模板种子服务")
class PrintTemplateSeedServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private FakeSeedMapper mapper;
    private PrintTemplateSeedCatalog catalog;
    private PrintTemplateSeedService service;
    private List<PrintTemplateSeedCatalog.BuiltinSpec> specs;

    @BeforeEach
    void setUp() {
        mapper = new FakeSeedMapper();
        specs = new ArrayList<>();
        catalog = new PrintTemplateSeedCatalog(objectMapper) {
            @Override
            public List<BuiltinSpec> getSpecs() {
                return specs;
            }
        };
        service = new PrintTemplateSeedService(catalog, mapper, objectMapper);
    }

    private PrintTemplateSeedCatalog.BuiltinSpec spec(String name, String pageCode) {
        return spec(name, pageCode, null, null);
    }

    private PrintTemplateSeedCatalog.BuiltinSpec spec(String name, String pageCode,
                                                       String scene, String mode) {
        try {
            JsonNode json = objectMapper.readTree("""
                    {"version":2,"paperSize":"A4","sections":{
                      "pageHeader":{"items":[{"type":"label","content":"%s"}]},
                      "items":{"columns":[{"header":"商品","field":"productName"}]}}}
                    """.formatted(name));
            return new PrintTemplateSeedCatalog.BuiltinSpec(
                    name, name, "biz", "单据", "docNo", List.of(pageCode),
                    List.of(), List.of(), null, List.of(), List.of(), json,
                    scene, mode, null, null, null, null, null, null, null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("重复执行幂等：第二次全部跳过，不重复插入")
    void testIdempotent() {
        specs.add(spec("模板A", "sale/order"));

        PrintTemplateSeedService.SeedReport first = service.seedForTenant(1L);
        PrintTemplateSeedService.SeedReport second = service.seedForTenant(1L);

        assertEquals(1, first.inserted());
        assertEquals(0, second.inserted());
        assertEquals(1, second.skipped());
        assertEquals(1, mapper.all().size());
    }

    @Test
    @DisplayName("overwrite=false 保留原内容；overwrite=true 覆盖内容且不改 status")
    void testOverwrite() {
        specs.add(spec("模板A", "sale/order"));
        service.seedForTenant(1L);

        SysPrintTemplate row = mapper.find(1L, "sale/order", "模板A");
        assertNotNull(row);
        row.setTemplateJson("{\"old\":true}");
        row.setStatus("DRAFT");
        int oldVersion = row.getVersion();

        // 不覆盖 → 保持旧内容
        service.seed(1L, false, "sale/order");
        assertEquals("{\"old\":true}", row.getTemplateJson());

        // 覆盖 → 内容更新，但状态仍是用户改过的 DRAFT
        service.seed(1L, true, "sale/order");
        assertTrue(row.getTemplateJson().contains("sections"), "应写入新的模板 JSON");
        assertEquals("DRAFT", row.getStatus(), "overwrite 不得改变 status");
        assertEquals(oldVersion + 1, row.getVersion(), "每次覆盖应递增版本");
    }

    @Test
    @DisplayName("同一 page 多套模板：没有默认时只把第一套设为默认，重复执行不重复标记")
    void testDefaultMarking() {
        specs.add(spec("模板A", "sale/order"));
        specs.add(spec("模板B", "sale/order"));

        service.seedForTenant(1L);

        SysPrintTemplate a = mapper.find(1L, "sale/order", "模板A");
        SysPrintTemplate b = mapper.find(1L, "sale/order", "模板B");
        assertTrue(a.getIsDefault());
        assertFalse(b.getIsDefault(), "只允许一个默认模板");
        assertEquals(2, mapper.all().size(), "同一单据允许存在多套模板");

        service.seedForTenant(1L);
        assertTrue(a.getIsDefault());
        assertFalse(b.getIsDefault());
    }

    @Test
    @DisplayName("租户隔离：同名模板按 tenant_id 各存一份，统计互不影响")
    void testTenantIsolation() {
        specs.add(spec("模板A", "sale/order"));

        service.seedForTenant(1L);
        service.seedForTenant(2L);

        assertEquals(2, mapper.all().size(), "两个租户各一份");
        assertNotNull(mapper.find(1L, "sale/order", "模板A"));
        assertNotNull(mapper.find(2L, "sale/order", "模板A"));
        assertEquals(1L, mapper.find(1L, "sale/order", "模板A").getTenantId());
        assertEquals(2L, mapper.find(2L, "sale/order", "模板A").getTenantId());

        // 租户 2 多插一条，不应影响租户 1 的统计
        service.seed(2L, false, "sale/order");
        assertEquals(0, service.status(1L).get(0).missing());
        assertEquals(0, service.status(2L).get(0).missing());
    }

    @Test
    @DisplayName("状态统计：expected/seeded/missing 与缺失名单")
    void testStatus() {
        specs.add(spec("模板A", "sale/order"));
        specs.add(spec("模板B", "purchase/order"));

        service.seed(1L, false, "sale/order");

        List<PrintTemplateSeedService.SeedStatus> status = service.status(1L);
        assertEquals(2, status.size());

        PrintTemplateSeedService.SeedStatus sale = status.stream()
                .filter(s -> "sale/order".equals(s.pageCode())).findFirst().orElseThrow();
        assertEquals(1, sale.expected());
        assertEquals(1, sale.seeded());
        assertEquals(0, sale.missing());

        PrintTemplateSeedService.SeedStatus purchase = status.stream()
                .filter(s -> "purchase/order".equals(s.pageCode())).findFirst().orElseThrow();
        assertEquals(1, purchase.expected());
        assertEquals(0, purchase.seeded());
        assertEquals(1, purchase.missing());
        assertEquals(List.of("模板B"), purchase.missingTemplates());
    }

    @Test
    @DisplayName("pageCode 过滤：只处理指定页面")
    void testPageCodeFilter() {
        specs.add(spec("模板A", "sale/order"));
        specs.add(spec("模板B", "purchase/order"));

        service.seed(1L, false, "sale/order");

        assertEquals(1, mapper.all().size());
        assertNotNull(mapper.find(1L, "sale/order", "模板A"));
        assertEquals(null, mapper.find(1L, "purchase/order", "模板B"));
    }

    @Test
    @DisplayName("新插入模板状态为 PUBLISHED，场景 DOC / 模式 PAGE")
    void testInsertedMetadata() {
        specs.add(spec("模板A", "sale/order"));
        service.seedForTenant(1L);

        SysPrintTemplate row = mapper.find(1L, "sale/order", "模板A");
        assertEquals("PUBLISHED", row.getStatus());
        assertEquals(PrintTemplateScene.DOC, row.getScene());
        assertEquals(PrintTemplateScene.MODE_PAGE, row.getTemplateMode());
    }

    @Test
    @DisplayName("标签规格按 scene 落 LABEL 模板，与同 pageCode 的 DOC 模板并存")
    void testLabelSceneSeeding() {
        specs.add(spec("结果集模板（标准·v2）", "md:barcode"));
        specs.add(spec("商品条码（标签）", "md:barcode", "BARCODE", null));

        service.seedForTenant(1L);

        SysPrintTemplate doc = mapper.find(1L, "md:barcode", "结果集模板（标准·v2）");
        assertTrue(doc.getIsDefault());
        assertEquals(PrintTemplateScene.DOC, doc.getScene());

        SysPrintTemplate label =
                mapper.find(1L, "md:barcode", PrintTemplateScene.BARCODE, "商品条码（标签）");
        assertNotNull(label, "标签模板应按 pageCode + scene 独立落库");
        assertEquals(PrintTemplateScene.BARCODE, label.getScene());
        assertEquals(PrintTemplateScene.MODE_LABEL, label.getTemplateMode());
        assertTrue(label.getIsDefault(), "标签场景应有自己的默认模板");

        List<PrintTemplateSeedService.SeedStatus> status = service.status(1L);
        assertEquals(2, status.size(), "DOC 与标签场景各统计一条");
        assertTrue(status.stream().allMatch(s -> s.missing() == 0));
    }

    // ────────────────────────────────────────────────────────────────
    // 内存版 Mapper
    // ────────────────────────────────────────────────────────────────

    private static final class FakeSeedMapper implements PrintTemplateSeedMapper {

        private final Map<Long, Map<String, SysPrintTemplate>> byTenant = new LinkedHashMap<>();
        private long seq = 1;

        private static String key(String pageCode, String scene, String name) {
            return pageCode + "|" + scene + "|" + name;
        }

        private Map<String, SysPrintTemplate> tenantRows(Long tenantId) {
            return byTenant.computeIfAbsent(tenantId, k -> new LinkedHashMap<>());
        }

        SysPrintTemplate find(Long tenantId, String pageCode, String name) {
            return find(tenantId, pageCode, PrintTemplateScene.DOC, name);
        }

        SysPrintTemplate find(Long tenantId, String pageCode, String scene, String name) {
            return tenantRows(tenantId).get(key(pageCode, scene, name));
        }

        List<SysPrintTemplate> all() {
            List<SysPrintTemplate> list = new ArrayList<>();
            byTenant.values().forEach(m -> list.addAll(m.values()));
            return list;
        }

        @Override
        public SysPrintTemplate selectTemplate(Long tenantId, String pageCode, String scene, String templateName) {
            return tenantRows(tenantId).get(key(pageCode, scene, templateName));
        }

        @Override
        public int countDefault(Long tenantId, String pageCode, String scene) {
            return (int) tenantRows(tenantId).values().stream()
                    .filter(t -> pageCode.equals(t.getPageCode()))
                    .filter(t -> scene.equals(t.getScene()))
                    .filter(t -> Boolean.TRUE.equals(t.getIsDefault()))
                    .count();
        }

        @Override
        public List<PrintTemplateSeedRow> selectSeeded(Long tenantId) {
            List<PrintTemplateSeedRow> rows = new ArrayList<>();
            for (SysPrintTemplate t : tenantRows(tenantId).values()) {
                PrintTemplateSeedRow row = new PrintTemplateSeedRow();
                row.setPageCode(t.getPageCode());
                row.setScene(t.getScene());
                row.setTemplateName(t.getTemplateName());
                rows.add(row);
            }
            return rows;
        }

        @Override
        public int insertTemplate(SysPrintTemplate template) {
            template.setTemplateId(seq++);
            tenantRows(template.getTenantId()).put(
                    key(template.getPageCode(), template.getScene(), template.getTemplateName()), template);
            return 1;
        }

        @Override
        public int updateTemplateContent(SysPrintTemplate template) {
            SysPrintTemplate existing = tenantRows(template.getTenantId())
                    .get(key(template.getPageCode(), template.getScene(), template.getTemplateName()));
            if (existing == null) {
                return 0;
            }
            existing.setTemplateJson(template.getTemplateJson());
            existing.setPaperSize(template.getPaperSize());
            existing.setPaperWidth(template.getPaperWidth());
            existing.setPaperHeight(template.getPaperHeight());
            existing.setMarginTop(template.getMarginTop());
            existing.setMarginBottom(template.getMarginBottom());
            existing.setMarginLeft(template.getMarginLeft());
            existing.setMarginRight(template.getMarginRight());
            existing.setVersion(existing.getVersion() + 1);
            return 1;
        }

        @Override
        public int markDefault(Long tenantId, Long templateId) {
            for (SysPrintTemplate t : tenantRows(tenantId).values()) {
                if (templateId.equals(t.getTemplateId())) {
                    t.setIsDefault(Boolean.TRUE);
                    return 1;
                }
            }
            return 0;
        }
    }
}
