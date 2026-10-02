package cn.aiedge.base.config;

import cn.aiedge.common.exception.BusinessException;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;

/**
 * 租户隔离拦截器（生产级增强版）
 *
 * 修复平台级问题：原生 TenantLineInnerInterceptor 在 getTenantId() 返回 null 时
 * 会注入字面量 `tenant_id = null` 条件（PostgreSQL 中 NULL=NULL 永不匹配），
 * 导致无 Sa-Token 会话的线程（调度器、ApplicationRunner、@Async 异步回调等）
 * 的所有租户表查询静默返回空结果（启动日志曾出现 109 处此类注入）。
 *
 * 本实现：**认证前**没有会话的线程（未登录 / 调度器 / @Async 回调 / 未设置临时租户上下文）
 * 整体跳过租户处理（登录、注册等链路需要跨租户查账号）；
 * 异步线程需要租户上下文时通过 MyBatisPlusConfig.setTempTenantId() 显式设置。
 *
 * <p><b>2026-09-21 语义收紧（平台-BREAK-01）</b>：原实现把「未登录」与
 * 「已登录但 session 里没有 tenantId」当成同一件事，两者都跳过注入。后者是登录入口漏写
 * `session.tenantId` 的**缺陷表现**，跳过即等于该会话对所有租户表可读可写（fail-open）。
 * 现在只有「未登录」才跳过；已登录而无租户上下文时注入恒假条件，即 fail-closed。</p>
 *
 * @author AI-Ready Team
 */
public class AiReadyTenantLineInnerInterceptor extends TenantLineInnerInterceptor {

    public AiReadyTenantLineInnerInterceptor(TenantLineHandler tenantLineHandler) {
        super(tenantLineHandler);
    }

