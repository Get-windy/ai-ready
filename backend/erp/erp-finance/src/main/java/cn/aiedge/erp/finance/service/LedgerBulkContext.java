package cn.aiedge.erp.finance.service;

/**
 * 总账「批量补记」线程上下文。
 *
 * <p>批量补记历史单据时，逐张凭证过账都会触发 {@code LedgerServiceImpl.postToLedger}
 * 对该凭证涉及的每个科目做一次「科目 × 期间」重算（2 条聚合 SQL + 1 次查询 + 写入）。
 * 19.6 万张单据下这是 O(单据数 × 科目数) 次重算，完全不可用。</p>
 *
 * <p>补记期间置为批量模式后，{@code postToLedger} 直接跳过逐张重算，
 * 等全部凭证生成完毕，再由 {@code LedgerService.rebuildPeriod}
 * 按「科目 × 期间」统一重建一次。</p>
 *
 * <p><b>线程安全</b>：使用 {@link ThreadLocal}，只影响当前线程；
 * 必须在 {@code finally} 中调用 {@link #end()}，它会 {@code remove()}，
 * 避免线程池复用线程时把批量标记泄漏给后续请求。</p>
 */
public final class LedgerBulkContext {

    private static final ThreadLocal<Boolean> BULK = new ThreadLocal<>();

    private LedgerBulkContext() {
    }

    /** 进入批量模式（当前线程）。 */
    public static void begin() {
        BULK.set(Boolean.TRUE);
    }

    /** 退出批量模式并清理 ThreadLocal（必须放在 finally 中）。 */
    public static void end() {
        BULK.remove();
    }

    /** 当前线程是否处于批量补记模式。 */
    public static boolean isBulk() {
        return Boolean.TRUE.equals(BULK.get());
    }
}
