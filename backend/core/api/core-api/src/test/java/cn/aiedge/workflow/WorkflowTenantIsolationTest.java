package cn.aiedge.workflow;

import cn.aiedge.base.config.AiReadyTenantLineInnerInterceptor;
import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.workflow.mapper.WorkflowInstanceMapper;
import cn.aiedge.workflow.mapper.WorkflowTaskMapper;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工作流四表「按表分治」的租户隔离测试（审计 B1 / 决策 D-2）。
 *
 * <h3>为什么必须有它</h3>
 * <p>租户隔离写错**不会抛异常**：只会静默地串租户（看到别人的数据）或漏数据。
 * 本组改造的核心机制是"把 {@code workflow_instance} / {@code workflow_task} 移出
 * {@code IGNORE_TENANT_TABLES}，交给多租户插件自动注入"——</p>
 * <ul>
 *   <li>若清单没移出去 ⇒ 插件**静默不注入**，改造等于没做（而生产线照样跑，没有报错）；</li>
 *   <li>若 {@code definition} / {@code node} **被误移出去** ⇒ 内置流程（tenant_id = 0）
 *       对任何租户会话都读不到，「按编码发起流程」整体失效。</li>
 * </ul>
 * <p>两个方向都是"没有信号"的故障，只能靠断言重写后的 SQL 字符串来钉死。
 * 本测试不启动 Spring、不连数据库，秒级完成（与隔壁
 * {@code DataPermissionSqlRewriteTest} 同一套路）。</p>
 *
 * @author AI-Ready Team
 * @since V11.589.0
 */
class WorkflowTenantIsolationTest {

    /** 模拟"会话租户 = 1"：走 {@link MyBatisPlusConfig#setTempTenantId}，无需 Web 上下文 */
    private static final long SESSION_TENANT = 1L;

    /**
     * 与生产 {@code MyBatisPlusConfig#mybatisPlusInterceptor} 里的匿名 handler **同口径**：
     * 表是否跳过注入复用公开判据 {@link MyBatisPlusConfig#isTenantIgnoredTable}，
     * 租户值复用 {@link MyBatisPlusConfig#getCurrentTenantIdValue}。
     * （getTenantId 的取值逻辑本身不在这里被测，测的是"哪张表被注入"。）
     */
    private static final TenantLineHandler HANDLER = new TenantLineHandler() {
        @Override
        public Expression getTenantId() {
            Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
            return tenantId == null ? null : new LongValue(tenantId);
        }

        @Override
        public String getTenantIdColumn() {
            return "tenant_id";
        }

        @Override
        public boolean ignoreTable(String tableName) {
            return MyBatisPlusConfig.isTenantIgnoredTable(tableName);
        }
    };

    @AfterEach
    void clearTenant() {
        // 临时租户是 ThreadLocal，不清会污染同线程的后续测试
        MyBatisPlusConfig.clearTempTenantId();
    }

    /** 走真实的拦截器（含 shouldSkip 判定）重写 SQL */
    private static String rewrite(String sql) {
        MyBatisPlusConfig.setTempTenantId(SESSION_TENANT);
        return new AiReadyTenantLineInnerInterceptor(HANDLER).parserSingle(sql, null);
    }

    // ══════════════ ① 忽略清单「分治」本身 ══════════════

    @Test
    @DisplayName("实例/任务：已移出忽略清单（会被自动注入）")
    void instanceAndTaskAreNoLongerIgnored() {
        assertThat(MyBatisPlusConfig.isTenantIgnoredTable("workflow_instance")).isFalse();
        assertThat(MyBatisPlusConfig.isTenantIgnoredTable("workflow_task")).isFalse();
    }

    @Test
    @DisplayName("定义/节点：仍在忽略清单（共享定义 + 租户覆盖，必须显式过滤）")
    void definitionAndNodeStayIgnored() {
        assertThat(MyBatisPlusConfig.isTenantIgnoredTable("workflow_definition")).isTrue();
        assertThat(MyBatisPlusConfig.isTenantIgnoredTable("workflow_node")).isTrue();
    }

    // ══════════════ ② 自动注入的真效果（含 selectById 形态） ══════════════

    @Test
    @DisplayName("instance 按 id 直取：被追加会话租户条件（此前完全无归属校验）")
    void injectsTenantIntoInstanceByIdQuery() {
        String sql = "SELECT id, tenant_id FROM workflow_instance WHERE deleted = 0 AND id = 123";
        assertThat(rewrite(sql)).contains("tenant_id = 1");
    }

    @Test
    @DisplayName("task 分组统计（wrapper 形态）：被追加会话租户条件")
    void injectsTenantIntoTaskGroupByQuery() {
        String sql = "SELECT status, count(*) AS cnt FROM workflow_task "
                + "WHERE deleted = 0 AND assignee_id = 1 AND task_type = 1 GROUP BY status";
        String rewritten = rewrite(sql);
        assertThat(rewritten).contains("tenant_id = 1");
        // 分组列不能被注入破坏（注入只加 WHERE，不动 GROUP BY）
        assertThat(rewritten).contains("GROUP BY status");
    }

