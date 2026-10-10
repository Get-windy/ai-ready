package cn.aiedge.org;

import cn.aiedge.base.config.MyBatisPlusConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「需要组织维度」清单的**防漂移**测试（B7-2）。
 *
 * <p>组织维度有两处必然的清单：① 运行时判据 {@link MyBatisPlusConfig#isOrgDimensionTable(String)}
 * （单一来源，拦截器与单测共用）；② 迁移 V11.622.0 里 `ALTER TABLE ... ADD COLUMN org_id`
 * 的 DDL 表名（DDL 无法用 Java 常量生成，只能枚举）。两处若失配，后果是：
 * 迁移加了列但判据漏登记 ⇒ 该表**永远不参与组织过滤**（静默失效）；或判据登记了迁移没加列的表
 * ⇒ 上下文一开就报「字段 org_id 不存在」。</p>
 *
 * <p>因此这里直接**读迁移文件**、抽出它加 org_id 的表名，逐个断言生产判据认它 —— 迁移是事实来源，
 * 判据必须跟上。这是防漂移，不是自证（判据本身的行为由 core-base 的拦截器单测钉）。</p>
 */
@DisplayName("组织维度清单防漂移（B7-2）")
class OrgDimensionTableDriftTest {

    /** 批 1 落表范围：销售 + 库存 + 零售三类头表，共 17 张。 */
    private static final int EXPECTED_TABLE_COUNT = 17;

    private static final String MIGRATION =
            "/db/migration/V11.622.0__Add_Org_Id_To_Sales_Stock_Retail_Head_Tables.sql";

    private static final Pattern ADD_ORG_ID = Pattern.compile(
            "(?im)^\\s*ALTER\\s+TABLE\\s+(\\w+)\\s+ADD\\s+COLUMN\\s+IF\\s+NOT\\s+EXISTS\\s+org_id\\b");

    @Test
    @DisplayName("迁移里加 org_id 的每张表，生产判据都必须认它；张数恰为 18")
    void everyMigrationTableIsRecognisedByJudge() throws Exception {
        Set<String> fromMigration = tablesWithOrgIdFromMigration();

        assertEquals(EXPECTED_TABLE_COUNT, fromMigration.size(),
                "迁移加 org_id 的表数变了（批 1 应为 " + EXPECTED_TABLE_COUNT + "），实际=" + fromMigration);

        for (String table : fromMigration) {
            assertTrue(MyBatisPlusConfig.isOrgDimensionTable(table),
                    "迁移给 " + table + " 加了 org_id，但 isOrgDimensionTable 未登记 —— 该表永远不会被组织过滤");
        }
    }

    @Test
    @DisplayName("明细表与无关表不得进入组织维度（只落头表）")
    void detailAndUnrelatedTablesAreNotDimension() {
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("erp_sale_order_item"), "销售明细表不应有组织维度");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("erp_sale_outbound_item"), "出库明细表不应有组织维度");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("erp_retail_order_item"), "零售明细表不应有组织维度");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("erp_stock_in_item"), "入库明细表不应有组织维度");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("biz_party"), "往来单位主档不按组织隔离");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable("sys_org"), "组织主数据本身不是组织维度表");
        assertFalse(MyBatisPlusConfig.isOrgDimensionTable(null), "null 表名不得判为组织维度");
    }

    /** 从迁移脚本抽出所有「ADD COLUMN ... org_id」的表名（小写、去重、保序）。 */
    private Set<String> tablesWithOrgIdFromMigration() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(MIGRATION)) {
            assertNotNull(in, "找不到迁移文件：" + MIGRATION);
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Set<String> tables = new LinkedHashSet<>();
            Matcher matcher = ADD_ORG_ID.matcher(sql);
            while (matcher.find()) {
                tables.add(matcher.group(1).toLowerCase());
            }
            return tables;
        }
    }
}
