package cn.aiedge.integration.ipaas.service;

import java.util.Locale;
import java.util.Set;

/**
 * 运行状态 / 触发方式 / 同步类型的**取值域与归一化**（纯静态，可直接单测）。
 *
 * <p>取值域与两处是同一份口径，改一处必须三处一起改：</p>
 * <ol>
 *   <li>迁移 {@code V11.754.0__IPAAS_Sync_Observability.sql} 的列注释；</li>
 *   <li>引擎 {@code sync-engine/core/job_recorder.py} 的常量；</li>
 *   <li>本类。</li>
 * </ol>
 *
 * <p><b>为什么不散在服务里写字符串</b>：状态是「写-读」两侧的契约，
 * 一处笔误（{@code succeed} vs {@code success}）不会报错，只会让看板悄悄少算一类 ——
 * 这种错只有把取值域收成一个地方、再用单测钉住才防得住。</p>
 */
public final class IpaasJobStatus {

    // ── 运行状态 ──
    public static final String QUEUED = "queued";
    public static final String RUNNING = "running";
    public static final String SUCCESS = "success";
    public static final String PARTIAL = "partial";
    public static final String FAILED = "failed";
    public static final String CANCELLED = "cancelled";
    /** 引擎的「没跑起来」（配置停用/正被占用）；落到本系统的 job 行时按 {@link #CANCELLED} 之外单独保留 */
    public static final String SKIPPED = "skipped";

    public static final Set<String> JOB_STATUSES =
            Set.of(QUEUED, RUNNING, SUCCESS, PARTIAL, FAILED, CANCELLED, SKIPPED);

    /** 「还在跑」的状态：它们的 finished_at 必然为空，看板算 runningJobs 用 */
    public static final Set<String> ACTIVE_STATUSES = Set.of(QUEUED, RUNNING);

    // ── 触发方式 ──
    public static final String TRIGGER_MANUAL = "manual";
    public static final String TRIGGER_CRON = "cron";
    public static final String TRIGGER_API = "api";
    public static final String TRIGGER_RETRY = "retry";
    public static final Set<String> TRIGGER_TYPES =
            Set.of(TRIGGER_MANUAL, TRIGGER_CRON, TRIGGER_API, TRIGGER_RETRY);

    // ── 同步类型 ──
    public static final String SYNC_INCREMENTAL = "incremental";
    public static final String SYNC_FULL = "full";
    /** 本地补齐（不重拉源系统） */
    public static final String SYNC_REPAIR = "repair";
    /** 基础资料整档 */
    public static final String SYNC_MASTER = "master";
    /** 先补本地遗漏再增量（引擎的 /api/sync/update） */
    public static final String SYNC_UPDATE = "update";
    public static final Set<String> SYNC_TYPES =
            Set.of(SYNC_INCREMENTAL, SYNC_FULL, SYNC_REPAIR, SYNC_MASTER, SYNC_UPDATE);

    private IpaasJobStatus() {
    }

    /**
     * 归一「运行状态」：大小写不敏感、未知值一律 {@code null}（调用方据此报 400 而不是静默查空）。
     *
     * <p>查询过滤用：非法状态当成「不过滤」比当成「查不到」更安全 ——
     * 查不到会让用户以为「真的没有失败」。</p>
     */
    public static String normalizeStatus(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return JOB_STATUSES.contains(v) ? v : null;
    }

    /**
     * 归一「同步类型」：空 → {@code incremental}；未知值返回 {@code null}（由调用方报 400）。
     *
     * <p>默认增量是刻意的：全量重灌几十万行只该由人显式点「全量」，不能因为没传参就跑起来。</p>
     */
    public static String normalizeSyncType(String raw) {
        if (raw == null || raw.isBlank()) {
            return SYNC_INCREMENTAL;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (SYNC_TYPES.contains(v)) {
            return v;
        }
        // 引擎与旧前端都用过 "full" / "incremental"，也见过 "increment" 这种简写
        if ("increment".equals(v) || "incre".equals(v)) {
            return SYNC_INCREMENTAL;
        }
        if ("all".equals(v)) {
            return SYNC_FULL;
        }
        return null;
    }

    /** 状态是否「还在跑」（看板 runningJobs、以及 jobs 详情里的 finished 判定用）。 */
    public static boolean isActive(String status) {
        return status != null && ACTIVE_STATUSES.contains(status.trim().toLowerCase(Locale.ROOT));
    }

    /** 状态是否算「跑通了」（成功率的分母/分子口径：只有 success 计入成功）。 */
    public static boolean isSuccess(String status) {
        return SUCCESS.equalsIgnoreCase(status == null ? null : status.trim());
    }

    /**
     * 成功率 = success / (success + failed + partial)，保留两位小数。
     *
     * <p>刻意**不**用「成功 / 全部」：{@code queued}/{@code running}/{@code cancelled}
     * 既不算成功也不算失败，把它们放进分母会让「今天只跑了一单还没跑完」显示成功率 0%，
     * 读的人会以为同步全挂了。分母为 0 时返回 0（而不是 NaN）。</p>
     */
    public static double successRate(long success, long failed) {
        long denominator = success + failed;
        if (denominator <= 0) {
            return 0.0;
        }
        double rate = (double) success / (double) denominator;
        return Math.round(rate * 100.0) / 100.0;
    }
}
