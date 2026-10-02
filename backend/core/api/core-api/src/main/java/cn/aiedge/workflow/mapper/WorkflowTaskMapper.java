package cn.aiedge.workflow.mapper;

import cn.aiedge.workflow.entity.WorkflowTaskEntity;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 工作流任务 Mapper
 *
 * <h3>租户口径（审计 B1 / 决策 D-2）</h3>
 * <p>{@code workflow_task} 是「待办/审批留痕，无共享语义」⇒ 已从
 * {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 移出，BaseMapper 的常规方法
 * （{@code selectById / selectPage / selectCount / selectMaps / updateById}）由多租户插件
 * 按会话租户自动注入，平台超管整体豁免（保留跨租户巡检）。</p>
 *
 * <p>⚠️ 本接口的两条**手写 SQL** 是例外：插件对手写 SQL / CTE 不生效或会注入出错列，
 * 而这两条带了 {@code FILTER (WHERE ...)} / {@code INTERVAL} / 多表 LEFT JOIN，
 * 交给 JSqlParser 解析是"能不能解析得看语法支持"的风险面。故逐条
 * {@code @InterceptorIgnore(tenantLine = "true")} 显式关闭插件，并**自行**写
 * {@code t.tenant_id} 条件。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface WorkflowTaskMapper extends BaseMapper<WorkflowTaskEntity> {

    /**
     * 按节点分组的耗时/超时统计（仅审批任务）。
     * 超时判定：节点配置了时限 time_limit（小时）且实际处理时长超过该时限。
     *
     * @param processName 可选：按流程名称过滤（null / 空串 = 全部流程）。过滤链路为
     *                    workflow_task.instance_id → workflow_instance.definition_id → workflow_definition.process_name
     *                    （流程分析页「节点耗时分析」卡的流程下拉即走此参数，非假筛选）。
     * @param tenantId    当前租户；{@code null} = 平台超管（隔离豁免）/无租户上下文 → 不加条件。
     *                    ⚠️ JOIN 上的 {@code workflow_node} / {@code workflow_definition} 仍属
     *                    「保留忽略」的共享定义表，刻意**不**追加它们的 tenant_id 条件；
     *                    而 {@code workflow_instance i} 虽已纳入强制隔离，此处也无需再写条件 ——
     *                    task 与 instance 归属恒一致（建任务时 {@code task.tenant_id = instance.tenant_id}），
     *                    对 {@code t.tenant_id} 过滤即已收口，重复条件只会多一次无意义的比较。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("<script>"
            + "SELECT t.node_name AS node_name, COUNT(*) AS task_count, "
            + "COALESCE(AVG(EXTRACT(EPOCH FROM (t.handle_time - t.create_time))) "
            + "  FILTER (WHERE t.handle_time IS NOT NULL) / 3600.0, 0) AS avg_hours, "
            + "COUNT(*) FILTER (WHERE n.time_limit IS NOT NULL AND t.handle_time IS NOT NULL "
            + "  AND (t.handle_time - t.create_time) > n.time_limit * INTERVAL '1 hour') AS overdue_count "
            + "FROM workflow_task t LEFT JOIN workflow_node n ON t.node_id = n.id "
            + "LEFT JOIN workflow_instance i ON t.instance_id = i.id "
            + "LEFT JOIN workflow_definition d ON i.definition_id = d.id "
            + "WHERE t.deleted = 0 AND t.task_type = 1 "
            + "<if test='tenantId != null'>AND t.tenant_id = #{tenantId} </if>"
            + "<if test=\"processName != null and processName != ''\">AND d.process_name = #{processName} </if>"
            + "GROUP BY t.node_name ORDER BY task_count DESC"
            + "</script>")
    List<Map<String, Object>> selectNodeDurations(@Param("processName") String processName,
                                                  @Param("tenantId") Long tenantId);

    /**
     * 按日统计任务量/完成量/平均耗时/超时数（仅审批任务），用于效率报表。
     * 日期范围为闭区间 [startDate, endDate]，格式 YYYY-MM-DD。
     *
     * @param tenantId 当前租户；{@code null} = 超管/无租户上下文 → 不加条件（同
     *                 {@link #selectNodeDurations}）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("<script>"
            + "SELECT TO_CHAR(t.create_time, 'YYYY-MM-DD') AS day, "
            + "COUNT(*) AS total_tasks, "
            + "COUNT(*) FILTER (WHERE t.status = 1) AS completed_tasks, "
            + "COALESCE(AVG(EXTRACT(EPOCH FROM (t.handle_time - t.create_time))) "
            + "  FILTER (WHERE t.handle_time IS NOT NULL) / 86400.0, 0) AS avg_days, "
            + "COUNT(*) FILTER (WHERE n.time_limit IS NOT NULL AND t.handle_time IS NOT NULL "
            + "  AND (t.handle_time - t.create_time) > n.time_limit * INTERVAL '1 hour') AS overdue_tasks "
            + "FROM workflow_task t LEFT JOIN workflow_node n ON t.node_id = n.id "
            + "WHERE t.deleted = 0 AND t.task_type = 1 "
            + "<if test='tenantId != null'>AND t.tenant_id = #{tenantId} </if>"
            // ⚠️ `<` 必须写成 `&lt;`：本语句包在 `<script>` 里，MyBatis 会当成 XML 解析，
            //    裸 `<` 会在应用启动装载 mapper 时报
            //    `SAXParseException: 元素内容必须由格式正确的字符数据或标记组成`（实测 2026-10-02）。
            + "AND t.create_time >= #{startDate}::date AND t.create_time &lt; (#{endDate}::date + 1) "
            + "GROUP BY 1 ORDER BY 1"
            + "</script>")
    List<Map<String, Object>> selectDailyTaskStats(@Param("startDate") String startDate,
                                                   @Param("endDate") String endDate,
                                                   @Param("tenantId") Long tenantId);
}
