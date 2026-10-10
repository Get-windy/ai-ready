package cn.aiedge.base.config;

import cn.aiedge.base.org.OrgContextHolder;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 组织维度拦截器（B7-2）的 SQL 注入口径单测。
 *
 * <p><b>要钉死的四条</b>：</p>
 * <ol>
 *   <li>无组织上下文 ⇒ **不注入**任何 {@code org_id} 条件（= 与改造前逐字一致，可灰度）；</li>
 *   <li>有上下文 ⇒ 注入 {@code org_id = ?}，且**租户条件仍在**（先租户、后组织）；</li>
 *   <li>不在「需要组织维度」清单内的表（含销售明细表）⇒ 不注入；</li>
 *   <li>写路径（INSERT）⇒ **不注入** org_id（org_id 取自单据头，绝不由上下文盖章）。</li>
 * </ol>
 *
 * <p>直接调用生产类的 protected {@code processSelect/processUpdate/processDelete/processInsert}
 * （测试与目标类同包），并用 {@link MyBatisPlusConfig} 暴露的**生产 handler 工厂**构造拦截器 ——
 * 因此测的是生产那份清单与判据，不是测试里另写一套（避免自证式断言）。</p>
 *
 * <p>纯 JSqlParser 解析 + 断言 SQL 片段：不起 Spring、不连库。</p>
 */
@DisplayName("组织维度拦截器（B7-2）")
class OrgLineInterceptorTest {

    /** 销售订单：在白名单内。 */
    private static final String SALE_ORDER = "erp_sale_order";
    /** 销售订单明细：**不在**白名单内（明细不落组织维度）。 */
    private static final String SALE_ORDER_ITEM = "erp_sale_order_item";
    /** 往来单位：普通业务表，不在白名单内。 */
    private static final String BIZ_PARTY = "biz_party";

    private static final long TENANT = 1L;
    private static final long ORG = 5L;

    private AiReadyTenantLineInnerInterceptor tenantInterceptor;
    private OrgLineInnerInterceptor orgInterceptor;

    @BeforeEach
    void setUp() {
        // 用生产 handler 工厂（同一份清单/判据），而非测试自造
        tenantInterceptor = new AiReadyTenantLineInnerInterceptor(MyBatisPlusConfig.tenantLineHandler());
        orgInterceptor = new OrgLineInnerInterceptor(MyBatisPlusConfig.orgLineHandler());
    }

    @AfterEach
    void tearDown() {
        // ThreadLocal 必须清，否则渗到下一个用例
        OrgContextHolder.clear();
        MyBatisPlusConfig.clearTempTenantId();
    }

    @Test
    @DisplayName("① 无组织上下文 ⇒ 一个 org_id 条件都不注入（旧行为不变）")
    void noOrgContextInjectsNothing() throws Exception {
        MyBatisPlusConfig.setTempTenantId(TENANT);
        OrgContextHolder.clear();

        String out = runSelect("SELECT id, order_no FROM erp_sale_order WHERE status = 0");

        assertTrue(normalize(out).contains("tenant_id = " + TENANT),
                "租户条件应仍在，实际 SQL=" + out);
        assertFalse(normalize(out).contains("org_id"),
                "无组织上下文却注入了 org_id 条件，实际 SQL=" + out);
    }

    @Test
    @DisplayName("② 有组织上下文 ⇒ 注入 org_id = 5，且租户条件仍在（先租户后组织）")
    void orgContextInjectsOrgAndKeepsTenant() throws Exception {
        MyBatisPlusConfig.setTempTenantId(TENANT);
        OrgContextHolder.set(ORG);

        String out = runSelect("SELECT id, order_no FROM erp_sale_order WHERE status = 0");

        assertTrue(normalize(out).contains("org_id = " + ORG),
                "有组织上下文却没注入 org_id，实际 SQL=" + out);
        assertTrue(normalize(out).contains("tenant_id = " + TENANT),
                "组织条件把租户条件挤掉了 —— 违反先租户后组织，实际 SQL=" + out);
    }

