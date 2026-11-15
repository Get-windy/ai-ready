package cn.aiedge.dms.task.mapper;

import cn.aiedge.dms.task.entity.DmsTask;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 配送任务 Mapper
 */
@Mapper
public interface DmsTaskMapper extends BaseMapper<DmsTask> {

    /**
     * 在途任务涉及的全部租户（供**定时作业**逐租户执行）
     *
     * <p>后台线程没有登录上下文，多租户插件不会注入 tenant_id：若不逐租户切换上下文，
     * 阈值配置会读全局默认、审计落库会丢租户归属。口径与 {@code DispatchService.ACTIVE_STATUS}
     * 一致（已分配 1 / 已接单 2 / 取货中 3 / 配送中 4）。</p>
     */
    @Select("SELECT DISTINCT tenant_id FROM dms_task "
            + "WHERE deleted = 0 AND status IN (1, 2, 3, 4) AND tenant_id IS NOT NULL")
    List<Long> selectActiveTenantIds();

    /**
     * 调度效果复盘统计（{@code DispatchService#stat}）。
     *
     * <p>2026-11-15：原实现 {@code selectList(new LambdaQueryWrapper<>())} 把全部任务拉进
     * JVM 再 stream 计数，任务量增长后是整表传输。这里一次性在库里聚合；租户条件由
     * MyBatis-Plus 租户拦截器自动注入，不需要手写。</p>
     */
    @Select("""
            SELECT COUNT(*) AS "taskTotal",
                   SUM(CASE WHEN status = 0 THEN 1 ELSE 0 END) AS "pendingCount",
                   SUM(CASE WHEN dispatch_time IS NOT NULL THEN 1 ELSE 0 END) AS "assignedCount",
                   SUM(CASE WHEN dispatch_type = 1 THEN 1 ELSE 0 END) AS "autoCount",
                   SUM(CASE WHEN dispatch_type = 2 THEN 1 ELSE 0 END) AS "manualCount",
                   SUM(CASE WHEN dispatch_type = 3 THEN 1 ELSE 0 END) AS "grabCount",
                   SUM(CASE WHEN dispatch_type = 4 THEN 1 ELSE 0 END) AS "bidCount",
                   COALESCE(SUM(CASE WHEN dispatch_time IS NOT NULL AND create_time IS NOT NULL
                                     THEN GREATEST(EXTRACT(EPOCH FROM (dispatch_time - create_time)), 0)
                                     ELSE 0 END), 0) AS "dispatchSeconds",
                   SUM(CASE WHEN dispatch_time IS NOT NULL AND create_time IS NOT NULL THEN 1 ELSE 0 END) AS "dispatchCounted",
                   SUM(CASE WHEN status IN (1, 2, 3, 4) THEN 1 ELSE 0 END) AS "activeCount",
                   SUM(CASE WHEN status IN (1, 2, 3, 4) AND deadline_time IS NOT NULL
                             AND deadline_time < NOW() THEN 1 ELSE 0 END) AS "overdueCount"
              FROM dms_task
             WHERE deleted = 0
            """)
    Map<String, Object> selectDispatchStat();
}
