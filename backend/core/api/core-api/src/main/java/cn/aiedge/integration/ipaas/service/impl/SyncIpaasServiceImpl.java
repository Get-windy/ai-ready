package cn.aiedge.integration.ipaas.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.ipaas.dto.IpaasDtos;
import cn.aiedge.integration.ipaas.entity.SyncConnector;
import cn.aiedge.integration.ipaas.entity.SyncJob;
import cn.aiedge.integration.ipaas.entity.SyncJobStep;
import cn.aiedge.integration.ipaas.mapper.SyncConnectorMapper;
import cn.aiedge.integration.ipaas.mapper.SyncErrorQueueMapper;
import cn.aiedge.integration.ipaas.mapper.SyncJobMapper;
import cn.aiedge.integration.ipaas.mapper.SyncJobStatsMapper;
import cn.aiedge.integration.ipaas.mapper.SyncJobStepMapper;
import cn.aiedge.integration.ipaas.service.IpaasJobStatus;
import cn.aiedge.integration.ipaas.service.IpaasMapper;
import cn.aiedge.integration.ipaas.service.IpaasPaging;
import cn.aiedge.integration.ipaas.service.SyncIpaasService;
import cn.aiedge.integration.mapping.entity.SyncSourceSchemaField;
import cn.aiedge.integration.mapping.mapper.SyncSourceSchemaFieldMapper;
import cn.aiedge.integration.mapper.SyncDataSourceConfigMapper;
import cn.aiedge.integration.model.SyncDataSourceConfig;
import cn.aiedge.integration.service.SyncEngineLauncher;
import cn.aiedge.integration.service.impl.SyncConfigServiceImpl;
import cn.aiedge.integration.service.impl.SyncCronHelper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 外链同步 iPaaS 控制台的服务实现。
 *
 * <h3>租户边界（本类最重要的一条口径）</h3>
 * <p>{@link #tenantScope()} 是**唯一**的租户来源，取值与租户插件完全一致
 * （{@link MyBatisPlusConfig#getCurrentTenantIdValue()}：平台超管取「活动租户」，其余取会话租户）。
 * 为什么不用「从 SaToken session 读 tenantId」那种写法：那会与插件算出两个值 ——
 * 平台超管切换租户后，读接口被插件按活动租户过滤、写 / 手写 SQL 却按会话租户过滤，
 * 表现为「列表里有这行，点进去 404」。取到 {@code null}（未登录/调度线程）时返回 -1，
 * 匹配不到任何行 —— 宁可空列表，也不跨租户泄漏（与 {@code SyncDeadLetterController} 同口径）。</p>
 *
 * <h3>手动触发的 jobId 口径（必须读）</h3>
 * <p>运行 id 统一使用**引擎返回的 jobId**。引擎侧已经在 {@code _run_job} 里用同一个
 * jobId 写 {@code sync_job} / {@code sync_history.job_id} / 错误队列，后端若再签发一个
 * 不同的 id，页面上的运行会永远停在 running、步骤恒为空（2026-12-05 实测过这个不一致）。</p>
 *
 * <p>后端登记运行使用「插入失败即视为引擎已先写」的幂等策略：引擎通常比本方法更早写入
 * （它在受理后立即 start_job），所以 {@code insert} 撞唯一索引是正常并发，不是故障；
 * 此时只要按 jobId 查得到行就直接返回成功，不覆盖引擎写入的统计。</p>
 *
 * <h3>为什么「触发」不包事务</h3>
 * <p>本类的方法里既有「先写一行再调外部引擎」的（{@link #trigger}），也有「读多写少」的聚合查询。
 * 整个服务挂 {@code @Transactional} 会把**外部 HTTP 调用**放进事务窗口（引擎冷启动可能等十几秒，
 * 期间占着数据库连接），而写失败已经由 job 行状态如实反映。所以这里不加类级事务注解：
 * 单条 update/insert 自带事务语义，够用且不会把外部调用卷进去。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SyncIpaasServiceImpl implements SyncIpaasService {

    /** 取不到租户时用的哨兵值：匹配不到任何行（宁可空列表，不跨租户） */
    private static final long NO_TENANT = -1L;

    /** 看板「最近运行」「最近错误」各取几条：够用户一眼判断状态，再多就该去列表页 */
    private static final int DASHBOARD_RECENT_JOBS = 5;
    private static final int DASHBOARD_RECENT_ERRORS = 5;

    /** 运行详情里回退查找历史行的时间窗（引擎未挂 job_id 时的兜底） */
    private static final int STEP_FALLBACK_WINDOW_MINUTES = 30;

    /** 趋势查询的最大天数：再长图也读不出来，还白扫表 */
    private static final int MAX_METRIC_DAYS = 90;

    /** 触发后在内存里保留「引擎 jobId」的时长意义不大，这里只做一次即时映射，不做缓存 */

    private final SyncJobMapper jobMapper;
    private final SyncJobStepMapper stepMapper;
    private final SyncConnectorMapper connectorMapper;
    private final SyncJobStatsMapper statsMapper;
    private final SyncErrorQueueMapper errorQueueMapper;
    private final SyncDataSourceConfigMapper configMapper;
    private final SyncEngineLauncher engineLauncher;
    /** 源字段目录（连接器 Schema 摘要的数据来源） */
    private final SyncSourceSchemaFieldMapper schemaFieldMapper;

    // ══════════════════════════ 租户上下文 ══════════════════════════

    /**
     * 当前数据租户 —— 与租户插件**同一个来源**（{@link MyBatisPlusConfig#getCurrentTenantIdValue()}）。
     *
     * <p>平台超管切换租户时，这里拿到的就是活动租户，因此「看板/列表/错误队列」与
     * 「按 id 操作」两边的过滤值不会打架。</p>
     */
    private Long tenantScope() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        return tenantId == null ? NO_TENANT : tenantId;
    }

    private Long currentUserId() {
        try {
            return cn.dev33.satoken.stp.StpUtil.isLogin() ? cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ══════════════════════════ ① 看板 ══════════════════════════

    @Override
    public IpaasDtos.DashboardVO dashboard() {
        Long tenantId = tenantScope();
        LocalDate today = LocalDate.now();
        LocalDateTime from = today.atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();

        IpaasDtos.DashboardVO vo = new IpaasDtos.DashboardVO();

        // 今日运行汇总（单条 SQL；区间半开）
        Map<String, Object> todayStats = statsMapper.selectJobSummary(tenantId, from, to);
        long todaySuccess = IpaasMapper.toLong(value(todayStats, "success"));
        long todayFailed = IpaasMapper.toLong(value(todayStats, "failed"));
        vo.setTodayJobs(IpaasMapper.toLong(value(todayStats, "jobs")));
        vo.setTodaySuccess(todaySuccess);
        vo.setTodayFailed(todayFailed);
        vo.setTodayRecords(IpaasMapper.toLong(value(todayStats, "records")));
        vo.setSuccessRate(IpaasJobStatus.successRate(todaySuccess, todayFailed));

        // 进行中：不限当天（昨天启动、还在跑的也必须算进去）
        Map<String, Object> allStats = statsMapper.selectJobSummary(tenantId, null, null);
        vo.setRunningJobs(IpaasMapper.toLong(value(allStats, "running")));

        // 错误队列余量
        Map<String, Object> errorStats = statsMapper.selectErrorSummary(tenantId);
        vo.setErrorOpen(IpaasMapper.toLong(value(errorStats, "open")));
        vo.setErrorDead(IpaasMapper.toLong(value(errorStats, "dead")));

        // 配置条数（配置是租户资产，走 MP 查询 ⇒ 插件自动注入租户条件；
        // 这里仍显式带一次 —— equals 条件是幂等的，显式写出来是为了让「数据归属」在代码里可读）
        Long count = configMapper.selectCount(Wrappers.<SyncDataSourceConfig>lambdaQuery()
                .eq(SyncDataSourceConfig::getTenantId, tenantId));
        vo.setConfigCount(count == null ? 0L : count);

        // 最近运行（插件自动注入租户）
        Page<SyncJob> recentPage = jobMapper.selectPage(new Page<>(1, DASHBOARD_RECENT_JOBS, false),
                Wrappers.<SyncJob>lambdaQuery()
                        .eq(SyncJob::getTenantId, tenantId)
                        .orderByDesc(SyncJob::getStartedAt)
                        .orderByDesc(SyncJob::getId));
        List<IpaasDtos.JobVO> recentJobs = new ArrayList<>();
        for (SyncJob job : recentPage.getRecords()) {
            recentJobs.add(IpaasMapper.toJobVO(job));
        }
        vo.setRecentJobs(recentJobs);

        // 最近错误（只取未解决的：已恢复的留在列表页，不占看板注意力的位置）
        vo.setRecentErrors(recentUnresolvedErrors(tenantId, DASHBOARD_RECENT_ERRORS));
        return vo;
    }

    /** 取一行统计里的某个键；查询返回 {@code null}（不可能，但别让 NPE 打断整页）时返回 {@code null}。 */
    private Object value(Map<String, Object> row, String key) {
        return row == null ? null : row.get(key);
    }

    private List<Map<String, Object>> recentUnresolvedErrors(Long tenantId, int limit) {
        List<Map<String, Object>> rows = errorQueueMapper.selectPage(
                tenantId, null, null, null, limit, 0L);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String status = IpaasMapper.asString(row.get("status"));
            if (status != null && "resolved".equalsIgnoreCase(status.trim())) {
                continue;
            }
            out.add(IpaasMapper.toErrorMap(IpaasMapper.toErrorVO(row)));
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    // ══════════════════════════ ② 连接器 ══════════════════════════

    @Override
    public List<IpaasDtos.ConnectorVO> connectors() {
        List<SyncConnector> rows = connectorMapper.selectAll();
        List<IpaasDtos.ConnectorVO> out = new ArrayList<>();
        for (SyncConnector row : rows) {
            IpaasDtos.ConnectorVO vo = IpaasMapper.toConnectorVO(row);
            // 种子里的 schema_json 是空对象；这里用真实源字段目录生成摘要，
            // 避免「查看 Schema」永远只看到 {}。
            if (vo.getSchemaJson() == null || vo.getSchemaJson().isEmpty()) {
                vo.setSchemaJson(buildConnectorSchema(row));
            }
            out.add(vo);
        }
        return out;
    }

    /**
     * 连接器 Schema 摘要。
     *
     * <p>来源连接器：按 {@code sync_source_schema_field} 汇总「单据类型 → 字段数」，
     * 优先取当前租户采集到的目录，没有则回退平台目录（tenant_id=0）。
     * 目标连接器：目标库结构由 Flyway 与实体定义维护，这里给出明确说明而不是空对象。</p>
     */
    private Map<String, Object> buildConnectorSchema(SyncConnector connector) {
        Map<String, Object> schema = new LinkedHashMap<>();
        String type = connector.getConnectorType() == null
                ? "" : connector.getConnectorType().trim().toUpperCase();
        schema.put("role", type);
        schema.put("adapter", connector.getAdapter());

        if (!"SOURCE".equals(type) || connector.getConnectorCode() == null) {
            schema.put("note", "该连接器不维护源字段目录；目标库结构由 Flyway 迁移与后端实体定义维护");
            return schema;
        }

        Long tenantId = tenantScope();
        List<Map<String, Object>> rows = schemaFieldMapper.selectMaps(
                Wrappers.<SyncSourceSchemaField>query()
                        .select("bill_type AS bill_type", "tenant_id AS tenant_id", "COUNT(*) AS field_count")
                        .eq("source_type", connector.getConnectorCode())
                        .eq("deleted", 0)
                        .and(w -> w.eq("tenant_id", tenantId).or().eq("tenant_id", 0L))
                        .groupBy("bill_type", "tenant_id"));

        // billType -> (tenantId -> fieldCount)：同一单据类型优先本租户，没有则用平台目录
        Map<String, Map<Long, Integer>> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String billType = String.valueOf(row.get("bill_type"));
            Long rowTenant = row.get("tenant_id") == null ? 0L : ((Number) row.get("tenant_id")).longValue();
            int count = row.get("field_count") == null ? 0 : ((Number) row.get("field_count")).intValue();
            counts.computeIfAbsent(billType, k -> new LinkedHashMap<>()).put(rowTenant, count);
        }

        List<Map<String, Object>> billTypes = new ArrayList<>();
        int totalFields = 0;
        for (Map.Entry<String, Map<Long, Integer>> entry : counts.entrySet()) {
            Map<Long, Integer> byTenant = entry.getValue();
            Integer count = byTenant.get(tenantId);
            if (count == null) {
                count = byTenant.get(0L);
            }
            if (count == null) {
                count = byTenant.values().iterator().next();
            }
            totalFields += count;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("billType", entry.getKey());
            item.put("fieldCount", count);
            billTypes.add(item);
        }

        schema.put("sourceType", connector.getConnectorCode());
        schema.put("billTypeCount", billTypes.size());
        schema.put("fieldCount", totalFields);
        schema.put("billTypes", billTypes);
        schema.put("hint", billTypes.isEmpty()
                ? "尚未采集源字段目录；先执行一次同步，或调用 /schema-fields/refresh"
                : "字段目录来自最近一次同步采集；明细见「字段映射 → 源字段」");
        return schema;
    }

    // ══════════════════════════ ③ 运行列表 ══════════════════════════

    @Override
    public Map<String, Object> jobs(String status, String from, String to, Long configId,
                                    Integer pageNum, Integer pageSize) {
        Long tenantId = tenantScope();
        String normalizedStatus = IpaasJobStatus.normalizeStatus(status);
        LocalDateTime fromTime = parseDateTime(from, false);
        LocalDateTime toTime = parseDateTime(to, true);

        LambdaQueryWrapper<SyncJob> wrapper = Wrappers.<SyncJob>lambdaQuery()
                .eq(SyncJob::getTenantId, tenantId)
                .eq(normalizedStatus != null, SyncJob::getStatus, normalizedStatus)
                .eq(configId != null, SyncJob::getConfigId, configId)
                // 半开区间：统一按「开始时间，没有就按创建时间」判
                .ge(fromTime != null, SyncJob::getStartedAt, fromTime)
                .lt(toTime != null, SyncJob::getStartedAt, toTime)
                .orderByDesc(SyncJob::getStartedAt)
                .orderByDesc(SyncJob::getId);

        Page<SyncJob> page = new Page<>(IpaasPaging.normalizePageNum(pageNum),
                IpaasPaging.normalizePageSize(pageSize));
        Page<SyncJob> result = jobMapper.selectPage(page, wrapper);

        List<IpaasDtos.JobVO> records = new ArrayList<>();
        for (SyncJob job : result.getRecords()) {
            records.add(IpaasMapper.toJobVO(job));
        }
        return IpaasPaging.page(records, result.getTotal(), pageNum, pageSize);
    }

    // ══════════════════════════ ④ 运行详情 ══════════════════════════

    @Override
    public IpaasDtos.JobDetailVO job(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            throw BusinessException.badRequest("jobId 不能为空");
        }
        Long tenantId = tenantScope();
        SyncJob job = jobMapper.selectOne(Wrappers.<SyncJob>lambdaQuery()
                .eq(SyncJob::getTenantId, tenantId)
                .eq(SyncJob::getJobId, jobId.trim())
                .last("LIMIT 1"));
        if (job == null) {
            throw BusinessException.notFound("同步运行不存在：jobId=" + jobId);
        }

        IpaasDtos.JobDetailVO vo = new IpaasDtos.JobDetailVO();
        vo.setJob(IpaasMapper.toJobVO(job));

        List<SyncJobStep> steps = stepMapper.selectByJobId(tenantId, job.getJobId());
        if (steps.isEmpty()) {
            steps = fallbackSteps(tenantId, job);
        }
        List<Map<String, Object>> stepRows = new ArrayList<>();
        for (SyncJobStep step : steps) {
            stepRows.add(IpaasMapper.toStepMap(step));
        }
        vo.setSteps(stepRows);
        return vo;
    }

    /**
     * 步骤回退：不是每条运行都能在 {@code sync_history.job_id} 上查到明细。
     *
     * <p>两个真实原因：① 引擎当前版本不挂 job_id（见类注释的口径说明）；
     * ② 老数据早于 V11.754。回退口径是「同配置 + 该运行的开始时间前后半小时内开始的历史行」，
     * 只用于**展示**，不写库 —— 猜错了顶多多显示几行可辨认的历史，比给人一个空列表好。</p>
     */
    private List<SyncJobStep> fallbackSteps(Long tenantId, SyncJob job) {
        if (job.getConfigId() == null) {
            return List.of();
        }
        LocalDateTime anchor = job.getStartedAt() != null ? job.getStartedAt() : job.getCreateTime();
        if (anchor == null) {
            return List.of();
        }
        LocalDateTime from = anchor.minusMinutes(STEP_FALLBACK_WINDOW_MINUTES);
        LocalDateTime to = anchor.plusMinutes(STEP_FALLBACK_WINDOW_MINUTES);
        return stepMapper.selectList(Wrappers.<SyncJobStep>lambdaQuery()
                .eq(SyncJobStep::getTenantId, tenantId)
                .eq(SyncJobStep::getConfigId, job.getConfigId())
                .ge(SyncJobStep::getStartTime, from)
                .le(SyncJobStep::getStartTime, to)
                .orderByAsc(SyncJobStep::getStartTime));
    }

    // ══════════════════════════ ⑤ 手动触发 ══════════════════════════

    @Override
    public IpaasDtos.TriggerResultVO trigger(IpaasDtos.TriggerRequest request) {
        if (request == null || request.getConfigId() == null) {
            throw BusinessException.badRequest("请指定要同步的配置（configId）");
        }
        Long tenantId = tenantScope();
        // 配置归属校验：selectById 已由插件带上租户条件；这里再显式比一次，
        // 让「别人的 config_id」明确 403 而不是走到引擎侧报「配置不存在」
        SyncDataSourceConfig config = configMapper.selectById(request.getConfigId());
        if (config == null || !tenantId.equals(config.getTenantId())) {
            throw BusinessException.forbidden("同步配置不存在或不属于当前租户");
        }
        // 凭据闸门与「立即同步」同口径（用户口径 2026-10-15：没有账号口令不能同步）。
        // 拦在这里而不是放它去跑失败：引擎拿空账号登录，报的是「登录失败」，会把真正原因盖住。
        if (isBlank(config.getSourceUsername()) || isBlank(config.getSourcePassword())) {
            throw BusinessException.badRequest(
                    "尚未配置同步账号与口令，无法同步。请在「同步配置」里填写并保存后再试"
                            + "（若已清除凭据，重新填写即可恢复同步）");
        }

        String syncType = IpaasJobStatus.normalizeSyncType(request.getSyncType());
        if (syncType == null) {
            throw BusinessException.badRequest("syncType 取值非法：" + request.getSyncType()
                    + "（可选 full=全量 / incremental=增量）");
        }
        List<String> billTypes = cleanBillTypes(request.getBillTypes());
        boolean force = Boolean.TRUE.equals(request.getForce());

        // 引擎按需启停：不在就热启动（上限 ~10s，与「立即同步」同一口径，不能要求用户手动重启系统）
        if (!engineLauncher.ensureRunning()) {
            throw new BusinessException(503,
                    "同步引擎不可用（已尝试自动启动但未就绪）；请查看 backend/sync-engine/logs/ 下的日志");
        }

        // 引擎调用：full → /api/sync/trigger(sync_type=full)；incremental → 同一个端点(sync_type=incremental)。
        // 这两个是引擎**唯一**的「按类型跑单据」入口（/api/sync/update 是「补本地遗漏 + 增量」的组合动作，
        // 语义不同，不在此复用）。
        Map<String, Object> engineResult = callEngine(config.getId(), syncType, billTypes, force);
        String engineJobId = IpaasMapper.asString(engineResult.get("jobId"));
        boolean accepted = Boolean.TRUE.equals(engineResult.get("success"))
                || "running".equalsIgnoreCase(IpaasMapper.asString(engineResult.get("status")));
        String engineMessage = IpaasMapper.asString(engineResult.get("message"));

        if (!accepted) {
            // 引擎明确拒绝（正在跑别的作业 / 参数被拒）：如实抛出，同时不用留一条假 job 行
            throw new BusinessException(502,
                    "同步引擎未受理本次同步：" + (engineMessage == null ? "未知原因" : engineMessage));
        }

        // 登记运行：jobId 必须与引擎一致（口径见类注释），否则运行页永远停在 running。
        String jobId = engineJobId != null && !engineJobId.isBlank()
                ? engineJobId : newJobId(config.getId(), syncType);
        // 实体 bill_types 是 List<Map>（兼容 {code,name} 对象）；这里统一成对象形态，
        // 引擎侧也接受字符串数组，normalizeBillTypes 两种都能读。
        List<Map<String, Object>> billTypeObjects = new ArrayList<>();
        for (String bt : billTypes) {
            billTypeObjects.add(Map.of("code", bt));
        }
        SyncJob job = new SyncJob()
                .setTenantId(tenantId)
                .setConfigId(config.getId())
                .setJobId(jobId)
                .setSourceType(config.getSourceType())
                .setSyncType(syncType)
                .setTriggerType(IpaasJobStatus.TRIGGER_MANUAL)
                .setStatus(IpaasJobStatus.RUNNING)
                .setBillTypes(billTypeObjects)
                .setTotalSteps(billTypeObjects.size())
                .setFinishedSteps(0)
                .setRecordsTotal(0L)
                .setRecordsSynced(0L)
                .setRecordsCreated(0L)
                .setRecordsUpdated(0L)
                .setRecordsSkipped(0L)
                .setRecordsFailed(0L)
                .setStartedAt(LocalDateTime.now())
                .setCreatedBy(currentUserId())
                .setDeleted(0)
                .setVersion(0);
        try {
            jobMapper.insert(job);
        } catch (Exception e) {
            // 并发下引擎可能已经先写了同一 jobId（它的 start_job 是 upsert）。
            // 这时按 jobId 能查到行就是正常情况，不能报「观测缺一行」误导用户。
            SyncJob existing = null;
            try {
                existing = jobMapper.selectOne(Wrappers.<SyncJob>lambdaQuery()
                        .eq(SyncJob::getJobId, jobId)
                        .last("LIMIT 1"));
            } catch (Exception ignored) {
                // 查询失败按原异常处理
            }
            if (existing != null) {
                log.info("同步运行已由引擎登记: jobId={}, engineJobId={}", jobId, engineJobId);
                return buildTriggerResult(jobId, engineJobId, "同步任务已启动，可在「运行记录」查看进度");
            }
            // 运行汇总写失败不该让「已经受理的同步」看起来没发生：
            // 引擎已在跑，如实返回 jobId + 提示观测缺一行（与引擎侧「旁路观测不抛异常」同一立场）
            log.warn("登记同步运行失败（同步已受理，仅缺少观测行）: jobId={}, err={}", jobId, e.getMessage());
            return buildTriggerResult(jobId, engineJobId,
                    "同步已启动（运行汇总登记失败，本次运行的明细可能不完整）");
        }
        log.info("iPaaS 触发同步: tenantId={} configId={} jobId={} engineJobId={} type={} billTypes={} force={}",
                tenantId, config.getId(), jobId, engineJobId, syncType, billTypes, force);
        return buildTriggerResult(jobId, engineJobId, "同步任务已启动，可在「运行记录」查看进度");
    }

    private IpaasDtos.TriggerResultVO buildTriggerResult(String jobId, String engineJobId, String message) {
        IpaasDtos.TriggerResultVO vo = new IpaasDtos.TriggerResultVO();
        vo.setJobId(jobId);
        vo.setStatus(IpaasJobStatus.RUNNING);
        vo.setMessage(message);
        vo.setEngineJobId(engineJobId);
        return vo;
    }

    private boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    /** 单据类型去空白、去重、保序；空列表 = 「按引擎全量清单」，交给引擎自己决定。 */
    private List<String> cleanBillTypes(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            for (String part : item.split(",")) {
                String code = part.trim();
                if (!code.isEmpty() && !out.contains(code)) {
                    out.add(code);
                }
            }
        }
        return out;
    }

    /** 触发引擎（封装成独立方法，便于单测里替换；返回引擎原始响应）。 */
    @SuppressWarnings("unchecked")
    protected Map<String, Object> callEngine(Long configId, String syncType,
                                             List<String> billTypes, boolean force) {
        // 走 SyncEngineLauncher 已有的 HTTP 封装？它只有 update/master/repair 这类专用方法，
        // 没有「按 sync_type 触发」的通用入口 —— 因此这里复用同等口径的直连：
        // 端点、载荷键名（下划线）、超时都与 SyncConfigServiceImpl#triggerSync 保持一致。
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("config_id", configId);
        body.put("sync_type", syncType);
        if (!billTypes.isEmpty()) {
            body.put("bill_types", billTypes);
        }
        if (force) {
            body.put("force", true);
        }
        return EngineHttp.post("/api/sync/trigger", body);
    }

    /** 生成运行 id：人能读（谁/哪条配置/什么时候）+ 随机后缀防同秒撞车（与引擎 new_job_id 同构）。 */
    static String newJobId(Long configId, String syncType) {
        String stamp = LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String rand = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String head = "job_" + (configId == null ? "0" : configId) + "_" + (syncType == null ? "inc" : syncType);
        String id = head + "_" + stamp + "_" + rand;
        // 列宽是 VARCHAR(64)，超了会直接报错；这里按列宽截断（保留尾部随机段更重要，
        // 但随机段在尾部 —— 所以从尾部截，前面都是可读信息）
        return id.length() <= 64 ? id : id.substring(id.length() - 64);
    }

    // ══════════════════════════ ⑥ 错误队列 ══════════════════════════

    @Override
    public Map<String, Object> errors(String status, Long configId, String billType,
                                      Integer pageNum, Integer pageSize) {
        Long tenantId = tenantScope();
        String normalizedStatus = normalizeErrorStatus(status);
        long size = IpaasPaging.normalizePageSize(pageSize);
        long offset = IpaasPaging.offset(pageNum, pageSize);
        String trimmedBillType = billType == null || billType.isBlank() ? null : billType.trim();

        List<Map<String, Object>> rows = errorQueueMapper.selectPage(
                tenantId, normalizedStatus, configId, trimmedBillType, size, offset);
        long total = errorQueueMapper.countPage(tenantId, normalizedStatus, configId, trimmedBillType);

        List<IpaasDtos.ErrorVO> records = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            records.add(IpaasMapper.toErrorVO(row));
        }
        return IpaasPaging.page(records, total, pageNum, pageSize);
    }

    /**
     * 错误队列状态归一：{@code pending/retrying/dead/resolved}；未知值当「不过滤」。
     *
     * <p>为什么未知值不报错：这个页面的默认用途是「看看还剩多少没解决」，
     * 一个脏参数把整页打成 400 只会让人去改地址栏，不会帮他看到数据。</p>
     */
    static String normalizeErrorStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (v) {
            case "pending", "retrying", "dead", "resolved" -> v;
            default -> null;
        };
    }

    // ══════════════════════════ ⑦⑧ 处置 ══════════════════════════

    @Override
    public int retryError(Long id) {
        if (id == null) {
            throw BusinessException.badRequest("错误记录 id 不能为空");
        }
        int affected = errorQueueMapper.retry(id, tenantScope());
        if (affected == 0) {
            // 0 行有两种可能：不存在、或不属于本租户 —— 对调用方是同一件事（看不到就是没有）
            throw BusinessException.notFound("错误记录不存在或不属于当前租户：id=" + id);
        }
        log.info("iPaaS 重投错误记录: id={} tenant={}", id, tenantScope());
        return affected;
    }

    @Override
    public int ignoreError(Long id) {
        if (id == null) {
            throw BusinessException.badRequest("错误记录 id 不能为空");
        }
        int affected = errorQueueMapper.ignore(id, tenantScope(), currentUserId());
        if (affected == 0) {
            throw BusinessException.notFound("错误记录不存在或不属于当前租户：id=" + id);
        }
        log.info("iPaaS 忽略错误记录: id={} tenant={} by={}", id, tenantScope(), currentUserId());
        return affected;
    }

    // ══════════════════════════ ⑨ 调度 ══════════════════════════

    @Override
    public List<IpaasDtos.ScheduleVO> schedules() {
        Long tenantId = tenantScope();
        List<SyncDataSourceConfig> configs = configMapper.selectList(
                Wrappers.<SyncDataSourceConfig>lambdaQuery()
                        .eq(SyncDataSourceConfig::getTenantId, tenantId)
                        .orderByAsc(SyncDataSourceConfig::getId));

        // 每个配置最近一次运行的开始时刻：一次查询取回，不逐配置发 SQL（N+1）
        Map<Long, LocalDateTime> lastRunAt = new HashMap<>();
        if (!configs.isEmpty()) {
            List<SyncJob> recentJobs = jobMapper.selectList(Wrappers.<SyncJob>lambdaQuery()
                    .eq(SyncJob::getTenantId, tenantId)
                    .isNotNull(SyncJob::getStartedAt)
                    .orderByDesc(SyncJob::getStartedAt)
                    .last("LIMIT 500"));
            for (SyncJob job : recentJobs) {
                if (job.getConfigId() != null) {
                    lastRunAt.putIfAbsent(job.getConfigId(), job.getStartedAt());
                }
            }
        }

        List<IpaasDtos.ScheduleVO> out = new ArrayList<>();
        for (SyncDataSourceConfig config : configs) {
            IpaasDtos.ScheduleVO vo = new IpaasDtos.ScheduleVO();
            vo.setConfigId(config.getId());
            vo.setConfigName(config.getDisplayName() != null ? config.getDisplayName() : config.getSourceType());
            vo.setSourceType(config.getSourceType());
            vo.setSyncCron(config.getSyncCron());
            vo.setAutoSyncEnabled(config.getAutoSyncEnabled());
            vo.setStatus(config.getStatus() == null ? null : String.valueOf(config.getStatus()));
            LocalDateTime last = lastRunAt.get(config.getId());
            vo.setLastRunAt(last != null ? last : config.getLastSyncTime());
            // nextRunAt：**只有「配置启用 且 开了自动同步」才有意义** —— 停用的配置、
            // 或租户没显式打开定时（auto_sync_enabled=0，R6 的默认值）时，引擎根本不会注册 job，
            // 算出来的时间只会误导人「它待会儿会自己跑」。
            boolean enabled = config.getStatus() != null && config.getStatus() == 1;
            boolean autoOn = config.getAutoSyncEnabled() != null && config.getAutoSyncEnabled() == 1;
            if (enabled && autoOn) {
                String cron = config.getSyncCron();
                LocalDateTime next = null;
                String error = null;
                if (cron == null || cron.isBlank()) {
                    error = "未设置执行频率（Cron）";
                } else if (!SyncConfigServiceImpl.isValidCrontab5(cron)) {
                    error = "执行频率（Cron）格式不合法：" + cron
                            + "；示例：`0 2 * * *` = 每天 02:00（5 段：分 时 日 月 周）";
                } else {
                    next = SyncCronHelper.next(cron, LocalDateTime.now(SyncCronHelper.CN_ZONE));
                    if (next == null) {
                        // 表达式合法但永远不再触发（如 `0 0 30 2 *` 的 2 月 30 日）
                        error = "执行频率（Cron）在此时间范围内不会再次触发：" + cron;
                    }
                }
                vo.setNextRunAt(next);
                vo.setCronError(error);
            } else {
                vo.setNextRunAt(null);
                vo.setCronError(null);
            }
            out.add(vo);
        }
        return out;
    }

    // ══════════════════════════ ⑩ 趋势 ══════════════════════════

    @Override
    public List<IpaasDtos.MetricVO> metrics(int days) {
        Long tenantId = tenantScope();
        int window = Math.max(1, Math.min(days, MAX_METRIC_DAYS));
        LocalDate endDay = LocalDate.now();
        LocalDate startDay = endDay.minusDays(window - 1L);
        LocalDateTime from = startDay.atStartOfDay();
        LocalDateTime to = endDay.plusDays(1).atStartOfDay();

        Map<LocalDate, IpaasDtos.MetricVO> byDate = new LinkedHashMap<>();
        for (int i = 0; i < window; i++) {
            LocalDate day = startDay.plusDays(i);
            IpaasDtos.MetricVO vo = new IpaasDtos.MetricVO();
            vo.setDate(day);
            byDate.put(day, vo);
        }

        for (Map<String, Object> row : statsMapper.selectDailyTrend(tenantId, from, to)) {
            LocalDate day = toLocalDate(row.get("date"));
            IpaasDtos.MetricVO vo = day == null ? null : byDate.get(day);
            if (vo == null) {
                continue;
            }
            vo.setJobs(IpaasMapper.toLong(row.get("jobs")));
            vo.setSuccess(IpaasMapper.toLong(row.get("success")));
            vo.setFailed(IpaasMapper.toLong(row.get("failed")));
            vo.setRecords(IpaasMapper.toLong(row.get("records")));
        }
        for (Map<String, Object> row : statsMapper.selectDailyErrors(tenantId, from, to)) {
            LocalDate day = toLocalDate(row.get("date"));
            IpaasDtos.MetricVO vo = day == null ? null : byDate.get(day);
            if (vo == null) {
                continue;
            }
            vo.setErrors(IpaasMapper.toLong(row.get("errors")));
        }
        return new ArrayList<>(byDate.values());
    }

    /** PG 的 {@code DATE} 在 JDBC 里可能是 {@code LocalDate}、{@code java.sql.Date} 或字符串。 */
    static LocalDate toLocalDate(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalDate d) {
            return d;
        }
        if (raw instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (raw instanceof java.util.Date d) {
            return d.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }
        String text = String.valueOf(raw).trim();
        if (text.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(text.substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }

    // ══════════════════════════ ⑪ 健康 ══════════════════════════

    @Override
    public IpaasDtos.HealthVO health() {
        IpaasDtos.HealthVO vo = new IpaasDtos.HealthVO();
        boolean running = engineLauncher.isHealthy();
        vo.setRunning(running);
        if (running) {
            Map<String, Object> state = engineLauncher.engineState();
            if (state != null) {
                // 读不到就不带这两个字段（让前端保持现值），**绝不回默认值** ——
                // 那正是「刷新后又变回硬编码速率」那个老问题（见 SyncEngineLauncher#engineState）
                Object paused = state.get("paused");
                if (paused instanceof Boolean b) {
                    vo.setPaused(b);
                } else if (paused != null) {
                    vo.setPaused(Boolean.parseBoolean(String.valueOf(paused)));
                }
                Object rps = state.get("rps");
                if (rps instanceof Number n) {
                    vo.setRps(n.doubleValue());
                } else if (rps != null) {
                    try {
                        vo.setRps(Double.parseDouble(String.valueOf(rps)));
                    } catch (NumberFormatException ignored) {
                        // 引擎回了非数值：当作没读到
                    }
                }
            }
        }
        return vo;
    }

    // ══════════════════════════ 日期工具 ══════════════════════════

    /**
     * 解析区间端点：{@code yyyy-MM-dd} / ISO / 带空格三种写法都接住。
     *
     * @param endOfDayForDateOnly true 且只给了日期时取次日 00:00（半开区间的右端点）
     */
    static LocalDateTime parseDateTime(String raw, boolean endOfDayForDateOnly) {
        LocalDate day = SyncIpaasService.parseDate(raw);
        if (day == null) {
            return null;
        }
        boolean dateOnly = raw != null && raw.trim().length() <= 10;
        if (!dateOnly) {
            // 带了时间：按时间解析，避免「to=2026-12-05 08:00:00」被当成整天
            LocalDateTime exact = IpaasMapper.asTime(raw.trim().replace(' ', 'T'));
            if (exact != null) {
                return exact;
            }
        }
        return endOfDayForDateOnly ? day.plusDays(1).atStartOfDay() : day.atStartOfDay();
    }

    // ══════════════════════════ 引擎 HTTP ══════════════════════════

    /**
     * 引擎 HTTP 调用的**最小封装**（只在触发这一处用）。
     *
     * <p>为什么不塞进 {@link SyncEngineLauncher}：那是既有类，本批约束是「旧接口一律不改」；
     * 而这里需要的是「按 sync_type 打 /api/sync/trigger」的通用入口，launcher 里没有
     * （它只有 update/master/repair 这类专用方法）。端点、载荷键名、超时都与
     * {@code SyncConfigServiceImpl#triggerSync} 保持逐字一致，避免两处行为漂移。</p>
     */
    static final class EngineHttp {

        private static final org.springframework.web.client.RestTemplate REST =
                new org.springframework.web.client.RestTemplate();

        private EngineHttp() {
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> post(String path, Map<String, Object> body) {
            String base = baseUrl();
            try {
                org.springframework.http.ResponseEntity<Map> response = REST.postForEntity(
                        base + path, new org.springframework.http.HttpEntity<>(body, jsonHeaders()), Map.class);
                Map<String, Object> result = response.getBody();
                if (result == null) {
                    return Map.of("success", false, "message", "同步引擎返回空响应");
                }
                return result;
            } catch (Exception e) {
                // 网络层失败：如实上报（含引擎地址，排查要的第一条信息就是这个）
                log.warn("触发同步引擎失败: url={}{}, err={}", base, path, e.getMessage());
                return Map.of("success", false,
                        "message", "同步引擎请求失败（" + base + path + "）：" + e.getMessage());
            }
        }

        private static org.springframework.http.HttpHeaders jsonHeaders() {
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
            return headers;
        }

        /** 引擎地址：与 {@code SyncEngineLauncher} 同一个配置项（默认 http://127.0.0.1:9800）。 */
        private static String baseUrl() {
            String configured = System.getProperty("sync-engine.api-url");
            if (configured == null || configured.isBlank()) {
                configured = System.getenv("SYNC_ENGINE_API_URL");
            }
            return configured == null || configured.isBlank() ? "http://127.0.0.1:9800" : configured.trim();
        }
    }

    // 为了让上面的工具在日志/诊断里可读，暴露一个只读视图（无副作用）
    static List<String> knownStatuses() {
        return Arrays.asList(IpaasJobStatus.QUEUED, IpaasJobStatus.RUNNING, IpaasJobStatus.SUCCESS,
                IpaasJobStatus.PARTIAL, IpaasJobStatus.FAILED, IpaasJobStatus.CANCELLED,
                IpaasJobStatus.SKIPPED);
    }

    /** 供 DTO 映射单测与诊断使用：把一行统计里的 OffsetDateTime 之类也接住（PG timestamptz）。 */
    @SuppressWarnings("unused")
    private static LocalDateTime toLocalDateTime(Object raw) {
        if (raw instanceof OffsetDateTime odt) {
            return odt.toLocalDateTime();
        }
        return IpaasMapper.asTime(raw);
    }
}
