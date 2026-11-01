package cn.aiedge.permission.interceptor;

/**
 * 行级数据权限的「本次查询豁免」开关（ThreadLocal）。
 *
 * <p><b>适用场景</b>：按业务唯一键回查（如 AI 集成按 {@code source + external_order_id}
 * 回查幂等结果）。这类查询的语义是「我刚刚提交的那张单在哪」，不是「浏览列表」；
 * 若仍叠加角色的行级数据范围（仅本人 / 本部门），历史单据或归属人缺失时会被过滤成
 * 「不存在」，导致调用方重复提交（DUPLICATE_ORDER 后又查不到原单）。</p>
 *
 * <p><b>边界</b>：只豁免数据权限，不豁免租户隔离与功能权限 —— 调用方仍必须持有对应
 * {@code xxx:view} 权限，查询条件仍带当前租户。</p>
 *
 * <p><b>使用要求</b>：必须 try/finally 调用 {@link #clear()}，避免线程池复用串请求。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class DataPermissionContext {

    private static final ThreadLocal<Boolean> IGNORE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private DataPermissionContext() {
    }

    /** 当前线程后续的查询/写语句不注入行级数据权限条件。 */
    public static void ignore() {
        IGNORE.set(Boolean.TRUE);
    }

    /** 恢复数据权限过滤（必须在 finally 中调用）。 */
    public static void clear() {
        IGNORE.remove();
    }

    public static boolean isIgnored() {
        return Boolean.TRUE.equals(IGNORE.get());
    }
}
