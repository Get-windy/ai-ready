package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.base.security.StpInterfaceImpl;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.service.ModuleEntitlementService;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 租户删除服务：软删除（数据保留）与硬删除（异步释放该租户数据）。
 *
 * <p><b>为什么硬删不放在 HTTP 请求里</b>：真库有 521 张带 {@code tenant_id} 的表，
 * 还有对象存储/缓存/会话等周边状态。生产级做法是「先终止、再异步 purge」
 * （SAP BTP 的 Pending Deletion、Salesforce 的 Locked→删除、Stripe 的 redaction job
 * 都是这个结构）。同步在请求内跑完全部删除既会超时，也无法安全重试。</p>
 *
 * <p><b>两种语义</b></p>
 * <ul>
 *   <li><b>软删除</b>：{@code sys_tenant.deleted = 1}，停止该租户全部账号与会话；
 *       业务数据、角色、部门、模块授权原样保留，可恢复。</li>
 *   <li><b>硬删除</b>：立即终止（停用账号、踢下线、从列表隐藏）并写入
 *       {@code sys_tenant_deletion_job}；后台任务分批物理删除所有
 *       {@code tenant_id = 目标租户} 的行，最后删除租户主表记录。不可恢复。</li>
 * </ul>
 *
 * <p><b>失败与并发</b>：任务表用部分唯一索引保证「同一租户同时只有一个进行中的任务」；
 * 执行用 {@code FOR UPDATE SKIP LOCKED} 抢占，支持多实例；失败任务 5 分钟后自动重试，
 * 最多 5 次；{@code running} 超过 30 分钟视为进程中断并重新排队。</p>
 *
 * <p><b>磁盘空间</b>：PostgreSQL 的 DELETE 只把空间归还给数据库复用，不会立刻还给操作系统；
 * 真正回收依赖 autovacuum（或后续按 tenant_id 分区 + DROP PARTITION）。本服务不执行
 * {@code VACUUM FULL}（会长时间锁表）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantDeletionService {

    /** 每轮处理多少张表（避免单次调度占用过久）。 */
    private static final int TABLES_PER_RUN = 20;
    /** 单批删除行数。 */
    private static final int DELETE_BATCH = 5000;
    /** 单表单轮最多删几批（达到上限则留到下一轮，天然限流）。 */
    private static final int MAX_BATCHES_PER_TABLE = 2;
    /** 无 tenant_id 的子表/绑定数据，单轮最多清理几批。 */
    private static final int MAX_PRECLEAN_BATCHES = 20;
    /** 失败任务最大重试次数。 */
    private static final int MAX_ATTEMPTS = 5;

    private final TenantMapper tenantMapper;
    private final SysUserMapper sysUserMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ModuleEntitlementService entitlementService;
    private final StpInterfaceImpl stpInterface;

    /**
     * 硬删除冷静期（天）。到期前只「终止」不释放数据，期间可取消或立即清理。
     * 设为 0 表示立即执行（与旧行为一致）。
     */
    @Value("${aiedge.tenant.deletion.grace-days:30}")
    private int graceDays;

    // ==================== 软删除 ====================

    /**
     * 软删除：保留全部数据，只标记租户已删除并停用其账号。
     */
    @Transactional(rollbackFor = Exception.class)
    public void softDelete(Long tenantId) {
        List<Long> userIds = tenantUserIds(tenantId);
        int disabled = sysUserMapper.disableByTenantIgnoreTenant(tenantId);
        evictCaches(tenantId, userIds);
        tenantMapper.deleteById(tenantId);   // SysTenant.deleted 带 @TableLogic
        log.info("租户软删除完成: tenantId={}, 停用账号 {} 个（数据全部保留）", tenantId, disabled);
    }

    // ==================== 硬删除（异步） ====================

    /**
     * 提交硬删除任务：立即终止租户，数据清理由后台任务分批完成。
     *
     * <p>幂等：同一租户已有进行中的任务时直接返回该任务 id，不重复提交。</p>
     *
     * @return 任务 id（前端可轮询进度）
     */
    @Transactional(rollbackFor = Exception.class)
    public long requestHardDelete(Long tenantId) {
        List<Long> active = jdbcTemplate.queryForList(
                "SELECT id FROM sys_tenant_deletion_job "
                        + "WHERE tenant_id = ? AND status IN ('pending','running') LIMIT 1",
                Long.class, tenantId);
        if (!active.isEmpty()) {
            return active.get(0);
        }

        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw BusinessException.notFound("租户不存在");
        }

        // 立即终止：踢出会话、失效缓存，并从租户列表隐藏。
        // ⚠️ 冷静期内**不改用户 status**：取消删除时只需恢复租户本身，
        //    不必猜测哪些账号原本就是禁用的（否则会把人为停用的账号一并启用）。
        List<Long> userIds = tenantUserIds(tenantId);
        evictCaches(tenantId, userIds);
        tenantMapper.deleteById(tenantId);

        // ⚠️ 用 ON CONFLICT DO NOTHING 而不是「捕获唯一键异常再查」：
        //    PostgreSQL 里语句报错后整个事务进入 aborted 状态，catch 住 Java 异常也没用，
        //    后续 SELECT 会直接失败。ON CONFLICT 让并发提交不产生错误。
        List<Long> inserted = jdbcTemplate.queryForList(
                "INSERT INTO sys_tenant_deletion_job "
                        + "(tenant_id, tenant_code, mode, status, execute_after, "
                        + " create_by, create_time, update_time) "
                        + "VALUES (?, ?, 'hard', 'pending', now() + make_interval(days => ?), "
                        + "        ?, now(), now()) "
                        + "ON CONFLICT DO NOTHING RETURNING id",
                Long.class, tenantId, tenant.getTenantCode(),
                Math.max(graceDays, 0), currentUserId());
        Long jobId = inserted.isEmpty()
                ? jdbcTemplate.queryForObject(
                        "SELECT id FROM sys_tenant_deletion_job "
                                + "WHERE tenant_id = ? AND status IN ('pending','running') LIMIT 1",
                        Long.class, tenantId)
                : inserted.get(0);
        log.info("租户硬删除任务已提交: tenantId={}, tenantCode={}, jobId={}, 冷静期 {} 天",
                tenantId, tenant.getTenantCode(), jobId, Math.max(graceDays, 0));
        return jobId;
    }

    /**
     * 后台清理调度：每轮抢占一个任务、处理一小批表，避免长时间占用连接。
     */
    @Scheduled(fixedDelayString = "${aiedge.tenant.deletion-scan-interval-ms:10000}",
            initialDelayString = "${aiedge.tenant.deletion-initial-delay-ms:30000}")
    public void scanAndPurge() {
        resetInterruptedJobs();
        JobRow job = claimJob();
        if (job == null) {
            return;
        }
        try {
            runBatch(job);
        } catch (Exception e) {
            log.error("租户硬删除任务执行失败: jobId={}, tenantId={}, attempts={}",
                    job.id(), job.tenantId(), job.attempts(), e);
            jdbcTemplate.update(
                    "UPDATE sys_tenant_deletion_job SET status='failed', attempts=attempts+1, "
                            + "error_message=?, update_time=now() WHERE id=?",
                    truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 2000), job.id());
        }
    }

    /** 查询某租户最近一次硬删除任务（前端轮询进度）。 */
    public Map<String, Object> latestJob(Long tenantId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, tenant_id AS \"tenantId\", tenant_code AS \"tenantCode\", mode, status, "
                        + "execute_after AS \"executeAfter\", "
                        + "tables_total AS \"tablesTotal\", tables_done AS \"tablesDone\", "
                        + "rows_deleted AS \"rowsDeleted\", attempts, error_message AS \"errorMessage\", "
                        + "create_time AS \"createTime\", finish_time AS \"finishTime\" "
                        + "FROM sys_tenant_deletion_job WHERE tenant_id = ? ORDER BY id DESC LIMIT 1",
                tenantId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 冷静期内取消硬删除：终止任务并恢复租户。
     *
     * <p>此时数据一行都没删（purge 只在 execute_after 到期后才开始），恢复是安全的。
     * 若任务已开始执行则拒绝 —— 半删状态无法可靠回滚。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancelHardDelete(Long tenantId) {
        Map<String, Object> job = latestActiveJob(tenantId);
        if (job == null) {
            throw BusinessException.badRequest("没有可取消的删除任务");
        }
        if (!"pending".equals(job.get("status"))) {
            throw BusinessException.badRequest("任务已开始执行，无法取消");
        }
        int updated = jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET status='cancelled', update_time=now() "
                        + "WHERE id=? AND status='pending'", job.get("id"));
        if (updated == 0) {
            throw BusinessException.badRequest("任务状态已变化，请刷新后重试");
        }
        // 恢复租户（JdbcTemplate 绕过 @TableLogic 的 deleted=1 过滤）
        jdbcTemplate.update("UPDATE sys_tenant SET deleted=0 WHERE id=?", tenantId);
        evictCaches(tenantId, tenantUserIds(tenantId));
        log.info("租户硬删除已取消并恢复: tenantId={}, jobId={}", tenantId, job.get("id"));
    }

    /** 跳过冷静期，立即执行硬删除（仍由后台任务分批完成，不阻塞请求）。 */
    @Transactional(rollbackFor = Exception.class)
    public void executeHardDeleteNow(Long tenantId) {
        int updated = jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET execute_after=now(), update_time=now() "
                        + "WHERE tenant_id=? AND status='pending'", tenantId);
        if (updated == 0) {
            throw BusinessException.badRequest("没有处于等待期的删除任务");
        }
        log.info("租户硬删除已设为立即执行: tenantId={}", tenantId);
    }

    /** 待处理/执行中/失败的硬删除任务（平台侧「待清理租户」列表）。 */
    public List<Map<String, Object>> listActiveJobs() {
        return jdbcTemplate.queryForList(
                "SELECT j.id, j.tenant_id AS \"tenantId\", "
                        + "       COALESCE(t.tenant_name, j.tenant_code) AS \"tenantName\", "
                        + "       j.tenant_code AS \"tenantCode\", j.status, "
                        + "       j.execute_after AS \"executeAfter\", "
                        + "       j.tables_done AS \"tablesDone\", j.rows_deleted AS \"rowsDeleted\", "
                        + "       j.attempts, j.error_message AS \"errorMessage\", "
                        + "       j.create_time AS \"createTime\" "
                        + "FROM sys_tenant_deletion_job j "
                        + "LEFT JOIN sys_tenant t ON t.id = j.tenant_id "
                        + "WHERE j.status IN ('pending','running','failed') "
                        + "ORDER BY j.id DESC LIMIT 100");
    }

    private Map<String, Object> latestActiveJob(Long tenantId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, status FROM sys_tenant_deletion_job "
                        + "WHERE tenant_id=? AND status IN ('pending','running','failed') "
                        + "ORDER BY id DESC LIMIT 1", tenantId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Controller 删除前的存在性校验（软删后 @TableLogic 会查不到）。 */
    public SysTenant requireTenant(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw BusinessException.notFound("租户不存在");
        }
        return tenant;
    }

    // ==================== 后台执行细节 ====================

    private void runBatch(JobRow job) {
        List<TenantScopedTable> tables = loadTenantTables();
        if (tables.isEmpty()) {
            // 极端防御：元数据查询不到任何租户表时，绝不能继续走「删掉租户主表」的完成分支，
            // 否则会留下「租户已消失、数据全在」的假删除状态。
            throw new IllegalStateException("元数据中未找到任何带 tenant_id 的表，硬删除中止");
        }
        Map<String, String> typeByName = new HashMap<>();
        tables.forEach(t -> typeByName.put(t.tableName(), t.dataType()));
        Set<String> targetTables = new HashSet<>(
                tables.stream().map(TenantScopedTable::tableName).toList());

        // 前置清理：没有 tenant_id 列、但挂在租户数据下的子表与用户绑定。
        // **每一轮都先跑**（幂等）：租户已被隐藏，但后台任务/残留请求仍可能补写子表行；
        // 不重跑的话，父表删除会在后续轮次撞 NO ACTION 外键。
        long rows = 0;
        PrecleanResult preclean = preclean(job.tenantId(), targetTables, typeByName);
        rows += preclean.rowsDeleted();
        addProgress(job.id(), job.tablesDone(), rows);
        if (!preclean.complete()) {
            log.info("租户硬删除前置清理未完成，留待下一轮: jobId={}, rows={}", job.id(), rows);
            return;
        }

        List<String> ordered = orderByForeignKeyDependency(
                tables.stream().map(TenantScopedTable::tableName).toList());

        int next = 0;
        if (job.cursorTable() != null) {
            int idx = ordered.indexOf(job.cursorTable());
            next = idx >= 0 ? idx + 1 : 0;   // 表清单变化时从头重扫（删除本身幂等）
        }

        int processed = 0;
        while (next < ordered.size() && processed < TABLES_PER_RUN) {
            String table = ordered.get(next);
            rows += drainTable(table, typeByName.get(table), job.tenantId());
            next++;
            processed++;
        }

        boolean completed = next >= ordered.size();
        jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET cursor_table=?, tables_done=?, "
                        + "rows_deleted=rows_deleted+?, update_time=now() WHERE id=?",
                completed ? null : ordered.get(next - 1), next, rows, job.id());

        if (completed || ordered.isEmpty()) {
            finish(job, rows);
        } else {
            log.info("租户硬删除进度: jobId={}, tenantId={}, 表 {}/{}, 本轮行数 {}",
                    job.id(), job.tenantId(), next, ordered.size(), rows);
        }
    }

    /**
     * 前置清理：社会账号绑定，以及 4 张「无 tenant_id、通过外键挂在租户数据下」的子表。
     *
     * @return complete=false 表示单轮配额用完，父表删除必须等下一轮
     */
    private PrecleanResult preclean(Long tenantId, Set<String> targetTables,
                                    Map<String, String> typeByName) {
        long total = 0;

        List<Long> userIds = tenantUserIds(tenantId);
        if (!userIds.isEmpty()) {
            String placeholders = String.join(",", userIds.stream().map(id -> "?").toList());
            total += jdbcTemplate.update(
                    "DELETE FROM sys_user_social_binding WHERE user_id IN (" + placeholders + ")",
                    userIds.toArray());
        }

        List<FkConstraint> constraints = loadForeignKeys();
        boolean complete = true;
        for (FkConstraint fk : constraints) {
            String child = fk.childTable();
            String parent = fk.parentTable();
            if (!targetTables.contains(parent) || targetTables.contains(child) || child.equals(parent)) {
                continue;
            }
            Object param = "bigint".equals(typeByName.get(parent)) ? tenantId : String.valueOf(tenantId);
            boolean drained = true;
            for (int i = 0; i < MAX_PRECLEAN_BATCHES; i++) {
                int deleted = jdbcTemplate.update(buildChildDeleteSql(fk), param);
                total += deleted;
                if (deleted < DELETE_BATCH) {
                    drained = true;
                    break;
                }
                drained = false;
            }
            if (!drained) {
                complete = false;
                break;   // 子表没清完，绝不能开始删父表
            }
        }
        if (total > 0) {
            log.info("租户硬删除前置清理: tenantId={}, 行数={}, 完成={}", tenantId, total, complete);
        }
        return new PrecleanResult(complete, total);
    }

    /** 单表分批删除；返回本轮实际删除行数。 */
    private long drainTable(String table, String dataType, Long tenantId) {
        Object param = "bigint".equals(dataType) ? tenantId : String.valueOf(tenantId);
        String ident = quoteIdent(table);
        long total = 0;
        for (int i = 0; i < MAX_BATCHES_PER_TABLE; i++) {
            int deleted = jdbcTemplate.update(
                    "DELETE FROM " + ident + " WHERE ctid IN ("
                            + "SELECT ctid FROM " + ident + " WHERE tenant_id = ? LIMIT " + DELETE_BATCH + ")",
                    param);
            total += deleted;
            if (deleted < DELETE_BATCH) {
                break;
            }
        }
        return total;
    }

    private void finish(JobRow job, long rowsInBatch) {
        int tenantRows = jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", job.tenantId());
        jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET status='done', cursor_table=NULL, "
                        + "rows_deleted=rows_deleted+?, finish_time=now(), update_time=now(), error_message=NULL "
                        + "WHERE id=?",
                rowsInBatch, job.id());
        evictCaches(job.tenantId(), tenantUserIds(job.tenantId()));
        log.info("租户硬删除完成: tenantId={}, jobId={}, 本轮行数={}, 租户主表 {} 行",
                job.tenantId(), job.id(), rowsInBatch, tenantRows);
    }

    /** 原子领取一个待执行/可重试任务；同时把 attempts + 1。 */
    private JobRow claimJob() {
        try {
            return jdbcTemplate.queryForObject(
                    "UPDATE sys_tenant_deletion_job SET status='running', update_time=now() "
                            + "WHERE id = (SELECT id FROM sys_tenant_deletion_job "
                            + "  WHERE (status='pending' AND execute_after <= now()) "
                            + "     OR (status='failed' AND attempts < " + MAX_ATTEMPTS
                            + "         AND execute_after <= now() "
                            + "         AND update_time < now() - interval '5 minutes') "
                            + "  ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 1) "
                            + "RETURNING id, tenant_id, cursor_table, tables_done, attempts",
                    (rs, i) -> new JobRow(rs.getLong("id"), rs.getLong("tenant_id"),
                            rs.getString("cursor_table"), rs.getInt("tables_done"),
                            rs.getInt("attempts")));
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /** 进程中断遗留的 running 任务（30 分钟无进展）重新排队。 */
    private void resetInterruptedJobs() {
        int reset = jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET status='pending', update_time=now() "
                        + "WHERE status='running' AND update_time < now() - interval '30 minutes'");
        if (reset > 0) {
            log.warn("发现 {} 个中断的租户硬删除任务，已重新排队", reset);
        }
    }

    private void addProgress(Long jobId, int tablesDone, long rows) {
        jdbcTemplate.update(
                "UPDATE sys_tenant_deletion_job SET tables_done=?, rows_deleted=rows_deleted+?, "
                        + "update_time=now() WHERE id=?",
                tablesDone, rows, jobId);
    }

    // ==================== 元数据/工具 ====================

    /**
     * 取「真实表」的 tenant_id 列。
     *
     * <p>⚠️ 必须过滤 {@code table_type='BASE TABLE'}：information_schema.columns 也包含视图
     * （真库有 {@code v_mall_product} 等），视图没有 {@code ctid}，按表删除会报
     * {@code column "ctid" does not exist}（2026-12-04 远程零数据校验实踩）。</p>
     */
    private List<TenantScopedTable> loadTenantTables() {
        List<TenantScopedTable> tables = new ArrayList<>(jdbcTemplate.query(
                "SELECT c.table_name, c.data_type "
                        + "FROM information_schema.columns c "
                        + "JOIN information_schema.tables t "
                        + "  ON t.table_schema = c.table_schema AND t.table_name = c.table_name "
                        + " AND t.table_type = 'BASE TABLE' "
                        + "WHERE c.column_name = 'tenant_id' AND c.table_schema = current_schema()",
                (rs, i) -> new TenantScopedTable(rs.getString(1), rs.getString(2))));
        tables.removeIf(t -> "sys_tenant".equals(t.tableName()));
        return tables;
    }

    /** 读取全部外键，按约束名聚合（支持复合外键）。 */
    private List<FkConstraint> loadForeignKeys() {
        List<String[]> rows = jdbcTemplate.query(
                "SELECT tc.constraint_name, tc.table_name, kcu.column_name, "
                        + "       ccu.table_name, ccu.column_name "
                        + "FROM information_schema.table_constraints tc "
                        + "JOIN information_schema.key_column_usage kcu "
                        + "  ON kcu.constraint_name = tc.constraint_name "
                        + "JOIN information_schema.constraint_column_usage ccu "
                        + "  ON ccu.constraint_name = tc.constraint_name "
                        + "WHERE tc.constraint_type = 'FOREIGN KEY' AND tc.table_schema = current_schema() "
                        + "ORDER BY tc.constraint_name, kcu.ordinal_position",
                (rs, i) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)});

        Map<String, List<String[]>> grouped = new LinkedHashMap<>();
        for (String[] row : rows) {
            grouped.computeIfAbsent(row[0], k -> new ArrayList<>()).add(row);
        }
        List<FkConstraint> result = new ArrayList<>(grouped.size());
        for (List<String[]> group : grouped.values()) {
            String[] first = group.get(0);
            List<String[]> columnPairs = new ArrayList<>();
            for (String[] row : group) {
                columnPairs.add(new String[]{row[2], row[4]});
            }
            result.add(new FkConstraint(first[1], first[3], columnPairs));
        }
        return result;
    }

    private String buildChildDeleteSql(FkConstraint fk) {
        return "DELETE FROM " + quoteIdent(fk.childTable()) + " WHERE ctid IN ("
                + "SELECT c.ctid FROM " + quoteIdent(fk.childTable()) + " c JOIN "
                + quoteIdent(fk.parentTable()) + " p ON "
                + buildJoin(fk.columnPairs(), "c", "p")
                + " WHERE p.tenant_id = ? LIMIT " + DELETE_BATCH + ")";
    }

    /** 同一租户下按 FK 拓扑排序：子表先删、父表后删。 */
    private List<String> orderByForeignKeyDependency(List<String> tables) {
        Set<String> target = new HashSet<>(tables);
        Map<String, Set<String>> childrenBefore = new HashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        tables.forEach(t -> {
            childrenBefore.put(t, new HashSet<>());
            indegree.put(t, 0);
        });

        for (FkConstraint fk : loadForeignKeys()) {
            String child = fk.childTable();
            String parent = fk.parentTable();
            if (!target.contains(child) || !target.contains(parent) || child.equals(parent)) {
                continue;
            }
            if (childrenBefore.get(child).add(parent)) {
                indegree.merge(parent, 1, Integer::sum);
            }
        }

        Deque<String> ready = new ArrayDeque<>();
        indegree.forEach((table, degree) -> {
            if (degree == 0) {
                ready.add(table);
            }
        });
        List<String> ordered = new ArrayList<>(tables.size());
        while (!ready.isEmpty()) {
            String table = ready.poll();
            ordered.add(table);
            for (String parent : childrenBefore.get(table)) {
                if (indegree.merge(parent, -1, Integer::sum) == 0) {
                    ready.add(parent);
                }
            }
        }
        if (ordered.size() < tables.size()) {
            List<String> leftover = tables.stream().filter(t -> !ordered.contains(t)).sorted().toList();
            log.warn("租户外键依赖存在环，按名称追加剩余 {} 张表: {}", leftover.size(), leftover);
            ordered.addAll(leftover);
        }
        return ordered;
    }

    private List<Long> tenantUserIds(Long tenantId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE tenant_id = ? AND deleted = 0", Long.class, tenantId);
    }

    private void evictCaches(Long tenantId, List<Long> userIds) {
        try {
            entitlementService.evictTenant(tenantId);
        } catch (Exception e) {
            log.warn("失效租户模块缓存失败: tenantId={}", tenantId, e);
        }
        for (Long userId : userIds) {
            try {
                stpInterface.clearUserPermissionCache(userId);
            } catch (Exception e) {
                log.warn("清理用户权限缓存失败: userId={}", userId, e);
            }
            try {
                StpUtil.logout(userId);
            } catch (Exception e) {
                log.debug("踢出用户会话失败（可能本来就不在线）: userId={}", userId);
            }
        }
    }

    private Long currentUserId() {
        try {
            return StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String quoteIdent(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static String buildJoin(List<String[]> columnPairs, String left, String right) {
        List<String> parts = new ArrayList<>(columnPairs.size());
        for (String[] pair : columnPairs) {
            parts.add(left + "." + quoteIdent(pair[0]) + " = " + right + "." + quoteIdent(pair[1]));
        }
        return String.join(" AND ", parts);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record TenantScopedTable(String tableName, String dataType) {
    }

    private record JobRow(Long id, Long tenantId, String cursorTable, int tablesDone, int attempts) {
    }

    private record FkConstraint(String childTable, String parentTable, List<String[]> columnPairs) {
    }

    private record PrecleanResult(boolean complete, long rowsDeleted) {
    }
}
