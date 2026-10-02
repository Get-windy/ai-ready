package cn.aiedge.workflow.mapper;

import cn.aiedge.workflow.entity.WorkflowInstanceEntity;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 工作流实例 Mapper
 *
 * <h3>租户口径（审计 B1 / 决策 D-2）</h3>
 * <p>{@code workflow_instance} 是「在途实例，无共享语义」⇒ 已从
 * {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 移出，BaseMapper 的常规方法
 * （{@code selectById / selectPage / selectCount / updateById}）由多租户插件按会话租户自动注入，
 * 平台超管因 {@code isTenantScopeExempt} 整体豁免（保留跨租户巡检）。</p>
 *
 * <p>⚠️ 本接口里的两条**手写 SQL** 是例外：插件对手写 SQL / CTE 不生效或会注入出错列，
 * 而这两条带了 {@code FILTER (WHERE ...)} / {@code EXTRACT(EPOCH ...)} / 多表 JOIN，
 * 交给 JSqlParser 解析是"能不能解析得看语法支持"的风险面。故逐条
 * {@code @InterceptorIgnore(tenantLine = "true")} 显式关闭插件，并**自行**写
 * {@code tenant_id} 条件 —— 口径在 SQL 里一眼可见，不依赖插件行为。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface WorkflowInstanceMapper extends BaseMapper<WorkflowInstanceEntity> {

    /**
     * 实例总体统计：总数 / 运行中(状态0) / 已完成实例平均耗时（天）
     *
     * @param tenantId 当前租户；{@code null} 表示平台超管（租户隔离豁免）或不带租户上下文，
     *                 此时**不加**租户条件 —— 与 {@code AiReadyTenantLineInnerInterceptor#shouldSkip}
     *                 的超管豁免口径一致（保留超管全局视野/可切换租户）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("<script>"
            + "SELECT COUNT(*) AS total_instances, "
            + "COUNT(*) FILTER (WHERE status = 0) AS running_instances, "
            + "COALESCE(AVG(EXTRACT(EPOCH FROM (finish_time - create_time))) "
            + "  FILTER (WHERE finish_time IS NOT NULL) / 86400.0, 0) AS avg_duration_days "
            + "FROM workflow_instance WHERE deleted = 0 "
            + "<if test='tenantId != null'> AND tenant_id = #{tenantId} </if>"
            + "</script>")
    Map<String, Object> selectOverallStats(@Param("tenantId") Long tenantId);

    /**
     * 按流程分组的耗时统计（仅统计已完成实例的耗时）
     *
     * <p>JOIN 的 {@code workflow_definition} 属「共享定义 + 租户覆盖」的保留忽略表，
     * 这里刻意**不加** {@code d.tenant_id} 条件：租户自建流程与内置流程（tenant_id = 0）
     * 都要能聚合出来，否则新建流程的实例会从耗时榜里消失。</p>
     *
     * @param tenantId 当前租户；{@code null} = 超管/无租户上下文 → 不加条件（同 {@link #selectOverallStats}）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("<script>"
            + "SELECT d.process_name AS process_name, COUNT(i.id) AS instance_count, "
            + "COALESCE(AVG(EXTRACT(EPOCH FROM (i.finish_time - i.create_time))) "
            + "  FILTER (WHERE i.finish_time IS NOT NULL) / 86400.0, 0) AS avg_days, "
            + "COALESCE(MAX(EXTRACT(EPOCH FROM (i.finish_time - i.create_time))) "
            + "  / 86400.0, 0) AS max_days, "
            + "COALESCE(MIN(EXTRACT(EPOCH FROM (i.finish_time - i.create_time))) "
            + "  FILTER (WHERE i.finish_time IS NOT NULL) / 86400.0, 0) AS min_days "
            + "FROM workflow_instance i JOIN workflow_definition d ON i.definition_id = d.id "
            + "WHERE i.deleted = 0 AND d.deleted = 0 "
            + "<if test='tenantId != null'> AND i.tenant_id = #{tenantId} </if>"
            + "GROUP BY d.process_name ORDER BY instance_count DESC"
            + "</script>")
    List<Map<String, Object>> selectProcessDurations(@Param("tenantId") Long tenantId);

    /**
     * 在途实例中「存在已超过节点时限的待办」的实例ID（供工作流超时扫描调度器使用）。
     *
     * <p>判定与列表页「超时」口径一致：节点 {@code time_limit}（小时）非空且
     * {@code task.create_time + time_limit < now()}；仅取审批中的待办（{@code task_type=1, status=0}），
     * 实例限于在途（status 0-审批中 / 5-已挂起）。</p>
     *
     * <p><b>刻意不做租户过滤</b>：调度线程无会话租户，插件本就跳过注入；本查询要跨租户扫描全部在途实例，
     * 逐实例的租户归属由 {@code workflow_instance.tenant_id} 在事件处理里自然带出。
     * 加 {@code LIMIT 200} 防止单轮扫描过大。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT DISTINCT i.id FROM workflow_instance i "
            + "JOIN workflow_task t ON t.instance_id = i.id AND t.deleted = 0 "
            + "  AND t.task_type = 1 AND t.status = 0 "
            + "JOIN workflow_node n ON n.id = t.node_id AND n.deleted = 0 AND n.time_limit IS NOT NULL "
            + "WHERE i.deleted = 0 AND i.status IN (0, 5) "
            + "AND t.create_time + (n.time_limit * INTERVAL '1 hour') < now() "
            + "LIMIT 200")
    List<Long> selectOverdueInstanceIds();
}