    @Test
    @DisplayName("definition 查询：不注入（否则内置流程 tenant_id = 0 一行都读不到）")
    void doesNotInjectTenantIntoDefinition() {
        String sql = "SELECT id FROM workflow_definition WHERE deleted = 0 AND process_code = 'order_approval'";
        assertThat(rewrite(sql)).isEqualTo(sql);
    }

    @Test
    @DisplayName("node 查询：不注入（同上，共享定义表）")
    void doesNotInjectTenantIntoNode() {
        String sql = "SELECT id FROM workflow_node WHERE deleted = 0 AND definition_id = 9101";
        assertThat(rewrite(sql)).isEqualTo(sql);
    }

    // ══════════════ ②′ 业务表 / 平台表的隔离面（审计 C1 补充口径） ══════════════

    @Test
    @DisplayName("业务表 erp_stock：查询被追加会话租户条件（多租户对 ERP 业务表确实生效）")
    void injectsTenantIntoErpStockQuery() {
        String sql = "SELECT id, tenant_id, quantity FROM erp_stock WHERE deleted = 0 AND product_id = 100";
        assertThat(rewrite(sql)).contains("tenant_id = 1");
    }

    @Test
    @DisplayName("业务表 erp_sale_order 按 id 直取：同样被追加会话租户条件（防越权直取）")
    void injectsTenantIntoErpSaleOrderByIdQuery() {
        String sql = "SELECT id FROM erp_sale_order WHERE id = 42";
        assertThat(rewrite(sql)).contains("tenant_id = 1");
    }

    @Test
    @DisplayName("平台表 sys_tenant / sys_menu：不注入（平台级共享数据，注入会让跨租户读写全部落空）")
    void doesNotInjectIntoPlatformTables() {
        String tenantSql = "SELECT id FROM sys_tenant WHERE status = 1";
        assertThat(rewrite(tenantSql)).isEqualTo(tenantSql);
        String menuSql = "SELECT id FROM sys_menu WHERE deleted = 0";
        assertThat(rewrite(menuSql)).isEqualTo(menuSql);
    }

    // ══════════════ ③ 手写 SQL 的例外（@InterceptorIgnore + 显式 tenantId） ══════════════

    @Test
    @DisplayName("4 条手写统计 SQL：逐条 @InterceptorIgnore 且显式带 tenantId 参数")
    void handwrittenStatsSqlOptOutAndCarryTenantParam() throws Exception {
        // 手写 SQL 里带 FILTER / INTERVAL / 多表 JOIN，交给 JSqlParser 是"能不能解析"的风险面
        // ⇒ 刻意 @InterceptorIgnore 关闭插件，租户条件改由 SQL 自己写、参数显式传入。
        // 这条断言防的是"以后有人删了注解或漏了参数"——那会变成静默跨租户统计。
        assertIgnoredWithTenantParam(WorkflowInstanceMapper.class, "selectOverallStats");
        assertIgnoredWithTenantParam(WorkflowInstanceMapper.class, "selectProcessDurations");
        assertIgnoredWithTenantParam(WorkflowTaskMapper.class, "selectNodeDurations");
        assertIgnoredWithTenantParam(WorkflowTaskMapper.class, "selectDailyTaskStats");
    }

    private static void assertIgnoredWithTenantParam(Class<?> mapper, String methodName) {
        Method target = null;
        for (Method m : mapper.getMethods()) {
            if (m.getName().equals(methodName)) {
                target = m;
                break;
            }
        }
        assertThat(target).as("%s#%s 不存在", mapper.getSimpleName(), methodName).isNotNull();

        InterceptorIgnore ignore = target.getAnnotation(InterceptorIgnore.class);
        assertThat(ignore).as("%s#%s 必须显式 @InterceptorIgnore", mapper.getSimpleName(), methodName).isNotNull();
        assertThat(ignore.tenantLine()).as("%s#%s 的 tenantLine 必须为 true", mapper.getSimpleName(), methodName)
                .isEqualTo("true");

        // 参数名可能因未开 -parameters 编译而丢失，故 @Param("tenantId") 与参数名两条判据取或
        boolean hasTenantParam = false;
        for (Parameter p : target.getParameters()) {
            org.apache.ibatis.annotations.Param param = p.getAnnotation(org.apache.ibatis.annotations.Param.class);
            if ("tenantId".equals(p.getName()) || (param != null && "tenantId".equals(param.value()))) {
                hasTenantParam = true;
                break;
            }
        }
        assertThat(hasTenantParam).as("%s#%s 必须显式接收 tenantId", mapper.getSimpleName(), methodName).isTrue();
    }
}