    /**
     * 是否跳过租户注入。三种情形，判定顺序即优先级：
     * <p><b>适用范围</b>：只用于 SELECT / UPDATE / DELETE（读与改的过滤口径）。
     * <b>INSERT 不走本方法</b> —— 写路径必须盖章，见 {@link #processInsert}。</p>
     * <ol>
     *   <li><b>平台超管（`SUPER_ADMIN`）不再整体豁免</b>（2026-10-02 改造）：其租户由
     *       `MyBatisPlusConfig#getCurrentTenantIdValue()` 给出 —— 选定了活动租户就注入它，
     *       未选定则回退到自己的会话租户。关键在于**它始终有租户**，因此读出来的列表永远可按
     *       tenant_id 归因；旧口径（豁免 ⇒ 全局视野）读出来的是所有租户混排，既答不出
     *       「这条属于谁」，也分不清「两个租户各有一条」与「同一条被写了两遍」。</li>
     *   <li><b>已解析出会话租户</b>（或临时租户上下文）⇒ 不跳过，正常注入。</li>
     *   <li><b>无租户上下文</b> ⇒ 只有**未登录**（认证前链路：登录/注册/启动任务/异步线程）才跳过；
     *       已登录却没有租户**不跳过**，按 fail-closed 处理。<b>这是平台-BREAK-01 的修复点</b>，
     *       理由与代价见方法内注释。</li>
     * </ol>
     *
     * <p><b>安全边界（动这里之前必读）</b>：「未登录即跳过」是 `sys_user` 登录链路的前提——
     * `sys_user` 已从 `IGNORE_TENANT_TABLES` 中移出（原因见 MyBatisPlusConfig 该处注释），
     * 登录时按用户名/手机号/邮箱**跨租户**查账号，靠的正是这一条。
     * 所以<b>不要</b>把「未登录」这一支也改成 fail-closed：那会让登录查不到账号。
     * </p>
     * <p>由此推出一条实现约定：<b>任何登录入口都必须在 `StpUtil.login()` 之后立刻写入
     * `session.tenantId`</b>，且要在同一次请求内任何业务查询之前完成。现有口径见
     * `SysUserServiceImpl#login`（主站）、`PdaAuthController`（仓库端）、
     * `ClientAuthController`（打印端）、`MallAuthServiceImpl#login`（商城 C 端）。
     * 漏写不会再表现为「多看到数据」，而是该会话查什么都为空——排查时先查这里。
     * </p>
     * <p>「未登录请求不得触达业务数据」的防线在<b>上游</b>，不在本方法：
     * ① `SaTokenConfig` 的 SaInterceptor 除白名单外一律要求登录（未登录在 Controller 之前就被拒，
     * 根本走不到 Service/SQL）；② 白名单内的接口必须<b>自行</b>校验归属——例如
     * `SseNotificationController` 用 `StpUtil.getLoginIdByToken` 自校验、
     * `FileAccessController` 用 URL 中的 tenantId 做路径隔离。
     * <b>结论：往 SaTokenConfig 白名单里新增任何接口时，必须同时确认该接口自身有归属校验。</b>
     * </p>
     */
    private boolean shouldSkip() {
        // ① 平台超管**不再整体豁免**（2026-10-02 改造）：它的租户由
        //    `getCurrentTenantIdValue()` 给出 —— 选定了活动租户就注入该租户；
        //    **没选定时回退到它的会话租户**（admin 是 tenant 1，见 AuthController 登录时写 session）。
        //
        //    ⚠️ 注意与实际行为对齐（2026-10-02 复核订正）：这里**不是**"返回 null ⇒ fail-closed ⇒
        //    查不到、必须选租户"。回退意味着读是**单租户、可归因**的（比旧的全租户混排好），
        //    但"没选租户也能读写租户 1"这件事必须靠**写入侧**拦，见 processInsert 的表级守卫。
        //    旧行为（豁免 ⇒ 跨租户混合视图）已废，理由见方法头 javadoc 第①条。
        // ② 已解析出租户（普通用户的会话租户 / 超管选定的活动租户）：正常注入。
        if (MyBatisPlusConfig.getCurrentTenantIdValue() != null) {
            return false;
        }
        // ③ 没有租户上下文 —— 这里必须区分「认证前」和「认证后却没带租户」，
        //    把两者一视同仁正是平台-BREAK-01 的 fail-open：
        //
        //      · 认证前（未登录）：登录/注册/白名单接口、调度器、@Async 回调等线程里
        //        根本没有会话，**必须跳过**。`sys_user` 已从 IGNORE_TENANT_TABLES 移出，
        //        按用户名/手机号跨租户查账号靠的就是这一条（见下方安全边界注释）。
        //      · 认证后却没有租户：只可能是登录时漏写 `session.tenantId`
        //        （2026-09-20 实测入口：`MallAuthServiceImpl#login`、已被 PDA/打印端沿用），
        //        此时若一并跳过，该会话对本库**所有租户表**都是可读可写的——即 fail-open。
        //        故这里**不跳过**：父类会注入 `tenant_id = null`（PostgreSQL 中恒为 UNKNOWN，
        //        不等同于任何行），效果是 fail-closed：查不到、改不到，而不是全租户可见。
        //
        //    代价（须知悉）：漏写租户的登录入口会表现为「登录成功但列表全空」，
        //    而不是「看到别人的数据」。这是有意的取舍——宁可少数据，不可串租户。
        return !isLoggedInSafely();
    }

