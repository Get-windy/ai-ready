package cn.aiedge.base.org;

/**
 * 「组织上下文」的显式持有者（B7-2）。
 *
 * <p><b>它是什么</b>：一次请求内「当前按哪个组织看数据」的**页内 / 请求级**标记，用 ThreadLocal 承载。
 * 组织插件 {@code OrgLineInnerInterceptor} 只在**本上下文非空**时，才给「需要组织维度」的表
 * 注入 {@code org_id = ?} 条件；**上下文为空 ⇒ 一个条件都不注入**（与今天逐字一致，可灰度、可回滚）。</p>
 *
 * <p><b>它不是什么（红线）</b>：这里**不是**「全站当前组织」。设计书 §10.5 已否决顶栏组织切换器，
 * 组织维度一律走**页内**语义 —— 列表/看板按筛选条件、单据头按单据上选的主体。
 * 因此本上下文</p>
 * <ul>
 *   <li><b>绝不写进 Sa-Token 会话</b>（不是会话级状态）；</li>
 *   <li><b>绝不由写入路径读取</b>：单据落库的 {@code org_id} 取自**单据头**字段
 *       （见 {@link OrgAttributionResolver}），组织上下文不参与盖章；</li>
 *   <li>用后必须 {@link #clear()} / 用 try-with-resources 的 {@link #with(Long)} 自动还原，
 *       避免线程复用（Tomcat 线程池 / @Async）时渗到下一个请求。</li>
 * </ul>
 *
 * <p><b>先租户、后组织</b>：本上下文只影响组织维度的注入；{@code tenant_id} 条件永远由租户插件
 * 独立注入，两者叠加 ⇒ 组织过滤绝不可能让 A 租户看到 B 租户的数据。</p>
 *
 * @author AI-Ready Team
 */
public final class OrgContextHolder {

    /** 当前请求选定的组织 id；null = 「全部组织」（不注入组织条件）。 */
    private static final ThreadLocal<Long> ORG_ID = new ThreadLocal<>();

    private OrgContextHolder() {
    }

    /**
     * 设置当前组织上下文；传 null 等价于 {@link #clear()}（回到「全部组织 / 不注入」）。
     */
    public static void set(Long orgId) {
        if (orgId == null) {
            ORG_ID.remove();
        } else {
            ORG_ID.set(orgId);
        }
    }

    /** 读取当前组织上下文；null = 未选定（不注入组织条件）。 */
    public static Long get() {
        return ORG_ID.get();
    }

    /** 当前是否有组织上下文。 */
    public static boolean isPresent() {
        return ORG_ID.get() != null;
    }

    /** 清理当前线程的组织上下文（必须在请求结束时调用）。 */
    public static void clear() {
        ORG_ID.remove();
    }

    /**
     * 以「某组织」为范围执行一段逻辑，退出时自动还原到进入前的状态（含原为 null 的情形）。
     *
     * <p>典型用法（页内筛选）：{@code try (var ignored = OrgContextHolder.with(orgId)) { ...查询... }}</p>
     *
     * @param orgId 目标组织；null 表示不设上下文（本方法对 null 是安全的空操作）
     */
    public static Scope with(Long orgId) {
        Long previous = ORG_ID.get();
        set(orgId);
        return new Scope(previous);
    }

    /**
     * {@link #with(Long)} 返回的作用域：close 时把上下文还原为进入前的值。
     *
     * <p>不用 {@code ThreadLocal.remove()} 一刀切，是因为可能发生嵌套（外层的「全部组织」
     * 与内层某单据的组织）—— 还原语义比清空更安全。</p>
     */
    public static final class Scope implements AutoCloseable {

        private final Long previous;

        private Scope(Long previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            OrgContextHolder.set(previous);
        }
    }
}
