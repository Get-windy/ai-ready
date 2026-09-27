package cn.aiedge.datasource.collector;

import cn.aiedge.datasource.mapper.SlowQueryMapper;
import cn.aiedge.datasource.model.SlowQuery;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * PostgreSQL 慢查询采集器（菜单 62302「慢查询」的数据来源）。
 *
 * <h3>为什么需要它（2026-09-27 新增）</h3>
 * {@code sys_slow_query} 此前**只有读取方**（查询接口 + 导出），**全仓没有任何写入方** ——
 * 慢查询页永远返回空列表、也没有采集定时任务（2026-09-24 系统模块审计 P0-4）。
 *
 * <h3>采集口径与能力边界（如实登记）</h3>
 * <ul>
 *   <li>本库**未安装 {@code pg_stat_statements}** 扩展，因此改用 {@code pg_stat_activity}
 *       <b>周期采样</b>「当前正在执行且已超过阈值」的语句；</li>
 *   <li><b>边界</b>：执行时间未跨过采样点的快查询、以及「已经结束」的慢查询都不会被采到。
 *       若后续装上 {@code pg_stat_statements}，只需替换本类的取数 SQL（{@link #COLLECT_SQL}），
 *       其余逻辑（去重、落库）不变。</li>
 *   <li>表结构（{@code rows_examined}/{@code rows_sent}/{@code lock_time_ms}）沿用 MySQL 慢日志口径，
 *       而 PG 的 {@code pg_stat_activity} 不提供这些指标 ⇒ 这些列**如实留空**，不编造数字。</li>
 * </ul>
 *
 * <h3>去重</h3>
 * 同一 {@code query_text} 在 {@link #DEDUP_MINUTES} 分钟内只落一条：否则一个持续十几分钟的慢查询
 * 会每 30 秒被采一次，把表刷成噪声。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlowQueryCollector {

    /** 采集 SQL：当前活动且已超过阈值的语句（排除本采集器自己）。 */
    private static final String COLLECT_SQL = """
            SELECT pid, datname, usename, client_addr, query_start, query,
                   EXTRACT(EPOCH FROM (now() - query_start)) * 1000 AS elapsed_ms
            FROM pg_stat_activity
            WHERE state = 'active'
              AND pid <> pg_backend_pid()
              AND query_start IS NOT NULL
              AND datname = current_database()
              AND query NOT LIKE '%pg_stat_activity%'
              AND EXTRACT(EPOCH FROM (now() - query_start)) * 1000 >= ?
            ORDER BY query_start ASC
            LIMIT ?
            """;

    /** 同一 query_text 的去重窗口（分钟）。 */
    private static final int DEDUP_MINUTES = 10;

    private final DataSource dataSource;
    private final SlowQueryMapper slowQueryMapper;

    /** 判定为慢查询的阈值（毫秒），默认 1 秒。 */
    @Value("${aiedge.slow-query.threshold-ms:1000}")
    private long thresholdMs;

    /** 单次采集最多落库条数，避免一次采样把表塞满。 */
    @Value("${aiedge.slow-query.max-per-run:50}")
    private int maxPerRun;

    /**
     * 周期采集。默认 30 秒一次（与实时监控同一量级）；采集失败只记日志，绝不抛出
     * （否则会让调度线程池把该任务标记为持续失败）。
     */
    @Scheduled(fixedDelayString = "${aiedge.slow-query.collect-interval-ms:30000}",
               initialDelayString = "${aiedge.slow-query.collect-initial-delay-ms:60000}")
    public void collect() {
        try {
            List<SlowQuery> found = sample();
            int saved = 0;
            for (SlowQuery q : found) {
                if (isDuplicate(q.getQueryText())) {
                    continue;
                }
                slowQueryMapper.insert(q);
                saved++;
            }
            if (saved > 0) {
                log.info("[慢查询采集] 采样到 {} 条超阈值语句，落库 {} 条（阈值 {}ms）", found.size(), saved, thresholdMs);
            }
        } catch (Exception e) {
            // 采集失败不影响任何业务；如实记出来便于排查（如连接不可用）
            log.warn("[慢查询采集] 本轮采集失败: {}", e.getMessage());
        }
    }

    /** 从 pg_stat_activity 采样超阈值语句（不含去重与落库）。 */
    private List<SlowQuery> sample() throws Exception {
        List<SlowQuery> list = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(COLLECT_SQL)) {
            ps.setLong(1, thresholdMs);
            ps.setInt(2, maxPerRun);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    SlowQuery q = new SlowQuery();
                    Timestamp start = rs.getTimestamp("query_start");
                    q.setQueryText(rs.getString("query"));
                    q.setQueryTimeMs(rs.getLong("elapsed_ms"));
                    q.setQueryTime(start == null ? LocalDateTime.now() : start.toLocalDateTime());
                    q.setDatabaseName(rs.getString("datname"));
                    q.setUserName(rs.getString("usename"));
                    q.setHostInfo(rs.getString("client_addr"));
                    // 主库没有 sys_data_source 行：留空而不是编一个 data_source_id
                    q.setDataSourceId(null);
                    // rows_examined / rows_sent / lock_time_ms：PG 的 pg_stat_activity 不提供，留空
                    q.setTenantId(1L);
                    q.setCreateTime(LocalDateTime.now());
                    list.add(q);
                }
            }
        }
        return list;
    }

    /** 去重：同一语句在 DEDUP_MINUTES 分钟内已采过就跳过。 */
    private boolean isDuplicate(String queryText) {
        if (queryText == null || queryText.isBlank()) {
            return true;
        }
        Long cnt = slowQueryMapper.selectCount(new LambdaQueryWrapper<SlowQuery>()
                .eq(SlowQuery::getQueryText, queryText)
                .ge(SlowQuery::getCreateTime, LocalDateTime.now().minusMinutes(DEDUP_MINUTES)));
        return cnt != null && cnt > 0;
    }
}
