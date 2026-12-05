package cn.aiedge.integration.ipaas.service;

import cn.aiedge.integration.ipaas.dto.IpaasDtos;
import cn.aiedge.integration.ipaas.entity.SyncConnector;
import cn.aiedge.integration.ipaas.entity.SyncJob;
import cn.aiedge.integration.ipaas.entity.SyncJobStep;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实体 → 对外视图的**纯函数**映射（不碰数据库、不碰会话 ⇒ 可直接单测）。
 *
 * <p>把映射从服务里拆出来的理由：这类「字段搬运」最容易出错又最难发现
 * （少搬一个字段，前端那格就是空的，没人报错）。单独成类后能用单测逐字段钉住，
 * 也能被反复复用而不必启动 Spring。</p>
 */
public final class IpaasMapper {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private IpaasMapper() {
    }

    // ══════════════════════════ 运行 ══════════════════════════

    /** {@code sync_job} → {@code JobVO}。{@code null} 原样返回 {@code null}（调用方据此判 404）。 */
    public static IpaasDtos.JobVO toJobVO(SyncJob job) {
        if (job == null) {
            return null;
        }
        IpaasDtos.JobVO vo = new IpaasDtos.JobVO();
        vo.setId(job.getId());
        vo.setTenantId(job.getTenantId());
        vo.setConfigId(job.getConfigId());
        vo.setJobId(job.getJobId());
        vo.setSourceType(job.getSourceType());
        vo.setSyncType(job.getSyncType());
        vo.setTriggerType(job.getTriggerType());
        vo.setStatus(job.getStatus());
        vo.setBillTypes(normalizeBillTypes(job.getBillTypes()));
        vo.setTotalSteps(job.getTotalSteps());
        vo.setFinishedSteps(job.getFinishedSteps());
        vo.setRecordsTotal(job.getRecordsTotal());
        vo.setRecordsSynced(job.getRecordsSynced());
        vo.setRecordsCreated(job.getRecordsCreated());
        vo.setRecordsUpdated(job.getRecordsUpdated());
        vo.setRecordsSkipped(job.getRecordsSkipped());
        vo.setRecordsFailed(job.getRecordsFailed());
        vo.setStartedAt(job.getStartedAt());
        vo.setFinishedAt(job.getFinishedAt());
        vo.setDurationMs(job.getDurationMs());
        vo.setErrorMessage(job.getErrorMessage());
        return vo;
    }