    /** 读会话登录态；无 Web 请求上下文（调度器/异步线程）时按「未登录」处理，不抛异常。 */
    private boolean isLoggedInSafely() {
        try {
            return StpUtil.isLogin();
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void processSelect(Select select, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processSelect(select, index, sql, obj);
    }

    /**
     * INSERT 的租户盖章**不享受「超管整体豁免」**。
     *
     * <p><b>为什么单独开一条口径（2026-09-26 实测定性）</b>：
     * 写路径上，本仓长期存在一条错误认知 ——「tenant_id 由 `MetaObjectHandler.insertFill` 自动盖章」。
     * 实际不成立：MyBatis 构建语句时，`BaseStatementHandler` 先 `mappedStatement.getBoundSql()`
     * （MP 生成的 `<if test="et.tenantId != null">tenant_id,</if>` 在这一步就**定稿**），
     * 之后才 `newParameterHandler()`；而 MP 的填充发生在 `MybatisParameterHandler` 的构造参数求值里。
     * ⇒ **对没有标 `@TableField(fill = ...)` 的普通字段（`tenantId` 正是），insertFill 的赋值
     * 永远进不了 SQL**。全仓只有 `mall/b2b/model/BaseEntity` 与 `ApiAccessLog` 两处给 tenantId 标了 fill，
     * 其余 439 处能正确落租户的写入**全部是业务代码显式 `setTenantId(...)`**。
     *
     * <p>于是：只要没有可解析的租户，新行就落到 `tenant_id` 列默认值 **0**，对自己租户不可见，
     * 全程无报错、无日志。2026-09-18 起 `biz_party`（客户/会员建档，唯一只依赖 fill 的路径）
     * 持续落 0，正是此因；`tools/e2e-marketing.cjs` 的前置守卫因此长期失败。
     *
     * <p>所以写路径的判据是：**只要「已登录」就必须有租户，否则 fail-closed 拒绝写入**。
     * 「解析不出租户」不再一律跳过 —— 只有**未登录**（种子/登录链路/无租户上下文的调度线程）
     * 才跳过，由调用方显式指定租户。调用方已显式 `setTenantId` 时，
     * 父类 `ignoreInsert` 会因列已存在而跳过，原值不会被覆盖。
     *
     * <p>2026-10-02 补：平台超管改造为「按活动租户注入」后，走的是"回退会话租户"这条路 ——
     * 已登录、租户非 null，所以**不会**落到上面「拒绝写入」那支（那段守卫只对"登录了却连会话租户
     * 都没有"的漏写链路生效）。于是另加一道**表级守卫**（见方法体后半段）：
     * 「业务表 + 超管未选定租户 + 调用方没显式盖章」⇒ 拒绝，避免业务数据静默落进平台租户。
     */
    @Override
    protected void processInsert(Insert insert, int index, String sql, Object obj) {
        if (MyBatisPlusConfig.getCurrentTenantIdValue() == null) {
            if (isLoggedInSafely()) {
                throw BusinessException.badRequest(
                        "未选定租户，已拒绝写入业务数据：平台超管请先切换到目标租户再操作"
                                + "（见 /api/tenant-context/switch）");
            }
            // 未登录：种子 / 登录链路 / 无租户上下文的调度线程，跳过盖章
            return;
        }
        // 2026-10-02 补：超管**未选定活动租户**时，getCurrentTenantIdValue() 会回退到它的会话租户
        // （admin 是 tenant 1）⇒ 若照旧盖章，新建的业务数据会**静默落进平台租户**。
        // 这里对「业务表 + 未显式盖章」的组合直接拒绝，把问题暴露在第一次写入时：
        //   · 平台表（忽略清单里的 sys_* 等）照旧 —— 否则连租户/菜单/权限都建不出来；
        //   · 调用方**已显式 setTenantId** 的一律放行（列已存在，父类 ignoreInsert 本就跳过覆盖）——
        //     租户开通、部门/角色模板复制、审批回调等流程都靠这条，不能被误伤。
        String table = tableNameOf(insert);
        if (table != null
                && !MyBatisPlusConfig.isTenantIgnoredTable(table)
                && MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant()
                && !hasExplicitTenantColumn(insert)) {
            throw BusinessException.badRequest(
                    "平台超管尚未选定租户：请先在顶部切到目标租户，再写入业务数据（表 " + table + "）");
        }
        super.processInsert(insert, index, sql, obj);
    }

    /** 取 INSERT 的目标表名（小写、去引号与 schema 前缀）；取不到返回 null（当作"判不出"处理）。 */
    private static String tableNameOf(Insert insert) {
        try {
            String name = insert.getTable() == null ? null : insert.getTable().getName();
            if (name == null || name.isBlank()) {
                return null;
            }
            int dot = name.lastIndexOf('.');
            return (dot >= 0 ? name.substring(dot + 1) : name).replace("\"", "").trim().toLowerCase();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * INSERT 的列里是否已包含 tenant_id（= 调用方显式盖了章）。
     *
     * <p>与父类 {@code ignoreInsert} 同一判据：列已存在时父类不会覆盖原值，所以这种写入
     * 是有明确归属的，不该被"未选定租户"守卫拦下。</p>
     */
    private static boolean hasExplicitTenantColumn(Insert insert) {
        try {
            if (insert.getColumns() == null) {
                return false;
            }
            return insert.getColumns().stream()
                    .anyMatch(c -> c != null && c.getColumnName() != null
                            && "tenant_id".equalsIgnoreCase(c.getColumnName().replace("\"", "").trim()));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void processUpdate(Update update, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processUpdate(update, index, sql, obj);
    }

    @Override
    protected void processDelete(Delete delete, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processDelete(delete, index, sql, obj);
    }
}