    @Test
    @DisplayName("③ 清单外的表（含销售明细）⇒ 不注入 org_id，即便上下文存在")
    void nonDimensionTableIsNotInjected() throws Exception {
        MyBatisPlusConfig.setTempTenantId(TENANT);
        OrgContextHolder.set(ORG);

        String itemSql = runSelect("SELECT id FROM " + SALE_ORDER_ITEM + " WHERE order_id = 1");
        String partySql = runSelect("SELECT id FROM " + BIZ_PARTY + " WHERE deleted = 0");

        assertFalse(normalize(itemSql).contains("org_id"),
                "销售明细表不应有组织维度注入，实际 SQL=" + itemSql);
        assertFalse(normalize(partySql).contains("org_id"),
                "清单外业务表不应有组织维度注入，实际 SQL=" + partySql);
        // 租户维度对这两张表照旧（它们都在租户隔离范围内）
        assertTrue(normalize(itemSql).contains("tenant_id = " + TENANT));
        assertTrue(normalize(partySql).contains("tenant_id = " + TENANT));
    }

    @Test
    @DisplayName("④ 写路径：INSERT 不被注入 org_id（落库值取自单据头，非上下文）")
    void insertDoesNotStampOrgFromContext() throws Exception {
        MyBatisPlusConfig.setTempTenantId(TENANT);
        OrgContextHolder.set(ORG);

        // 未带 org_id 列的插入：上下文存在也不得补列
        String plain = runInsert("INSERT INTO erp_sale_order (order_no, status) VALUES ('SO-1', 0)");
        assertEquals(0, countOccurrences(normalize(plain), "org_id"),
                "INSERT 被上下文补了 org_id 列，实际 SQL=" + plain);

        // 已带 org_id 列的插入（单据头显式给了组织）：不得被上下文再注入一次
        String withOrg = runInsert("INSERT INTO erp_sale_order (order_no, org_id) VALUES ('SO-2', 7)");
        assertEquals(1, countOccurrences(normalize(withOrg), "org_id"),
                "INSERT 里 org_id 被重复注入（上下文覆盖了单据头），实际 SQL=" + withOrg);
        assertTrue(normalize(withOrg).contains("org_id"),
                "单据头带的 org_id 列不应被移除，实际 SQL=" + withOrg);
    }

    @Test
    @DisplayName("③b UPDATE/DELETE 也按同一清单收敛（组织上下文存在时）")
    void updateAndDeleteRespectDimensionList() throws Exception {
        MyBatisPlusConfig.setTempTenantId(TENANT);
        OrgContextHolder.set(ORG);

        Update update = (Update) CCJSqlParserUtil.parse("UPDATE erp_sale_order SET status = 1 WHERE id = 9");
        orgInterceptor.processUpdate(update, 0, update.toString(), null);
        assertTrue(normalize(update.toString()).contains("org_id = " + ORG),
                "白名单表的 UPDATE 应带组织条件，实际 SQL=" + update);

        Delete delete = (Delete) CCJSqlParserUtil.parse("DELETE FROM erp_sale_order_item WHERE order_id = 9");
        orgInterceptor.processDelete(delete, 0, delete.toString(), null);
        assertFalse(normalize(delete.toString()).contains("org_id"),
                "清单外表的 DELETE 不应带组织条件，实际 SQL=" + delete);
    }

    // ────────────────────────── helpers ──────────────────────────

    /** 依次过「租户插件 → 组织插件」，返回最终 SQL（与生产链同序）。 */
    private String runSelect(String sql) throws Exception {
        Select select = (Select) CCJSqlParserUtil.parse(sql);
        tenantInterceptor.processSelect(select, 0, sql, null);
        orgInterceptor.processSelect(select, 0, sql, null);
        return select.toString();
    }

    /** 只过组织插件（写路径不经过调用方的租户拦截口径，这里只验组织不注入）。 */
    private String runInsert(String sql) throws Exception {
        Insert insert = (Insert) CCJSqlParserUtil.parse(sql);
        orgInterceptor.processInsert(insert, 0, sql, null);
        return insert.toString();
    }

    /** 折叠空白，避免断言被 JSqlParser 的换行/多空格格式影响。 */
    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").trim();
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int idx = text.indexOf(token);
        while (idx >= 0) {
            count++;
            idx = text.indexOf(token, idx + token.length());
        }
        return count;
    }
}
