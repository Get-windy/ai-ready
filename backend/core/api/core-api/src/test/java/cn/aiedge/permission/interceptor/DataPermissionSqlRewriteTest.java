package cn.aiedge.permission.interceptor;

import cn.aiedge.permission.service.PermissionService;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 数据权限的 SQL 重写测试。
 *
 * <p><b>为什么必须有它</b>：数据权限写错了既不会抛异常、也不会报错，只会**静默地**漏数据或多数据
 * ——「页面少了几条单」和「不该看的人看到了」都不会有任何信号。
 * 唯一能证明它按预期工作（或按预期放弃）的手段，就是断言重写后的 SQL 字符串。
 * 这是从隔壁 yudao 系项目学到的一条（他们用 {@code assertSql(sql, expected)} 覆盖了
 * JOIN / 子查询 / WITH AS 大量边界）。</p>
 *
 * <p>本测试不启动 Spring、不连数据库，秒级完成。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.21
 */
class DataPermissionSqlRewriteTest {

    // ══════════════ ① 主表解析：决定「这条 SQL 归不归数据权限管」 ══════════════

    @Test
    @DisplayName("单表查询：解析出主表名")
    void parsesSingleTable() {
        assertThat(DataPermissionInterceptor.extractMainTable(
                "SELECT id, name FROM erp_sale_order WHERE status = 1"))
                .isEqualTo("erp_sale_order");
    }

    @Test
    @DisplayName("带别名的单表查询：仍解析出真实表名")
    void parsesSingleTableWithAlias() {
        assertThat(DataPermissionInterceptor.extractMainTable(
                "SELECT o.id FROM erp_sale_order o WHERE o.status = 1"))
                .isEqualTo("erp_sale_order");
    }

    @Test
    @DisplayName("多表 JOIN：主动放弃（裸列名 dept_id 会歧义，宁可不注入）")
    void givesUpOnJoin() {
        assertThat(DataPermissionInterceptor.extractMainTable(
                "SELECT o.id FROM erp_sale_order o LEFT JOIN erp_customer c ON c.id = o.customer_id"))
                .as("显式 JOIN 必须放弃")
                .isNull();

        assertThat(DataPermissionInterceptor.extractMainTable(
                "SELECT o.id FROM erp_sale_order o, erp_customer c WHERE c.id = o.customer_id"))
                .as("隐式内连接（逗号）同样必须放弃")
                .isNull();
    }

    @Test
    @DisplayName("FROM 是子查询：解析不出主表，放弃（不误注入）")
    void givesUpOnSubQueryFrom() {
        assertThat(DataPermissionInterceptor.extractMainTable(
                "SELECT t.id FROM (SELECT id FROM erp_sale_order) t"))
                .isNull();
    }

    @Test
    @DisplayName("非 SELECT 语句：不处理")
    void ignoresNonSelect() {
        assertThat(DataPermissionInterceptor.extractMainTable(
                "UPDATE erp_sale_order SET status = 2")).isNull();
        assertThat(DataPermissionInterceptor.extractMainTable(
                "DELETE FROM erp_sale_order")).isNull();
        assertThat(DataPermissionInterceptor.extractMainTable(
                "INSERT INTO erp_sale_order (id) VALUES (1)")).isNull();
    }

    @Test
    @DisplayName("解析失败：不抛异常，返回 null（不能因为一条怪 SQL 就把请求打挂）")
    void toleratesBrokenSql() {
        assertThat(DataPermissionInterceptor.extractMainTable("this is not sql at all")).isNull();
        assertThat(DataPermissionInterceptor.extractMainTable("")).isNull();
        assertThat(DataPermissionInterceptor.extractMainTable("SELECT * FROM")).isNull();
    }

    // ══════════════ ② 注入效果：重写后的 SQL 必须真的带上条件 ══════════════

    @Test
    @DisplayName("原本没有 WHERE：注入后新增 WHERE dept_id = 1")
    void injectsWhereWhenAbsent() {
        String rewritten = rewrite("SELECT * FROM erp_sale_order", deptEquals(1L));

        assertThat(rewritten).containsIgnoringCase("dept_id = 1");
        assertThat(rewritten).containsIgnoringCase("erp_sale_order");
    }