    /**
     * jsonb 数组 → {@code List<String>}。
     *
     * <p>库里存的可能是字符串（引擎写的是 {@code ["601"]}），也可能是对象
     * （写的是 {@code [{"code":"601","name":"销售出库单"}]}）—— 两种都见过，
     * 这里统一压成字符串列表：对象取 {@code code}/{@code billType}/{@code name}，
     * 都取不到就 {@link String#valueOf}。前端拿到的一定是能直接显示的字符串。</p>
     */
    @SuppressWarnings("unchecked")
    public static List<String> normalizeBillTypes(Object raw) {
        List<String> out = new ArrayList<>();
        Collection<?> items;
        if (raw == null) {
            return out;
        } else if (raw instanceof Collection<?> c) {
            items = c;
        } else if (raw instanceof Object[] arr) {
            items = List.of(arr);
        } else {
            // 兜底：某处直接把 JSON 文本塞进来了
            items = parseJsonArrayOfScalars(String.valueOf(raw));
        }
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof Map<?, ?> m) {
                Object code = firstNonNull(m.get("code"), m.get("billType"), m.get("name"), m.get("kind"));
                if (code != null) {
                    out.add(String.valueOf(code));
                }
                continue;
            }
            String text = String.valueOf(item).trim();
            if (!text.isEmpty()) {
                out.add(text);
            }
        }
        return out;
    }

    private static Object firstNonNull(Object... values) {
        for (Object v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Collection<?> parseJsonArrayOfScalars(String text) {
        String trimmed = text.trim();
        if (!trimmed.startsWith("[")) {
            return List.of(trimmed);
        }
        try {
            Object parsed = MAPPER.readValue(trimmed, Object.class);
            if (parsed instanceof Collection<?> c) {
                return c;
            }
        } catch (Exception ignored) {
            // 解析不了就当成单值（上面会 String.valueOf），不抛 —— 展示层不该因为脏数据 500
        }
        return List.of();
    }

    // ══════════════════════════ 步骤 ══════════════════════════

    /**
     * {@code sync_history} 一行 → 前端可直接渲染的 Map。
     *
     * <p>键名用 {@code snake_case}：契约要求「steps 字段按 sync_history 原字段返回」，
     * 前端已经在按列名读。这里只做两件事：① 时间统一成 {@code yyyy-MM-dd HH:mm:ss}
     * （避免 Jackson 全局配置差异）；② 把 {@code null} 留着而不是丢键（表格列不能凭空消失）。</p>
     */
    public static Map<String, Object> toStepMap(SyncJobStep step) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (step == null) {
            return row;
        }
        row.put("id", step.getId() == null ? null : String.valueOf(step.getId()));
        row.put("tenant_id", step.getTenantId() == null ? null : String.valueOf(step.getTenantId()));
        row.put("config_id", step.getConfigId() == null ? null : String.valueOf(step.getConfigId()));
        row.put("config_name", step.getConfigName());
        row.put("source_type", step.getSourceType());
        row.put("sync_direction", step.getSyncDirection());
        row.put("sync_type", step.getSyncType());
        row.put("bill_type", step.getBillType());
        row.put("status", step.getStatus());
        row.put("trigger_type", step.getTriggerType());
        row.put("job_id", step.getJobId());
        row.put("start_time", formatTime(step.getStartTime()));
        row.put("last_activity_at", formatTime(step.getLastActivityAt()));
        row.put("end_time", formatTime(step.getEndTime()));
        row.put("duration_ms", step.getDurationMs());
        row.put("source_total", step.getSourceTotal());
        row.put("pages_fetched", step.getPagesFetched());
        row.put("records_total", step.getRecordsTotal());
        row.put("records_synced", step.getRecordsSynced());
        row.put("records_created", step.getRecordsCreated());
        row.put("records_updated", step.getRecordsUpdated());
        row.put("records_skipped", step.getRecordsSkipped());
        row.put("records_failed", step.getRecordsFailed());
        row.put("error_message", step.getErrorMessage());
        row.put("error_detail", step.getErrorDetail());
        row.put("sync_from", formatTime(step.getSyncFrom()));
        row.put("sync_to", formatTime(step.getSyncTo()));
        row.put("create_time", formatTime(step.getCreateTime()));
        return row;
    }

    /** 统一时间格式：{@code yyyy-MM-dd HH:mm:ss}，{@code null} 保持 {@code null}。 */
    public static String formatTime(LocalDateTime time) {
        if (time == null) {
            return null;
        }
        return time.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    // ══════════════════════════ 连接器 ══════════════════════════

    /** {@code sync_connector} → {@code ConnectorVO}；jsonb 为空时给空对象而不是 {@code null}。 */
    public static IpaasDtos.ConnectorVO toConnectorVO(SyncConnector connector) {
        if (connector == null) {
            return null;
        }
        IpaasDtos.ConnectorVO vo = new IpaasDtos.ConnectorVO();
        vo.setId(connector.getId());
        vo.setConnectorCode(connector.getConnectorCode());
        vo.setConnectorName(connector.getConnectorName());
        vo.setConnectorType(connector.getConnectorType());
        vo.setAdapter(connector.getAdapter());
        vo.setVersion(connector.getVersion());
        vo.setCapabilities(connector.getCapabilities() == null ? new LinkedHashMap<>() : connector.getCapabilities());
        vo.setSchemaJson(connector.getSchemaJson() == null ? new LinkedHashMap<>() : connector.getSchemaJson());
        vo.setStatus(connector.getStatus());
        return vo;
    }

    // ══════════════════════════ 错误队列行 ══════════════════════════

    /**
     * 错误队列的 Map 行 → {@code ErrorVO}。
     *
     * <p>入参来自手写 SQL 的列投影（{@code payload::text AS payload}），所以这里要
     * 自己把 jsonb 文本反序列化、把 PG 可能给出的非 {@code Long}/{@code Integer} 数值
     * （{@code BigInteger} / {@code BigDecimal}）收敛成契约声明的类型 ——
     * 否则 {@code attempts} 到了前端可能是字符串。</p>
     */
    public static IpaasDtos.ErrorVO toErrorVO(Map<String, Object> row) {
        if (row == null) {
            return null;
        }
        IpaasDtos.ErrorVO vo = new IpaasDtos.ErrorVO();
        vo.setId(asLong(row.get("id")));
        vo.setTenantId(asLong(row.get("tenant_id")));
        vo.setConfigId(asLong(row.get("config_id")));
        vo.setJobId(asString(row.get("job_id")));
        vo.setBillType(asString(row.get("bill_type")));
        vo.setPageNo(asInteger(row.get("page_no")));
        vo.setBillId(asString(row.get("bill_id")));
        vo.setErrorType(asString(row.get("error_type")));
        vo.setErrorMessage(asString(row.get("error_message")));
        vo.setErrorDetail(asString(row.get("error_detail")));
        vo.setPayload(asJsonObject(row.get("payload")));
        vo.setAttempts(asInteger(row.get("attempts")));
        vo.setStatus(asString(row.get("status")));
        vo.setCreatedAt(asTime(row.get("created_at")));
        vo.setLastAttemptAt(asTime(row.get("last_attempt_at")));
        vo.setNextRetryAt(asTime(row.get("next_retry_at")));
        vo.setResolvedAt(asTime(row.get("resolved_at")));
        return vo;
    }

    /**
     * {@code ErrorVO} → 看板 {@code recentErrors} 用的 Map。
     *
     * <p>这里手工把 id 转成字符串：VO 字段上的 {@code @JsonSerialize(ToStringSerializer)}
     * 在「作为 Map 的 value 再序列化」时不会生效，直接放 Long 会让 19 位雪花号在前端丢精度。</p>
     */
    public static Map<String, Object> toErrorMap(IpaasDtos.ErrorVO vo) {
        if (vo == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", vo.getId() == null ? null : String.valueOf(vo.getId()));
        map.put("tenantId", vo.getTenantId() == null ? null : String.valueOf(vo.getTenantId()));
        map.put("configId", vo.getConfigId() == null ? null : String.valueOf(vo.getConfigId()));
        map.put("jobId", vo.getJobId());
        map.put("billType", vo.getBillType());
        map.put("pageNo", vo.getPageNo());
        map.put("billId", vo.getBillId());
        map.put("errorType", vo.getErrorType());
        map.put("errorMessage", vo.getErrorMessage());
        map.put("errorDetail", vo.getErrorDetail());
        map.put("payload", vo.getPayload());
        map.put("attempts", vo.getAttempts());
        map.put("status", vo.getStatus());
        map.put("createdAt", vo.getCreatedAt());
        map.put("lastAttemptAt", vo.getLastAttemptAt());
        map.put("nextRetryAt", vo.getNextRetryAt());
        map.put("resolvedAt", vo.getResolvedAt());
        return map;
    }

    /** jsonb 文本 / Map / 其它 → {@code Map}；解析不了返回 {@code null}（展示层不必因此 500）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> asJsonObject(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                Object parsed = MAPPER.readValue(text, Object.class);
                if (parsed instanceof Map<?, ?> m) {
                    return (Map<String, Object>) m;
                }
                Map<String, Object> wrapper = new LinkedHashMap<>();
                wrapper.put("value", parsed);
                return wrapper;
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    // ══════════════════════════ 类型收敛 ══════════════════════════

    public static Long asLong(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Integer asInteger(Object raw) {
        Long value = asLong(raw);
        return value == null ? null : value.intValue();
    }

    public static String asString(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    /** 时间列（{@code timestamp}）→ {@code LocalDateTime}；驱动给的 {@code Timestamp} 也能接住。 */
    public static LocalDateTime asTime(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalDateTime t) {
            return t;
        }
        if (raw instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (raw instanceof java.util.Date d) {
            return LocalDateTime.ofInstant(d.toInstant(), java.time.ZoneId.systemDefault());
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        // PG 文本形如 2026-12-05 10:00:00.123 [可带时区/纳秒]，按前缀解析足够
        String normalized = text.replace(' ', 'T');
        if (normalized.length() > 19) {
            normalized = normalized.substring(0, 19);
        }
        try {
            return LocalDateTime.parse(normalized);
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code BigDecimal}（COUNT/SUM 在 PG 里常见的返回类型）→ {@code long}，{@code null} 当 0。 */
    public static long toLong(Object raw) {
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof BigDecimal bd) {
            return bd.longValue();
        }
        Long v = asLong(raw);
        return v == null ? 0L : v;
    }
}
