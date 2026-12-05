package cn.aiedge.integration.ipaas.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 看板与趋势的**聚合查询**（dashboard / metrics）。
 *
 * <p><b>为什么单独一个 Mapper</b>：这些都是「一次性拿到一行统计」而不是查实体，
 * 用 MyBatis-Plus 的 wrapper 拼 {@code count/sum + case when} 既难读又容易拼错 alias。
 * 代价是：<b>手写 SQL 不会被租户插件改写</b>，所以每条语句都**显式**写了
 * {@code tenant_id = #{tenantId}} —— 漏掉它等于把全租户的经营数据混进一个人的看板。</p>
 *
 * <p><b>区间口径</b>：一律**半开区间** {@code [from, to)}（{@code >= from AND < to}）。
 * 闭区间会让「今天 23:59:59.999」与「明天 00:00:00」重叠，跨日统计出现重复计数 ——
 * 这是统计类接口最常见的错，故统一用半开。</p>
 *
 * <p>返回 {@code Map} 而不是专用 DTO：聚合结果列随统计口径变化（今天 / 区间 / 全量），
 * 一个 Map 足够且不必为每种口径建类；调用方（服务层）负责把 {@code null} 兜成 0
 * （{@code SUM} 在空集上返回 {@code NULL}，直接塞进响应就是 {@code "todayRecords": null}）。</p>
 */
@Mapper
public interface SyncJobStatsMapper {

    /**
     * 运行维度汇总（单一方法覆盖全部口径，条件为空即不过滤）。
     *
     * <p>返回键：{@code jobs} / {@code success} / {@code failed} / {@code running} /
     * {@code records}。{@code success} 只算 {@code success}；{@code failed} 把
     * {@code failed} **和** {@code partial} 一起算（对用户来说「部分失败」就是「没跑全」，
     * 混进成功里会让人以为一切正常）。</p>
     *
     * @param from 起始时刻（含），可为 null
     * @param to   结束时刻（不含），可为 null
     */
    @Select("<script>"
            + "SELECT COUNT(*) AS jobs, "
            + "COALESCE(SUM(CASE WHEN status = 'success' THEN 1 ELSE 0 END), 0) AS success, "
            + "COALESCE(SUM(CASE WHEN status IN ('failed', 'partial') THEN 1 ELSE 0 END), 0) AS failed, "
            + "COALESCE(SUM(CASE WHEN status IN ('queued', 'running') THEN 1 ELSE 0 END), 0) AS running, "
            + "COALESCE(SUM(records_synced), 0) AS records "
            + "FROM sync_job WHERE tenant_id = #{tenantId} AND deleted = 0 "
            + "<if test='from != null'> AND COALESCE(started_at, create_time) &gt;= #{from} </if>"
            + "<if test='to != null'> AND COALESCE(started_at, create_time) &lt; #{to} </if>"
            + "</script>")
    Map<String, Object> selectJobSummary(@Param("tenantId") Long tenantId,
                                         @Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to);

    /**
     * 按天趋势（{@code date} = 运行开始时刻所在的自然日）。
     *
     * <p>键：{@code date}（{@code DATE}，JSON 里序列化成 {@code yyyy-MM-dd}）/{@code jobs}/
     * {@code success}/{@code failed}/{@code records}。只返回**有运行记录**的日期，
     * 缺的那几天由服务层补 0 —— 让「某天没跑」在图上是 0 而不是断点。</p>
     */
    @Select("SELECT CAST(COALESCE(started_at, create_time) AS DATE) AS date, "
            + "COUNT(*) AS jobs, "
            + "COALESCE(SUM(CASE WHEN status = 'success' THEN 1 ELSE 0 END), 0) AS success, "
            + "COALESCE(SUM(CASE WHEN status IN ('failed', 'partial') THEN 1 ELSE 0 END), 0) AS failed, "
            + "COALESCE(SUM(records_synced), 0) AS records "
            + "FROM sync_job WHERE tenant_id = #{tenantId} AND deleted = 0 "
            + "AND COALESCE(started_at, create_time) >= #{from} "
            + "AND COALESCE(started_at, create_time) < #{to} "
            + "GROUP BY CAST(COALESCE(started_at, create_time) AS DATE) "
            + "ORDER BY 1")
    List<Map<String, Object>> selectDailyTrend(@Param("tenantId") Long tenantId,
                                               @Param("from") LocalDateTime from,
                                               @Param("to") LocalDateTime to);

    /**
     * 错误队列计数（{@code sync_dead_letter}）。
     *
     * <p>键：{@code open}（待处理：pending/retrying）、{@code dead}（超过重试上限已放弃）、
     * {@code resolved}（已恢复/已忽略）。三个数分开给，是因为它们对应三种完全不同的动作：
     * 待处理会被引擎自动重投、dead 必须人工介入、resolved 只是留档。</p>
     *
     * <p>⚠️ 故意**不过滤时间**：错误队列是「还有多少条没解决」，不是「这段时间产生了多少条」。</p>
     */
    @Select("SELECT "
            + "COALESCE(SUM(CASE WHEN status IN ('pending', 'retrying') THEN 1 ELSE 0 END), 0) AS open, "
            + "COALESCE(SUM(CASE WHEN status = 'dead' THEN 1 ELSE 0 END), 0) AS dead, "
            + "COALESCE(SUM(CASE WHEN status = 'resolved' THEN 1 ELSE 0 END), 0) AS resolved "
            + "FROM sync_dead_letter WHERE tenant_id = #{tenantId}")
    Map<String, Object> selectErrorSummary(@Param("tenantId") Long tenantId);

    /**
     * 按天统计错误队列**新增**行数（{@code created_at} 落在区间内）。
     *
     * <p>用于 metrics 的 {@code errors} 列 —— 它回答的是「这一天新增了多少条失败」，
     * 与上面「现在还剩多少没解决」是两个问题，不能互相替代。</p>
     */
    @Select("SELECT CAST(created_at AS DATE) AS date, COUNT(*) AS errors "
            + "FROM sync_dead_letter WHERE tenant_id = #{tenantId} "
            + "AND created_at >= #{from} AND created_at < #{to} "
            + "GROUP BY CAST(created_at AS DATE) ORDER BY 1")
    List<Map<String, Object>> selectDailyErrors(@Param("tenantId") Long tenantId,
                                                @Param("from") LocalDateTime from,
                                                @Param("to") LocalDateTime to);
}
