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
 * 这里直接读 classpath 的 builtin-templates.json，校验套数、页面编码与最终 sections JSON。</p>
 */
@DisplayName("内置打印模板资源")
class PrintTemplateSeedCatalogTest {

    @Test
    @DisplayName("48 套规格全部可解析，且每套都带最终 sections 模板")
    void testCatalogIntegrity() {
        PrintTemplateSeedCatalog catalog = new PrintTemplateSeedCatalog(new ObjectMapper());
        List<PrintTemplateSeedCatalog.BuiltinSpec> specs = catalog.getSpecs();

        // 前端 seed-templates.ts 实际包含 48 个规格对象（任务描述的 49 为旧口径）
        assertEquals(48, specs.size(), "内置模板套数应与前端规格一致");

        Set<String> pageCodes = new HashSet<>();
        Set<String> uniqueKeys = new HashSet<>();
        int templateCount = 0;

        for (PrintTemplateSeedCatalog.BuiltinSpec spec : specs) {
            assertFalse(spec.name() == null || spec.name().isBlank(), "模板名不能为空");
            assertTrue(spec.pageCodes() != null && !spec.pageCodes().isEmpty(),
                    "每套规格至少绑定一个 pageCode: " + spec.name());
            assertTrue(spec.templateJson() != null && spec.templateJson().has("sections"),
                    "templateJson 必须是最终 sections 结构: " + spec.name());

            for (String pageCode : spec.pageCodes()) {
                templateCount++;
                pageCodes.add(pageCode);
                String key = pageCode + "|" + spec.name();
                assertTrue(uniqueKeys.add(key), "同一 pageCode 下模板名必须唯一: " + key);
            }
        }

        assertTrue(templateCount >= 48, "一个 pageCode 一套模板，总数不应少于规格数");
        // 多种业务共用同一个 pageCode（如 erp/sale、finance/receivable）→ 天然支持「一个单据多套模板」
        assertTrue(uniqueKeys.size() > pageCodes.size(), "应存在同一单据的多套内置模板");
        assertTrue(pageCodes.contains("sale/order"));
        assertTrue(pageCodes.contains("purchase/order"));
        assertTrue(pageCodes.contains("erp/mall/order"));
    }
}