    @Test
    @DisplayName("原本有 WHERE：以 AND 追加，原条件不丢（防把用户条件覆盖掉）")
    void appendsWithAnd() {
        String rewritten = rewrite("SELECT * FROM erp_sale_order WHERE status = 1", deptEquals(1L));

        assertThat(rewritten).containsIgnoringCase("status = 1");
        assertThat(rewritten).containsIgnoringCase("dept_id = 1");
        assertThat(rewritten).containsIgnoringCase("AND");
    }

    @Test
    @DisplayName("无权限哨兵：注入 null = null（恒假）——SQL 合法但查不出任何数据")
    void noDataSentinelIsInjected() {
        // 这正是「用户不属于任何部门」「该表没配规则」时应该走的分支：
        // 不能返回 null（那等于不加过滤 = 全量可见，fail-open）
        EqualsTo sentinel = new EqualsTo(new NullValue(), new NullValue());
        String rewritten = rewrite("SELECT * FROM erp_sale_order WHERE status = 1", sentinel);

        assertThat(rewritten).containsIgnoringCase("status = 1");
        assertThat(rewritten).containsIgnoringCase("null = null");
    }

    @Test
    @DisplayName("带 GROUP BY / ORDER BY 的查询：条件插在正确位置（不破坏语句结构）")
    void injectsBeforeGroupBy() {
        String rewritten = rewrite(
                "SELECT dept_id, COUNT(*) FROM erp_sale_order WHERE status = 1 GROUP BY dept_id ORDER BY dept_id",
                deptEquals(7L));

        assertThat(rewritten).containsIgnoringCase("dept_id = 7");
        assertThat(rewritten).containsIgnoringCase("GROUP BY");
        assertThat(rewritten).containsIgnoringCase("ORDER BY");
        // 条件必须在 GROUP BY 之前，否则 SQL 语法错误
        assertThat(rewritten.toUpperCase().indexOf("DEPT_ID = 7"))
                .isLessThan(rewritten.toUpperCase().indexOf("GROUP BY"));
    }

    // ══════════════ ③ JOIN 漏过：放弃注入必须可见（不能静默越权） ══════════════

    @Test
    @DisplayName("粗筛按整标识符匹配：sys_user_role 不应被误判成登记表 sys_user")
    void tokenMatchAvoidsSubstringFalsePositive() {
        assertThat(DataPermissionInterceptor.matchedEnabledTables(
                "select * from sys_user_role where role_id = 1", Set.of("sys_user")))
                .as("sys_user 是 sys_user_role 的子串，但整标识符匹配不应命中")
                .isEmpty();

        assertThat(DataPermissionInterceptor.matchedEnabledTables(
                "select * from sys_user u where u.id = 1", Set.of("sys_user")))
                .isEqualTo("sys_user");
    }

    @Test
    @DisplayName("登记表带 JOIN：不再放弃，注入限定到主表别名的条件（2026-10-14 收窄后）")
    void joinOverEnabledTableIsNowFiltered() throws Exception {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.getEnabledDataScopeTables()).thenReturn(Set.of("erp_sale_order"));
        when(permissionService.getCurrentUserId()).thenReturn(1L);
        when(permissionService.isSuperAdmin()).thenReturn(false);
        when(permissionService.getCurrentUserDataScope()).thenReturn(1);   // 1 = 本部门
        when(permissionService.getCurrentUserDeptId()).thenReturn(7L);

        DataPermissionInterceptor interceptor = new DataPermissionInterceptor(permissionService);
        BoundSql boundSql = new BoundSql(new Configuration(),
                "SELECT o.id FROM erp_sale_order o LEFT JOIN erp_customer c ON c.id = o.customer_id",
                List.of(), null);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("cn.aiedge.erp.mapper.SaleOrderMapper.selectJoinPage");

        interceptor.beforeQuery(null, ms, null, null, null, boundSql);

