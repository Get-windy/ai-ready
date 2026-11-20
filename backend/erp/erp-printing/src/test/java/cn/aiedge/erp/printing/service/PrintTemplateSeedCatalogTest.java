package cn.aiedge.erp.printing.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置模板资源完整性测试。
 *
 * <p>防止「资源漏打包 / 生成时截断 / 规格缺失」在租户初始化时才暴露：
 * 这里直接读 classpath 的 builtin-templates.json，校验套数、页面编码与模板正文结构。</p>
 *
 * <p>目录口径（2026-11-19 Wave 0）：系统租户的 179 套标准 v2 模板整体提升为内置目录，
 * 另补 purchase-inquiry 与 6 个标签场景；旧 50 套历史路由规格已下线。</p>
 */
@DisplayName("内置打印模板资源")
class PrintTemplateSeedCatalogTest {

    private static final Set<String> LABEL_SCENES = Set.of(
            "BOX", "LOGISTICS", "BARCODE", "COMBO_BARCODE", "BATCH_BARCODE", "LOCATION_BARCODE");

    @Test
    @DisplayName("目录覆盖 179 套单据/结果集模板 + 缺失编码 + 6 个标签场景")
    void testCatalogIntegrity() {
        PrintTemplateSeedCatalog catalog = new PrintTemplateSeedCatalog(new ObjectMapper());
        List<PrintTemplateSeedCatalog.BuiltinSpec> specs = catalog.getSpecs();

        assertTrue(specs.size() >= 180,
                "内置模板套数应覆盖系统租户的 179 套标准 v2，并补上缺失编码，实际: " + specs.size());
        assertTrue(catalog.getScene() != null && !catalog.getScene().isBlank(),
                "目录根场景不能为空");

        Set<String> pageCodes = new HashSet<>();
        Set<String> uniqueKeys = new HashSet<>();
        Set<String> labelScenes = new HashSet<>();
        int labelCount = 0;

        for (PrintTemplateSeedCatalog.BuiltinSpec spec : specs) {
            assertFalse(spec.name() == null || spec.name().isBlank(), "模板名不能为空");
            assertTrue(spec.pageCodes() != null && !spec.pageCodes().isEmpty(),
                    "每套规格至少绑定一个 pageCode: " + spec.name());
            assertTrue(spec.templateJson() != null, "templateJson 不能为空: " + spec.name());

            boolean label = spec.scene() != null && LABEL_SCENES.contains(spec.scene());
            if (label) {
                labelCount++;
                labelScenes.add(spec.scene());
                assertTrue(spec.templateJson().has("components"),
                        "标签模板必须是绝对坐标 components 结构: " + spec.name());
                assertTrue(spec.templateJson().path("paperSize").asText().equals("CUSTOM"),
                        "标签模板纸型必须是 CUSTOM: " + spec.name());
                assertTrue(spec.paperWidth() != null && spec.paperHeight() != null,
                        "标签模板必须给出毫米宽高: " + spec.name());
            } else {
                assertTrue(spec.templateJson().has("sections"),
                        "单据/结果集模板必须是最终 sections 结构: " + spec.name());
            }

            for (String pageCode : spec.pageCodes()) {
                pageCodes.add(pageCode);
                String key = pageCode + "|" + (spec.scene() == null ? "DOC" : spec.scene())
                        + "|" + spec.name();
                assertTrue(uniqueKeys.add(key), "同一 pageCode + scene 下模板名必须唯一: " + key);
            }
        }

        assertEquals(6, labelCount, "六个标签场景各一套");
        assertEquals(LABEL_SCENES, labelScenes);

        // 当前前端实际使用的核心编码
        assertTrue(pageCodes.contains("sale"));
        assertTrue(pageCodes.contains("purchase"));
        assertTrue(pageCodes.contains("md:barcode"));
        assertTrue(pageCodes.contains("erp-shipment"), "销售发货标签页缺失");
        assertTrue(pageCodes.contains("erp:batch"), "批次标签页缺失");
        assertTrue(pageCodes.contains("purchase-inquiry"), "采购询价单缺失");
    }
}
