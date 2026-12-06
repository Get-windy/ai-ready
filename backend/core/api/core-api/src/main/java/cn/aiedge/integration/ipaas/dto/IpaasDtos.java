package cn.aiedge.integration.ipaas.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外链同步 iPaaS 控制台（{@code /api/v1/sync-ipaas/**}）的请求 / 响应 DTO。
 *
 * <p>集中放一个文件：这些结构只被本模块使用、字段少且互相引用，拆十几个文件反而难找。</p>
 *
 * <p><b>id 一律按字符串序列化</b>：主键与租户号是 19 位雪花号，走 JSON number 到前端会被
 * JS 的 double 截断（{@code …2145} → {@code …2100}），回传后按 id 操作会静默落空 ——
 * 与 {@code SyncDataSourceConfig} / {@code MappingDtos} 同一口径。</p>
 */
public final class IpaasDtos {

    private IpaasDtos() {
    }

    // ══════════════════════════ ① 看板 ══════════════════════════

    /**
     * {@code GET /dashboard} 的响应。
     *
     * <p>契约字段顺序固定；{@code recentJobs} / {@code recentErrors} 只是「最近几条」的预览，
     * 完整列表走 {@code /jobs} 与 {@code /errors}。</p>
     */
    @Data
    public static class DashboardVO {
        /** 本租户的同步配置条数（每个租户至多 1 条，这里给的是真实计数而不是布尔） */
        private long configCount;
        /** 进行中（queued/running）的运行数 */
        private long runningJobs;
        private long todayJobs;
        private long todaySuccess;
        private long todayFailed;
        /** 今日已同步记录数（records_synced 之和） */
        private long todayRecords;
        /** 错误队列里待处理（pending/retrying）的条数 */
        private long errorOpen;
        /** 错误队列里已放弃（dead）的条数 */
        private long errorDead;
        /** 成功率（0~1，两位小数）；今日无运行时为 0 */
        private double successRate;
        private List<JobVO> recentJobs = new ArrayList<>();
        private List<Map<String, Object>> recentErrors = new ArrayList<>();
    }

    // ══════════════════════════ ② 连接器 ══════════════════════════

    /** {@code GET /connectors} 的单行；{@code capabilities} / {@code schemaJson} 是 jsonb 对象。 */
    @Data
    public static class ConnectorVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        private String connectorCode;
        private String connectorName;
        private String connectorType;
        private String adapter;
        private String version;
        private Map<String, Object> capabilities = new LinkedHashMap<>();
        private Map<String, Object> schemaJson = new LinkedHashMap<>();
        private Integer status;
    }

    // ══════════════════════════ ③④ 运行与步骤 ══════════════════════════

    /** 一次同步运行的对外视图（{@code sync_job} 的一行）。 */
    @Data
    public static class JobVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long tenantId;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long configId;
        private String jobId;
        private String sourceType;
        private String syncType;
        private String triggerType;
        private String status;
        /** 单据类型数组（jsonb）；老数据可能为空数组 */
        private List<String> billTypes = new ArrayList<>();
        private Integer totalSteps;
        private Integer finishedSteps;
        private Long recordsTotal;
        private Long recordsSynced;
        private Long recordsCreated;
        private Long recordsUpdated;
        private Long recordsSkipped;
        private Long recordsFailed;
        private LocalDateTime startedAt;
        private LocalDateTime finishedAt;
        private Long durationMs;
        private String errorMessage;
    }

    /** {@code GET /jobs/{jobId}}：运行汇总 + 步骤明细（步骤按 {@code sync_history} 原字段返回）。 */
    @Data
    public static class JobDetailVO {
        private JobVO job;
        private List<Map<String, Object>> steps = new ArrayList<>();
    }

    /** {@code POST /jobs/trigger} 的请求体。 */
    @Data
    public static class TriggerRequest {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long configId;
        /** full / incremental（默认 incremental）；master / update 也接受，见服务层归一 */
        private String syncType;
        /** 只跑这些单据类型；空 = 按配置或引擎的全集 */
        private List<String> billTypes;
        /** 强制重拉（跳过「上次已完整同步」的判断） */
        private Boolean force;
    }

    /** {@code POST /jobs/trigger} 的响应。 */
    @Data
    public static class TriggerResultVO {
        /** 本次运行在**本系统**里的 jobId（即 {@code sync_job.job_id}，也是同步历史的 job_id） */
        private String jobId;
        private String status;
        private String message;
        /** 引擎侧异步任务的 id（当前引擎自己生成、与本地 jobId 不同，供排查用；可能为空） */
        private String engineJobId;
    }

    // ══════════════════════════ ⑤ 错误队列 ══════════════════════════

    /** {@code GET /errors} 的单行（{@code sync_dead_letter} 的对外投影）。 */
    @Data
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public static class ErrorVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long tenantId;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long configId;
        private String jobId;
        private String billType;
        private Integer pageNo;
        private String billId;
        /** FETCH / WRITE / VALIDATE / UNKNOWN（引擎归类；老行为 null） */
        private String errorType;
        private String errorMessage;
        private String errorDetail;
        /** 失败上下文快照（jsonb，口令类字段引擎已剥离）；无则 null */
        private Map<String, Object> payload;
        private Integer attempts;
        private String status;
        private LocalDateTime createdAt;
        private LocalDateTime lastAttemptAt;
        private LocalDateTime nextRetryAt;
        private LocalDateTime resolvedAt;
    }

    // ══════════════════════════ ⑥ 调度 ══════════════════════════

    /** {@code GET /schedules} 的单行：「这个配置会不会自己跑、按什么频率跑、上次/下次什么时候跑」。 */
    @Data
    public static class ScheduleVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long configId;
        private String configName;
        private String sourceType;
        /** 5 段 crontab（引擎 APScheduler 口径） */
        private String syncCron;
        /** 1 = 允许无人触发的定时运行 */
        private Integer autoSyncEnabled;
        /** 配置状态：0 禁用 / 1 启用（字符串化给前端直接显示） */
        private String status;
        /** 上次运行开始时刻（取自最近一次 sync_job，没有则取配置的 last_sync_time） */
        private LocalDateTime lastRunAt;
        /**
         * 下次运行时刻（按 {@code Asia/Shanghai} 计算）。
         *
         * <p>计算口径：{@code CronExpression.parse("0 " + syncCron).next(now)} —— 5 段 crontab 补秒位后
         * 交给 Spring 算（见 {@code SyncCronHelper}）。**只有「配置启用 且 autoSyncEnabled=1」时才有值**；
         * 其余情况（停用 / 未开自动同步 / cron 非法 / cron 永不触发）一律 {@code null}。</p>
         */
        private LocalDateTime nextRunAt;
        /**
         * cron 解析失败的原因（仅有错时出现）；{@code null} 表示 cron 没问题。
         *
         * <p>为什么不干脆抛 400：一条配置的 cron 写错，不该让整个调度页看不到其余配置 ——
         * 前端在那一行显示红色提示才是正确反馈。</p>
         */
        private String cronError;
    }

    // ══════════════════════════ ⑦ 趋势 ══════════════════════════

    /** {@code GET /metrics?days=N} 的一行（按自然日）。 */
    @Data
    public static class MetricVO {
        /** yyyy-MM-dd */
        private LocalDate date;
        private long jobs;
        private long success;
        private long failed;
        private long records;
        /** 当天**新增**的错误队列条数（与「还剩多少没解决」是两个问题） */
        private long errors;
    }

    // ══════════════════════════ ⑧ 健康 ══════════════════════════

    /** {@code GET /health}：引擎状态（{@code rps} / {@code paused} 取不到时不带，前端保持现值）。 */
    @Data
    public static class HealthVO {
        private boolean running;
        private Boolean paused;
        private Double rps;
    }
}
