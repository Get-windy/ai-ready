package cn.aiedge.permission.interceptor;

import cn.aiedge.permission.annotation.DataPermission;
import cn.aiedge.permission.service.PermissionService;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.parser.JsqlParserSupport;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 数据权限拦截器
 * 基于 MyBatis-Plus InnerInterceptor 实现数据权限过滤
 * 使用 JSQLParser Expression 对象构建 WHERE 条件，避免 SQL 注入
 *
 * <h3>多表 JOIN 的支持边界（2026-10-14 收窄）</h3>
 * <p>表级自动模式下必须先解析出 SQL 的**唯一主表**：既用于判定「这条 SQL 归不归数据权限管」，
 * 也用于查 {@code sys_data_scope} 的按表规则。因此**仍只认 FROM 的第一张表** ——
 * {@code FROM} 是子查询、或主表本身不是登记表时，一律放弃注入（{@link #warnJoinSkip} 留信号）。</p>
 *
 * <p><b>2026-10-14 之前：只要出现 JOIN 就放弃。</b>这留下一条真实的越权面 —— 登记在册的隔离表
 * （{@code sys_data_scope.status=1} 的 target_table）只要被写成 JOIN 查询，行级过滤就**静默失效**。
 * 2026-10-05 的日志里实测到两处：{@code SaleReturnMapper.selectPageDetail} 与
 * {@code SaleReturnDocMapper.selectPageDetail}（{@code erp_sale_return} / {@code erp_sale_return_doc}）。</p>
 *
 * <p><b>现在的规则</b>：主表本身登记在册时，**即使带 JOIN 也注入**，只是把列名限定到主表别名
 * （{@code o.dept_id}）以消除歧义；单表查询仍走裸列名，生成的 SQL 与历史逐字一致。
 * 这条边界是刻意划窄的：限定主表别名只在「过滤对象就是主表」时才成立 —— 若登记表只是被 JOIN 进来、
 * 主表另有其人，规则里的 {@code targetField} 可能属于别的表，限定主表会**过滤错对象**
 * （比少过滤更坏），故此类仍放弃并告警。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@RequiredArgsConstructor
public class DataPermissionInterceptor extends JsqlParserSupport implements InnerInterceptor {

    /** 数据权限自身的元数据表：永不参与过滤（防递归，见 resolveScopeTarget） */
    private static final String SELF_METADATA_TABLE = "sys_data_scope";

    /**
     * 「仅本人」的比对字段。
     *
     * <p>固定 {@code create_by} 而不是表的部门字段：前者全仓 342 张表都有（BaseEntity 的审计字段），
     * 后者只有 28 张表有。「仅本人」的语义本就是「我创建的」，与部门无关。</p>
     */
    private static final String SELF_FIELD = "create_by";

    private final PermissionService permissionService;

    /**
     * Mapper 方法注解查找结果缓存。
     *
     * 为什么必须缓存：本拦截器挂在 MyBatis 插件链上，**每一条 SQL 都会走 beforeQuery**，
     * 而注解查找要 `Class.forName` + 反射遍历方法；绝大多数 Mapper 方法并没有 @DataPermission，
     * 不缓存等于给每次查询都加一次反射扫描。
     * 用 Optional 包装是因为 ConcurrentHashMap 不接受 null 值（无注解也是一种要缓存的结果）。
     */
    private final Map<String, Optional<DataPermission>> annotationCache = new ConcurrentHashMap<>();

    /**
     * 「因 JOIN / 子查询放弃行级过滤」的告警去重集合（key = mapperId + 命中的登记表）。
     *
     * <p>为什么要去重：{@code beforeQuery} 是**每一条 SQL 的必经之路**，同一个 JOIN 查询
     * 页面刷新一次就可能执行几十次；若每次都 warn，日志会被同一行刷屏，真正**新增**的越权面
     * 反而被淹没。这里对「同一 mapper + 同一登记表组合」只告警一次。</p>
     *
     * <p>为什么不用引入限流组件：这只是一条诊断日志，key 的量级是
     * 「不同 mapper 数 × 不同登记表组合数」，本身很小；仍设上限兜底，防止异常输入撑大内存。</p>
     */
    private final Set<String> warnedJoinSkips = ConcurrentHashMap.newKeySet();

    /** 告警去重集合的上限（超过即整体清空重来，宁可偶尔多打一行，也不让集合无界增长） */
    private static final int WARNED_JOIN_SKIP_MAX = 512;

    /**
     * 明确不参与行级数据权限的 Mapper 方法（简单名）。
     *
     * <p>两类：</p>
     * <ul>
     *   <li>权限/角色加载 —— 它本身就是判定依据，再注入行级条件会造成权限自锁；</li>
     *   <li>工作台跨表快照 —— UNION / 子查询无法安全确定主表，注入会改变统计口径。</li>
     * </ul>
     * <p>这些查询此前每次执行都会触发「主表解析不出、已放弃注入」的 WARN，
     * 页面每次刷新刷一行，真正的越权告警反而被淹没。</p>
     */
    private static final Set<String> DATA_PERMISSION_EXEMPT_MAPPERS = Set.of(
            "selectPermissionCodesByUserId",
            "selectUsersByRoleId",
            "sumExpenseSnapshot",
            "sumInventoryGainLossSnapshot"
    );

    /** 取 Mapper 方法简单名（如 {@code SysUserMapper.selectPermissionCodesByUserId} → {@code selectPermissionCodesByUserId}） */
    private static String simpleMapperId(String mapperId) {
        if (mapperId == null) {
            return "";
        }
        int dot = mapperId.lastIndexOf('.');
        return dot >= 0 ? mapperId.substring(dot + 1) : mapperId;
    }

    /**
     * 数据权限的过滤目标：主表名 + 生成条件时该不该给列名加前缀。
     *
     * @param table     主表名，用于判定是否登记在册、以及查按表的自定义规则
     * @param qualifier 列名限定前缀（表别名，无别名时是表名）。**单表查询为 {@code null}** —— 此时
     *                  生成的还是裸列名 {@code dept_id}，与改造前逐字一致，避免波及 99% 的既有 SQL
     */
    record ScopeTarget(String table, String qualifier) {

        /** 是否需要限定列名（只有带 JOIN 的查询才需要，见类注释的边界说明） */
        boolean needsQualifier() {
            return qualifier != null;
        }
    }

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter,
                           RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql)
            throws SQLException {

        // Mapper 方法上显式声明 @InterceptorIgnore(dataPermission = "true") 时跳过。
        // 典型场景：按主键读用户属性（SysUserMapper#selectByIdIgnoreTenant）。这类查询
        // 在业务上不属于「浏览列表」，不应叠加角色的行级数据范围；否则无部门的账号
        // （如 AI 操作员）会被注入恒假条件，连自己那一行都读不到（表现为登录成功但
        // /ai-manifest 403「登录账号不存在或已被删除」）。
        if (InterceptorIgnoreHelper.willIgnoreDataPermission(ms.getId())) {
            return;
        }

        // 业务唯一键回查（如 AI 集成按外部单号回查）可显式豁免行级过滤：
        // 否则历史单据/归属人缺失时会被过滤成「不存在」，引发重复提交。
        if (DataPermissionContext.isIgnored()) {
            return;
        }

        // 系统级查询显式豁免：权限/角色加载、工作台跨表快照。
        // 这些查询要么本身就是「算权限」的（注入行级条件会造成权限系统自锁），
        // 要么是 UNION/子查询无法安全确定主表（注入会改变统计口径）。
        // 直接跳过并保持静默，避免每 30 秒刷新一次仪表盘就刷一条误导性 WARN。
        if (DATA_PERMISSION_EXEMPT_MAPPERS.contains(simpleMapperId(ms.getId()))) {
            return;
        }

        String sql = boundSql.getSql();
        DataPermission dataPermission = getDataPermissionAnnotation(ms.getId());

        // 表级自动模式（对标用友「数据权限控制设置」）：
        // 没有注解时，看管理员是否在「角色 → 数据范围」里为**本表**配置过规则。
        // 未配置任何表时 enabled 集合为空 → 立即返回，这是绝大多数查询的路径，零额外开销。
        ScopeTarget target;
        if (dataPermission == null) {
            target = resolveScopeTarget(sql, ms.getId());
            if (target == null) {
                return;
            }
        } else {
            // 注解模式：过滤字段由注解显式给出，主表只用于 CUSTOM 规则的按表查找。
            // 限定前缀恒为 null ⇒ 仍生成裸列名，与改造前一致（注解里写的就是字段名，语义已明确）。
            target = new ScopeTarget(extractMainTable(sql), null);
        }

        // 获取当前用户ID（放在廉价判断之后，避免每条 SQL 都做会话/角色查询）
        Long userId = permissionService.getCurrentUserId();
        if (userId == null) {
            return;
        }

        // 超级管理员跳过数据权限过滤
        if (permissionService.isSuperAdmin()) {
            return;
        }

        // 获取数据权限范围：注解优先，其次按角色的 data_scope（表级模式）
        //
        // ⚠️ 表级模式此前固定 scopeType = CUSTOM，语义是「必须为每个角色 × 每张启用表
        //    都配一行 sys_data_scope」—— 漏配即走 CUSTOM 的空分支、注入恒假条件，
        //    该用户在这张表**什么都看不到且没有任何提示**（纯误伤陷阱）。
        //    现在改为从 sys_role.data_scope 派生（0全部/1本部门/2本部门及以下/3仅本人/4自定义）：
        //    角色级一处设置即生效，4 才回落到 sys_data_scope 逐表配的自定义规则。
        DataPermission.DataScopeType scopeType;
        String field;
        if (dataPermission != null) {
            scopeType = dataPermission.scope();
            field = dataPermission.field();
            if (scopeType == DataPermission.DataScopeType.AUTO) {
                scopeType = getDataScopeFromUserRole();
            }
        } else {
            scopeType = getDataScopeFromUserRole();
            field = "dept_id";
        }

        // 使用 JSQLParser Expression 对象构建过滤条件（安全，无 SQL 注入）
        Expression whereExpression = buildWhereExpression(field, scopeType, userId, target);
        if (whereExpression != null) {
            PluginUtils.MPBoundSql mpBs = PluginUtils.mpBoundSql(boundSql);
            mpBs.sql(parserSingle(mpBs.sql(), whereExpression));
        }
    }

    /**
     * 写操作（UPDATE / DELETE）的行级约束。
     *
     * <p>2026-09-30 补。此前本拦截器只重写 {@code beforeQuery}，于是「行级数据范围」只约束读：
     * 用户在列表里看不到别的部门的数据，却仍能直接改/删它们（越权写）。</p>
     *
     * <p><b>为什么挂在 beforePrepare</b>：{@code beforeQuery} 只对 SELECT 触发，且写语句拿不到
     * BoundSql；{@code beforePrepare} 能通过 StatementHandler 取到 BoundSql 并改写 SQL
     * —— 这正是 MyBatis-Plus 官方租户插件（TenantLineInnerInterceptor）处理写语句的同一手法。</p>
     *
     * <p>判定口径与查询侧完全一致：仅当管理员为该表启用了数据权限控制、且当前用户非超管时注入。
     * 未配置任何表时 {@code getEnabledDataScopeTables()} 为空 → 直接返回，
     * 绝大多数写语句走这条零开销路径，行为与改造前无差异。</p>
     */
    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {
        PluginUtils.MPStatementHandler mpSh = PluginUtils.mpStatementHandler(sh);
        MappedStatement ms = mpSh.mappedStatement();
        SqlCommandType commandType = ms.getSqlCommandType();
        if (commandType != SqlCommandType.UPDATE && commandType != SqlCommandType.DELETE) {
            return;
        }
        if (DataPermissionContext.isIgnored()) {
            return;
        }

        BoundSql boundSql = mpSh.boundSql();
        String mainTable = resolveWriteTable(boundSql.getSql());
        if (mainTable == null) {
            return;
        }
        // 与查询侧同一判定：该表是否在「已启用数据权限控制」的清单里
        if (!permissionService.getEnabledDataScopeTables().contains(mainTable.toLowerCase())) {
            return;
        }

        Long userId = permissionService.getCurrentUserId();
        if (userId == null || permissionService.isSuperAdmin()) {
            return;
        }

        DataPermission.DataScopeType scopeType = getDataScopeFromUserRole();
        // 写语句只支持单表（resolveWriteTable 已挡掉 JOIN），故限定前缀恒为 null = 裸列名。
        // 不能拿表名限定 UPDATE/DELETE 的目标表：PG 里 `UPDATE t SET .. WHERE t.col = ..` 会被拒。
        Expression whereExpression = buildWhereExpression("dept_id", scopeType, userId,
                new ScopeTarget(mainTable, null));
        if (whereExpression != null) {
            PluginUtils.MPBoundSql mpBs = PluginUtils.mpBoundSql(boundSql);
            mpBs.sql(parserSingle(mpBs.sql(), whereExpression));
        }
    }

    /**
     * 解析 UPDATE / DELETE 的目标表名。
     *
     * <p>只支持**单表写**（不带 JOIN）：带 JOIN 的写语句里裸列名（如 {@code dept_id}）可能歧义，
     * 与查询侧同一取舍 —— 宁可放弃过滤，也不生成语义不明的 SQL。</p>
     *
     * @return 目标表名；解析失败或带 JOIN 时返回 null
     */
    static String resolveWriteTable(String sql) {
        try {
            net.sf.jsqlparser.statement.Statement statement =
                    net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(sql);
            if (statement instanceof Update update) {
                if (update.getJoins() != null && !update.getJoins().isEmpty()) {
                    return null;
                }
                return update.getTable() == null ? null : update.getTable().getName();
            }
            if (statement instanceof Delete delete) {
                if (delete.getJoins() != null && !delete.getJoins().isEmpty()) {
                    return null;
                }
                return delete.getTable() == null ? null : delete.getTable().getName();
            }
        } catch (Exception e) {
            log.debug("解析写语句目标表失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 表级自动模式判定：当前 SQL 的主表是否在「已启用数据权限控制」的表清单里。
     *
     * <p>先用整词匹配做廉价粗筛（启用表通常几十张），命中才做 JSQLParser 解析，
     * 避免给每条 SQL 都加上解析成本。</p>
     *
     * <p><b>为什么解析不出主表时要告警</b>：SQL 里出现了登记在册的隔离表，却因为多表 JOIN /
     * FROM 子查询导致主表不可解析 —— 这正是「行级权限被绕过」的路径。放弃注入是刻意的安全取舍，
     * 但绝不能静默（见类注释）。{@link #warnJoinSkip} 负责去重后打 WARN。</p>
     *
     * @param mapperId 当前 Mapper 方法 id（仅用于告警定位）
     * @return 命中时返回主表名，否则 null
     */
    private ScopeTarget resolveScopeTarget(String sql, String mapperId) {
        java.util.Set<String> enabled = permissionService.getEnabledDataScopeTables();
        if (enabled.isEmpty()) {
            return null;
        }
        String lowerSql = sql.toLowerCase();
        String matched = matchedEnabledTables(lowerSql, enabled);
        if (matched.isEmpty()) {
            return null;
        }
        ScopeTarget target = extractScopeTarget(sql);
        if (target == null) {
            // 命中登记表但主表解析不出（FROM 子查询 / UNION / 解析失败）→ 放弃注入，但必须可见
            warnJoinSkip(mapperId, matched, "但主表解析不出（FROM 是子查询 / UNION / 解析失败）");
            return null;
        }
        // 数据权限自身的元数据表永不参与过滤：拦截器读它时若再注入条件会形成递归调用
        // （sys_data_scope 被误配进「数据范围」就会触发，属配置错误但必须兜住）
        if (SELF_METADATA_TABLE.equalsIgnoreCase(target.table())) {
            return null;
        }
        if (!enabled.contains(target.table().toLowerCase())) {
            // 登记表只是被 JOIN 进来、主表另有其人：过滤对象无法从 SQL 判断（见类注释的边界说明），
            // 维持「放弃」。但这也是一条越权面 —— 2026-10-14 之前这条路径是**无声**返回 null 的，
            // 现在同样打告警，否则「主表不是登记表」型绕过永远不会浮出来。
            warnJoinSkip(mapperId, matched,
                    "但主表 [" + target.table() + "] 不是登记表：登记表只出现在 JOIN / 子查询里，过滤对象无法判定");
            return null;
        }
        return target;
    }

    /**
     * 在 SQL 文本里找出**以完整标识符形式出现**的登记表名，逗号拼接用于告警定位。
     *
     * <p>不能用 {@code String.contains}：登记表 {@code sys_user} 是 {@code sys_user_role} 的子串，
     * 直接 contains 会把后者的查询误判成「碰到了隔离表 sys_user」，从而打出误导性的越权告警。</p>
     */
    // 包私有 static：同上，供单测断言「粗筛是否会把 sys_user_role 误判成 sys_user」这类边界
    static String matchedEnabledTables(String lowerSql, Set<String> enabled) {
        StringBuilder sb = new StringBuilder();
        for (String table : enabled) {
            if (!containsTableToken(lowerSql, table)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(table);
        }
        return sb.toString();
    }

    /** {@code table} 是否以完整标识符出现在 {@code lowerSql} 中（左右都不能紧邻标识符字符） */
    private static boolean containsTableToken(String lowerSql, String table) {
        int idx = lowerSql.indexOf(table);
        while (idx >= 0) {
            int end = idx + table.length();
            boolean leftOk = idx == 0 || !isIdentifierChar(lowerSql.charAt(idx - 1));
            boolean rightOk = end >= lowerSql.length() || !isIdentifierChar(lowerSql.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            idx = lowerSql.indexOf(table, idx + 1);
        }
        return false;
    }

    private static boolean isIdentifierChar(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    /**
     * 记录一次「因主表不可解析而放弃行级过滤」的告警（同一 mapper + 表组合只告警一次）。
     *
     * <p>这正是把「静默越权」变成「可观测越权」的最小改动：不改注入语义，只在放弃点留信号。
     * key 里带 mapperId，便于直接定位是哪条 Mapper 方法需要改造（把 JOIN 拆成主表查询 + 关联查询，
     * 或改用带明确归属表的数据权限注解）。</p>
     */
    private void warnJoinSkip(String mapperId, String clue, String reason) {
        if (warnedJoinSkips.size() >= WARNED_JOIN_SKIP_MAX) {
            warnedJoinSkips.clear();
        }
        if (warnedJoinSkips.add(mapperId + "|" + clue)) {
            log.warn("[行级数据权限] SQL 含登记在册的数据权限表 [{}]，{}，"
                    + "已放弃注入行级过滤 —— 该查询可能绕过数据隔离。mapper={}", clue, reason, mapperId);
        }
    }

    /**
     * 解析 SQL 的主表名。
     *
     * <p>⚠️ 只支持**单表查询**：多表 JOIN 时注入的裸列名（如 {@code dept_id}）可能歧义，
     * 宁可放弃过滤也不生成有歧义或被误解的 SQL。</p>
     *
     * @return 主表名；解析失败或多表 JOIN 时返回 null
     */
    // 包私有 static：不依赖实例状态，且需要被同包单元测试直接断言（数据权限写错不会抛异常，
    // 只会静默漏数据/多数据，所以这段解析逻辑必须有测试兜着）。
    static String extractMainTable(String sql) {
        try {
            net.sf.jsqlparser.statement.Statement statement =
                    net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof net.sf.jsqlparser.statement.select.Select select)) {
                return null;
            }
            if (!(select.getSelectBody() instanceof PlainSelect plainSelect)) {
                return null;
            }
            if (plainSelect.getJoins() != null && !plainSelect.getJoins().isEmpty()) {
                return null;
            }
            if (plainSelect.getFromItem() instanceof net.sf.jsqlparser.schema.Table table) {
                return table.getName();
            }
        } catch (Exception e) {
            log.debug("解析 SQL 主表失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 解析「主表 + 列名限定前缀」，供**表级自动模式**使用（{@link #extractMainTable} 的放宽版）。
     *
     * <p>与 {@link #extractMainTable} 的差别只有一处：带 JOIN 时不再直接放弃，而是照常返回主表，
     * 并附上该主表的别名作为列名限定前缀 —— 这就是「按表逐个注入限定别名」的落地方式。</p>
     *
     * <p>限定前缀**只在确实有 JOIN 时才给**：单表查询返回 {@code null} 前缀、生成裸列名，
     * 保证既有 SQL 的重写结果逐字不变（也避开 {@code UPDATE/DELETE} 里目标表不能拿自身表名限定的方言坑）。</p>
     *
     * <p>下列情况仍返回 {@code null}，由调用方按「放弃注入 + 告警」处理：语句不是 SELECT、
     * select body 不是 {@code PlainSelect}（UNION 等）、FROM 是子查询或表函数、SQL 解析失败。</p>
     */
    // 包私有 static：与 extractMainTable 同理，这段解析必须能被单测直接断言。
    static ScopeTarget extractScopeTarget(String sql) {
        try {
            net.sf.jsqlparser.statement.Statement statement =
                    net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof net.sf.jsqlparser.statement.select.Select select)) {
                return null;
            }
            if (!(select.getSelectBody() instanceof PlainSelect plainSelect)) {
                return null;
            }
            if (!(plainSelect.getFromItem() instanceof net.sf.jsqlparser.schema.Table table)) {
                return null;
            }
            boolean hasJoin = plainSelect.getJoins() != null && !plainSelect.getJoins().isEmpty();
            if (!hasJoin) {
                return new ScopeTarget(table.getName(), null);
            }
            // 逗号隐式连接也走这里：同样带来列名歧义，同样需要限定
            String alias = table.getAlias() == null ? null : table.getAlias().getName();
            return new ScopeTarget(table.getName(), alias == null ? table.getName() : alias);
        } catch (Exception e) {
            log.debug("解析 SQL 主表失败: {}", e.getMessage());
        }
        return null;
    }

    @Override
    protected void processSelect(Select select, int index, String sql, Object obj) {
        if (!(obj instanceof Expression whereExpression)) {
            return;
        }
        PlainSelect plainSelect = (PlainSelect) select.getSelectBody();
        plainSelect.setWhere(mergeWhere(plainSelect.getWhere(), whereExpression));
    }

    /**
     * UPDATE 的行级约束重写（由 beforePrepare → parserSingle 分发到这里）。
     * 原有 WHERE 在前、数据权限条件在后，便于排查时辨认哪一段是注入的。
     */
    @Override
    protected void processUpdate(Update update, int index, String sql, Object obj) {
        if (!(obj instanceof Expression whereExpression)) {
            return;
        }
        update.setWhere(mergeWhere(update.getWhere(), whereExpression));
    }

    /** DELETE 的行级约束重写（同上） */
    @Override
    protected void processDelete(Delete delete, int index, String sql, Object obj) {
        if (!(obj instanceof Expression whereExpression)) {
            return;
        }
        delete.setWhere(mergeWhere(delete.getWhere(), whereExpression));
    }

    /** 把数据权限条件并入原有 WHERE；原条件为空时直接取新条件 */
    private static Expression mergeWhere(Expression original, Expression extra) {
        return original == null ? extra : new AndExpression(original, extra);
    }

    /**
     * 仅供单测断言：放弃注入时是否已记录告警去重键（生产代码不应调用）。
     */
    Set<String> warnedJoinSkipsSnapshot() {
        return Set.copyOf(warnedJoinSkips);
    }

    /**
     * 供单元测试断言「SQL 重写后长什么样」。
     *
     * <p>数据权限写错**不会抛异常** —— 只会静默漏数据或多数据，所以唯一的验证手段就是
     * 断言重写后的 SQL 字符串（隔壁 yudao 系项目的 DataPermissionRuleHandlerTest 同样是这个套路）。
     * {@code parserSingle} 是父类（MyBatis-Plus 的 JsqlParserSupport）的 protected 方法，
     * 测试类既不在其子类链上、也不同包，故在此开一个包私有口子。</p>
     */
    String rewriteSqlForTest(String sql, Expression whereExpression) {
        return parserSingle(sql, whereExpression);
    }

    /**
     * 获取 Mapper 方法上的 DataPermission 注解（带缓存，见 annotationCache 注释）
     */
    private DataPermission getDataPermissionAnnotation(String mapperId) {
        return annotationCache
                .computeIfAbsent(mapperId, id -> Optional.ofNullable(lookupDataPermissionAnnotation(id)))
                .orElse(null);
    }

    /**
     * 反射查找 Mapper 方法上的 DataPermission 注解（仅在缓存未命中时执行）
     */
    private DataPermission lookupDataPermissionAnnotation(String mapperId) {
        try {
            String className = mapperId.substring(0, mapperId.lastIndexOf("."));
            String methodName = mapperId.substring(mapperId.lastIndexOf(".") + 1);
            // 去掉 MyBatis-Plus 动态方法后缀（如 "-lambda", "-plain"）
            int dashIdx = methodName.indexOf('-');
            if (dashIdx > 0) {
                methodName = methodName.substring(0, dashIdx);
            }

            Class<?> mapperClass = Class.forName(className);
            for (Method method : mapperClass.getMethods()) {
                if (method.getName().equals(methodName)) {
                    return method.getAnnotation(DataPermission.class);
                }
            }
        } catch (Exception e) {
            log.debug("获取 DataPermission 注解失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 根据用户角色获取数据权限范围
     */
    private DataPermission.DataScopeType getDataScopeFromUserRole() {
        Integer dataScope = permissionService.getCurrentUserDataScope();
        if (dataScope == null) {
            // fail-closed：范围未知时按「仅本人」，不能按「全部」放行
            log.warn("数据权限：当前用户 dataScope 为空，按「仅本人」处理");
            return DataPermission.DataScopeType.SELF;
        }

        return switch (dataScope) {
            case 1 -> DataPermission.DataScopeType.DEPT;
            case 2 -> DataPermission.DataScopeType.DEPT_AND_CHILD;
            case 3 -> DataPermission.DataScopeType.SELF;
            case 4 -> DataPermission.DataScopeType.CUSTOM;
            default -> DataPermission.DataScopeType.ALL;
        };
    }

    /**
     * 「确实无权」的哨兵表达式：{@code WHERE null = null}（恒假，SQL 合法但查不出任何数据）。
     *
     * <p><b>为什么不能返回 null</b>：null 在调用方意味着「不添加过滤」= **可见全部数据**，
     * 于是「用户不属于任何部门」这种本该什么都看不到的情况会变成**越权放行**（fail-open）。
     * 三态划分参照隔壁 yudao 系项目的 {@code DeptDataPermissionRule}：
     * 全部可见 → 不注入；确实无权 → 恒假条件；配置缺失 → 恒假条件 + 告警。</p>
     */
    private static Expression noDataExpression() {
        // 每次新建而非共享常量：Expression 对象要参与 SQL 重写，避免同一实例被复用修改
        return new EqualsTo(new NullValue(), new NullValue());
    }

    /**
     * 生成条件里的列引用。
     *
     * <p>带 JOIN 的查询必须限定到主表别名：{@code dept_id} 这类列名在多表下可能歧义 ——
     * 轻则被解析到错误的表（过滤错对象），重则直接 SQL 报错。单表查询保持裸列名，
     * 与改造前逐字一致。{@code target} 为 null（注解模式下主表没解析出来）时也走裸列名。</p>
     */
    private static Column column(String field, ScopeTarget target) {
        if (target == null || !target.needsQualifier()) {
            return new Column(field);
        }
        return new Column(new net.sf.jsqlparser.schema.Table(target.qualifier()), field);
    }

    /**
     * 构建 WHERE 条件表达式
     *
     * 使用 JSQLParser Expression 对象构建，而非字符串拼接，杜绝 SQL 注入。
     *
     * @param field     数据权限字段名（如 "create_by" 或 "dept_id"）
     * @param scopeType 数据权限范围
     * @param userId    当前用户ID
     * @param target    过滤目标：主表名（CUSTOM 规则按表配置，必须用它去查，不能用字段名）
     *                  + 列名限定前缀（带 JOIN 时必须限定，见 {@link ScopeTarget}）
     * @return JSQLParser Expression，或 null（表示不添加过滤）
     */
    private Expression buildWhereExpression(String field, DataPermission.DataScopeType scopeType, Long userId,
                                           ScopeTarget target) {
        String tableName = target == null ? null : target.table();
        return switch (scopeType) {
            case SELF -> {
                // 「仅本人」= 我创建的数据。字段**固定 create_by**：
                // 此前用传入的 field（表级模式默认 "dept_id"）去比 userId，生成
                // `dept_id = <userId>` —— 恒不成立，等于该用户一条数据都看不到。
                EqualsTo eq = new EqualsTo();
                eq.setLeftExpression(column(SELF_FIELD, target));
                eq.setRightExpression(new LongValue(userId));
                yield eq;
            }
            case DEPT -> {
                Long deptId = permissionService.getCurrentUserDeptId();
                // 无部门 ≠ 可见全部：注入恒假条件（见 noDataExpression 注释）
                if (deptId == null) yield noDataExpression();
                EqualsTo eq = new EqualsTo();
                eq.setLeftExpression(column(field, target));
                eq.setRightExpression(new LongValue(deptId));
                yield eq;
            }
            case DEPT_AND_CHILD -> {
                Set<Long> deptIds = permissionService.getCurrentUserDeptAndChildIds();
                if (deptIds == null || deptIds.isEmpty()) yield noDataExpression();
                InExpression in = new InExpression();
                in.setLeftExpression(column(field, target));
                in.setRightExpression(new ParenthesedExpressionList<>(
                    deptIds.stream().map(LongValue::new).collect(Collectors.toList())
                ));
                yield in;
            }
            case ALL, AUTO -> null;
            case CUSTOM -> {
                // ⚠️ 这里必须传**表名**：getUserCustomDataScopes 的语义是「按表查该用户角色的规则」，
                //    此前传的是 field（字段名，如 dept_id）→ 按表名匹配永远查不到，CUSTOM 分支形同虚设
                //    （2026-09-20 修复）。表名解析不出（多表 JOIN）时退回按字段名查，保持旧行为。
                java.util.List<cn.aiedge.base.entity.SysDataScope> customScopes =
                    permissionService.getUserCustomDataScopes(tableName != null ? tableName : field);
                if (customScopes == null || customScopes.isEmpty()) {
                    // 「该表没有为当前用户角色配置任何规则」属**配置缺失**，同样不能放行：
                    // 否则漏配一张表 = 该表对所有角色全量可见（静默越权，且没有任何信号）
                    log.warn("数据权限：表 {} 未为当前用户角色配置任何规则，按「无数据」处理"
                            + "（若确实要放行，请显式配置一条 ruleType=ALL 的规则）", tableName);
                    yield noDataExpression();
                }

                // 合并所有自定义规则的 WHERE 条件。
                // ⚠️ 2026-10-02 审计（fail-open）：原实现直接 `yield combined`，而 combined 在
                //    「所有规则都解析不出条件」时为 null —— 而 null 在本方法里的语义是
                //    **「不注入过滤」= 全量可见**。于是 ruleType 不被支持（例如 TABLE）
                //    或自定义 SQL 解析失败时，该表对该用户会**静默全量放行**。
                //    现按「是否显式授予全部」区分：只有存在 ruleType=ALL 才放行，
                //    否则一律注恒假条件并告警（与上面「配置缺失」同一取向）。
                net.sf.jsqlparser.expression.Expression combined = null;
                boolean explicitlyGrantedAll = false;
                for (cn.aiedge.base.entity.SysDataScope scope : customScopes) {
                    if ("ALL".equals(scope.getRuleType())) {
                        explicitlyGrantedAll = true;   // ruleType=ALL 的语义就是"该表全量可见"
                        continue;
                    }
                    Expression customExpr = buildCustomExpression(scope, userId, target);
                    if (customExpr != null) {
                        if (combined == null) {
                            combined = customExpr;
                        } else {
                            combined = new net.sf.jsqlparser.expression.operators.conditional.OrExpression(combined, customExpr);
                        }
                    }
                }
                if (explicitlyGrantedAll) {
                    yield null;   // 显式授予全部：不注入任何过滤
                }
                if (combined == null) {
                    log.warn("数据权限：表 {} 的 CUSTOM 规则没有任何可解析条件"
                            + "（ruleType 不被支持或自定义 SQL 解析失败），按「无数据」处理；"
                            + "若确实要放行，请显式配置一条 ruleType=ALL 的规则", tableName);
                    yield noDataExpression();
                }
                yield combined;
            }
        };
    }

    /**
     * 根据自定义数据权限规则构建表达式
     */
    private Expression buildCustomExpression(cn.aiedge.base.entity.SysDataScope scope, Long userId,
                                            ScopeTarget target) {
        if (scope == null) return null;
        String ruleType = scope.getRuleType();
        if (ruleType == null) return null;

        return switch (ruleType) {
            case "ALL" -> null;
            case "SELF" -> {
                EqualsTo eq = new EqualsTo();
                eq.setLeftExpression(column(scope.getTargetField() != null ? scope.getTargetField() : "create_by",
                        target));
                eq.setRightExpression(new LongValue(userId));
                yield eq;
            }
            case "DEPT" -> {
                String deptIds = scope.getDeptIds();
                if (deptIds == null || deptIds.isBlank()) yield null;
                try {
                    java.util.List<Object> ids = cn.hutool.json.JSONUtil.parseArray(deptIds);
                    if (ids.isEmpty()) yield null;
                    String field = scope.getTargetField() != null ? scope.getTargetField() : "dept_id";
                    if (ids.size() == 1) {
                        EqualsTo eq = new EqualsTo();
                        eq.setLeftExpression(column(field, target));
                        eq.setRightExpression(new LongValue(Long.valueOf(ids.get(0).toString())));
                        yield eq;
                    } else {
                        InExpression in = new InExpression();
                        in.setLeftExpression(column(field, target));
                        in.setRightExpression(new net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList<>(
                            ids.stream().map(id -> new LongValue(Long.valueOf(id.toString()))).collect(java.util.stream.Collectors.toList())
                        ));
                        yield in;
                    }
                } catch (Exception e) {
                    log.warn("解析自定义数据权限部门ID失败: {}", e.getMessage());
                    yield null;
                }
            }
            case "DEPT_AND_CHILD" -> {
                // 同 DEPT 逻辑；字段名取规则自身配置的 targetField（此前硬编码 dept_id，
                // 与 DEPT 分支不一致 —— 管理员把 targetField 配成别的字段时会用错列）
                String deptIds = scope.getDeptIds();
                if (deptIds == null || deptIds.isBlank()) yield null;
                try {
                    java.util.List<Object> ids = cn.hutool.json.JSONUtil.parseArray(deptIds);
                    if (ids.isEmpty()) yield null;
                    String field = scope.getTargetField() != null ? scope.getTargetField() : "dept_id";
                    if (ids.size() == 1) {
                        EqualsTo eq = new EqualsTo();
                        eq.setLeftExpression(column(field, target));
                        eq.setRightExpression(new LongValue(Long.valueOf(ids.get(0).toString())));
                        yield eq;
                    } else {
                        InExpression in = new InExpression();
                        in.setLeftExpression(column(field, target));
                        in.setRightExpression(new net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList<>(
                            ids.stream().map(id -> new LongValue(Long.valueOf(id.toString()))).collect(java.util.stream.Collectors.toList())
                        ));
                        yield in;
                    }
                } catch (Exception e) {
                    log.warn("解析自定义数据权限部门ID失败: {}", e.getMessage());
                    yield null;
                }
            }
            case "CUSTOM_SQL" -> {
                String customSql = scope.getCustomSql();
                if (customSql == null || customSql.isBlank()) yield null;
                try {
                    // 使用 JSQLParser 解析自定义 SQL 表达式（安全，非字符串拼接）
                    net.sf.jsqlparser.expression.Expression parsedExpr =
                        net.sf.jsqlparser.parser.CCJSqlParserUtil.parseExpression(customSql);
                    yield parsedExpr;
                } catch (Exception e) {
                    log.warn("解析自定义SQL表达式失败, 回退到字符串拼接: {}", e.getMessage());
                    // 兜底：只有已知安全的简单条件才允许字符串拼接
                    if (customSql.matches("^[a-zA-Z_]+\\s*(=|!=|<|>|<=|>=|IN|NOT IN|LIKE)\\s*[a-zA-Z0-9_'(), ]+$")) {
                        yield new net.sf.jsqlparser.expression.operators.conditional.AndExpression(
                            new net.sf.jsqlparser.expression.StringValue(" " + customSql + " "),
                            new net.sf.jsqlparser.expression.LongValue(1)
                        );
                    }
                    yield null;
                }
            }
            default -> null;
        };
    }
}