        assertThat(boundSql.getSql())
                .as("JOIN 查询必须把列名限定到主表别名，裸列名 dept_id 在多表下有歧义")
                .containsIgnoringCase("o.dept_id = 7");
        assertThat(boundSql.getSql())
                .as("绝不能限定到被 JOIN 的表上")
                .doesNotContainIgnoringCase("c.dept_id");
        assertThat(interceptor.warnedJoinSkipsSnapshot())
                .as("已经注入成功，就不该再有「放弃注入」的告警")
                .isEmpty();
    }

    @Test
    @DisplayName("登记表只是被 JOIN 进来、主表另有其人：仍放弃注入，但必须记录告警（可观测）")
    void registeredTableOnJoinSideIsStillSkipped() throws Exception {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.getEnabledDataScopeTables()).thenReturn(Set.of("erp_sale_order"));

        DataPermissionInterceptor interceptor = new DataPermissionInterceptor(permissionService);
        BoundSql boundSql = new BoundSql(new Configuration(),
                "SELECT c.id FROM erp_customer c LEFT JOIN erp_sale_order o ON o.customer_id = c.id",
                List.of(), null);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("cn.aiedge.erp.mapper.CustomerMapper.selectWithOrders");

        interceptor.beforeQuery(null, ms, null, null, null, boundSql);

        assertThat(interceptor.warnedJoinSkipsSnapshot())
                .as("主表不是登记表时过滤对象无法判定（限定主表会过滤错对象），"
                        + "只能放弃 —— 但放弃必须有告警，否则越权面不可见")
                .contains("cn.aiedge.erp.mapper.CustomerMapper.selectWithOrders|erp_sale_order");
        verify(permissionService, never()).getCurrentUserId();
    }

    @Test
    @DisplayName("extractScopeTarget：单表给 null 前缀（继续用裸列名，产物与历史逐字一致）")
    void scopeTargetSingleTableHasNoQualifier() {
        DataPermissionInterceptor.ScopeTarget single =
                DataPermissionInterceptor.extractScopeTarget("SELECT id FROM erp_sale_order WHERE status = 1");

        assertThat(single.table()).isEqualTo("erp_sale_order");
        assertThat(single.needsQualifier()).isFalse();
    }

    @Test
    @DisplayName("extractScopeTarget：带 JOIN 时用别名限定；无别名时退回表名")
    void scopeTargetJoinUsesAlias() {
        DataPermissionInterceptor.ScopeTarget aliased = DataPermissionInterceptor.extractScopeTarget(
                "SELECT o.id FROM erp_sale_order o LEFT JOIN erp_customer c ON c.id = o.customer_id");
        assertThat(aliased.table()).isEqualTo("erp_sale_order");
        assertThat(aliased.qualifier()).isEqualTo("o");

        DataPermissionInterceptor.ScopeTarget implicit = DataPermissionInterceptor.extractScopeTarget(
                "SELECT o.id FROM erp_sale_order o, erp_customer c WHERE c.id = o.customer_id");
        assertThat(implicit.qualifier())
                .as("逗号隐式连接同样带来列名歧义，同样要限定")
                .isEqualTo("o");

        DataPermissionInterceptor.ScopeTarget noAlias = DataPermissionInterceptor.extractScopeTarget(
                "SELECT id FROM erp_sale_order LEFT JOIN erp_customer "
                        + "ON erp_customer.id = erp_sale_order.customer_id");
        assertThat(noAlias.qualifier())
                .as("没有别名就只能用表名限定")
                .isEqualTo("erp_sale_order");
    }

    @Test
    @DisplayName("extractScopeTarget：FROM 子查询 / UNION / 非 SELECT 仍解析不出（不误注入）")
    void scopeTargetGivesUpOnUnresolvable() {
        assertThat(DataPermissionInterceptor.extractScopeTarget(
                "SELECT t.id FROM (SELECT id FROM erp_sale_order) t"))
                .as("FROM 是子查询：拿不到主表，不能猜")
                .isNull();

        assertThat(DataPermissionInterceptor.extractScopeTarget(
                "SELECT id FROM erp_sale_order UNION SELECT id FROM erp_other"))
                .as("UNION：每个分支的主表可能不同，不处理")
                .isNull();

        assertThat(DataPermissionInterceptor.extractScopeTarget(
                "UPDATE erp_sale_order SET status = 2"))
                .as("非 SELECT 语句")
                .isNull();
    }

    @Test
    @DisplayName("单一登记表查询：正常进入后续注入流程（对照，不做粗筛误伤）")
    void singleTableStillProceeds() throws Exception {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.getEnabledDataScopeTables()).thenReturn(Set.of("erp_sale_order"));
        // getCurrentUserId 返回 null ⇒ 后续注入整体跳过；本测试只证明它**没有**在解析阶段被拦掉
        when(permissionService.getCurrentUserId()).thenReturn(null);

        DataPermissionInterceptor interceptor = new DataPermissionInterceptor(permissionService);
        BoundSql boundSql = new BoundSql(new Configuration(),
                "SELECT * FROM erp_sale_order WHERE status = 1", List.of(), null);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("cn.aiedge.erp.mapper.SaleOrderMapper.selectList");

        interceptor.beforeQuery(null, ms, null, null, null, boundSql);

        assertThat(interceptor.warnedJoinSkipsSnapshot()).isEmpty();
        verify(permissionService).getCurrentUserId();
    }

    // ══════════════ ④ CUSTOM 分支 fail-closed（2026-10-02 审计） ══════════════

    @Test
    @DisplayName("CUSTOM 规则都解析不出条件（ruleType 不被支持）：注恒假，绝不静默全量放行")
    void customScopeWithoutResolvableConditionFailsClosed() throws Exception {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.getEnabledDataScopeTables()).thenReturn(Set.of("erp_sale_order"));
        when(permissionService.getCurrentUserId()).thenReturn(1L);
        when(permissionService.isSuperAdmin()).thenReturn(false);
        when(permissionService.getCurrentUserDataScope()).thenReturn(4);   // 4 = CUSTOM

        // ruleType=TABLE 不被 buildCustomExpression 支持 ⇒ 表达式返回 null。
        // 原实现此时直接 yield null = 不加过滤 = 该表全量可见（fail-open）。
        cn.aiedge.base.entity.SysDataScope unsupported = new cn.aiedge.base.entity.SysDataScope();
        unsupported.setRuleType("TABLE");
        when(permissionService.getUserCustomDataScopes("erp_sale_order"))
                .thenReturn(List.of(unsupported));

        DataPermissionInterceptor interceptor = new DataPermissionInterceptor(permissionService);
        BoundSql boundSql = new BoundSql(new Configuration(),
                "SELECT * FROM erp_sale_order WHERE status = 1", List.of(), null);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("cn.aiedge.erp.mapper.SaleOrderMapper.selectList");

        interceptor.beforeQuery(null, ms, null, null, null, boundSql);

        assertThat(boundSql.getSql()).containsIgnoringCase("status = 1");
        assertThat(boundSql.getSql())
                .as("解析不出条件时必须 fail-closed（恒假条件），不能等同于「不注入」")
                .containsIgnoringCase("null = null");
    }

    @Test
    @DisplayName("dataScope 缺失：不得回落「全部」，按「仅本人」注入 create_by")
    void missingDataScopeFailsClosedToSelf() throws Exception {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.getEnabledDataScopeTables()).thenReturn(Set.of("erp_sale_order"));
        when(permissionService.getCurrentUserId()).thenReturn(42L);
        when(permissionService.isSuperAdmin()).thenReturn(false);
        when(permissionService.getCurrentUserDataScope()).thenReturn(null);

        DataPermissionInterceptor interceptor = new DataPermissionInterceptor(permissionService);
        BoundSql boundSql = new BoundSql(new Configuration(),
                "SELECT * FROM erp_sale_order WHERE status = 1", List.of(), null);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("cn.aiedge.erp.mapper.SaleOrderMapper.selectList");

        interceptor.beforeQuery(null, ms, null, null, null, boundSql);

        assertThat(boundSql.getSql())
                .as("dataScope 为空时必须 fail-closed 到「仅本人」，不能全量可见")
                .containsIgnoringCase("create_by = 42");
    }

    // ══════════════ 辅助 ══════════════

    /** PermissionService 传 null：本测试只碰 SQL 重写（beforeQuery 才会用到它） */
    private String rewrite(String sql, Expression expression) {
        return new DataPermissionInterceptor(null).rewriteSqlForTest(sql, expression);
    }

    private EqualsTo deptEquals(long deptId) {
        EqualsTo eq = new EqualsTo();
        eq.setLeftExpression(new Column("dept_id"));
        eq.setRightExpression(new LongValue(deptId));
        return eq;
    }
}
