package cn.aiedge.workflow.engine;

import cn.aiedge.notification.service.NotificationService;
import cn.aiedge.workflow.entity.WorkflowInstanceEntity;
import cn.aiedge.workflow.entity.WorkflowNodeEntity;
import cn.aiedge.workflow.entity.WorkflowTaskEntity;
import cn.aiedge.workflow.mapper.WorkflowInstanceMapper;
import cn.aiedge.workflow.mapper.WorkflowNodeMapper;
import cn.aiedge.workflow.mapper.WorkflowTaskMapper;
import cn.aiedge.workflow.model.WorkflowDefinition;
import cn.aiedge.workflow.model.WorkflowInstance;
import cn.aiedge.workflow.model.WorkflowDefinition.WorkflowNode;
import cn.aiedge.workflow.model.WorkflowDefinition.ConditionBranch;
import cn.aiedge.workflow.service.impl.WorkflowConverter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 工作流执行引擎实现
 *
 * <p><b>事件处理（timeout / remind / cancel）自 2026-10-02 起为真实实现</b>，不再是 log 壳：
 * 超时落工作流自有日志表（{@code workflow_task}，task_type=0），催办复用已有站内信
 * （{@link NotificationService#sendSiteMessage}），取消经 {@link StateTransitionManager}
 * 校验后回收实例与待办。触发入口见 {@link WorkflowTimeoutScheduler}（超时扫描）与
 * {@code WorkflowController#remindTask}（人工催办）。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkflowEngineImpl implements WorkflowEngine {

    private final ExpressionParser expressionParser = new SpelExpressionParser();

    private final WorkflowInstanceMapper instanceMapper;
    private final WorkflowTaskMapper taskMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final NotificationService notificationService;
    private final StateTransitionManager stateTransitionManager;

    @Override
    public ExecutionResult executeNode(WorkflowInstance instance, WorkflowDefinition definition,
                                        String nodeId, ExecutionContext context) {
        // 查找节点
        WorkflowNode node = findNode(definition, nodeId);
        if (node == null) {
            return ExecutionResult.failure("节点不存在: " + nodeId);
        }

        log.info("执行节点: instanceId={}, nodeId={}, nodeType={}", 
                instance.getInstanceId(), nodeId, node.getNodeType());

        // 根据节点类型执行
        return switch (node.getNodeType()) {
            case "start" -> executeStartNode(instance, node, context);
            case "approval" -> executeApprovalNode(instance, node, context);
            case "condition" -> executeConditionNode(instance, node, context);
            case "cc" -> executeCcNode(instance, node, context);
            case "end" -> executeEndNode(instance, node, context);
            default -> ExecutionResult.failure("未知的节点类型: " + node.getNodeType());
        };
    }

    @Override
    public void triggerEvent(String instanceId, String eventType, Map<String, Object> eventData) {
        log.info("触发流程事件: instanceId={}, eventType={}", instanceId, eventType);
        
        // 根据事件类型处理
        switch (eventType) {
            case "timeout" -> handleTimeoutEvent(instanceId, eventData);
            case "remind" -> handleRemindEvent(instanceId, eventData);
            case "cancel" -> handleCancelEvent(instanceId, eventData);
            default -> log.debug("未处理的事件类型: {}", eventType);
        }
    }

    @Override
    public boolean evaluateCondition(String expression, ExecutionContext context) {
        if (expression == null || expression.isEmpty()) {
            return true;
        }

        try {
            StandardEvaluationContext evalContext = new StandardEvaluationContext();
            
            // 设置变量上下文
            if (context.getBusinessData() != null) {
                evalContext.setVariable("data", context.getBusinessData());
            }
            if (context.getVariables() != null) {
                context.getVariables().forEach(evalContext::setVariable);
            }

            Boolean result = expressionParser.parseExpression(expression)
                    .getValue(evalContext, Boolean.class);
            
            log.debug("条件评估: expression={}, result={}", expression, result);
            return Boolean.TRUE.equals(result);
            
        } catch (Exception e) {
            log.error("条件表达式评估失败: {}", expression, e);
            return false;
        }
    }

    @Override
    public String calculateNextNode(WorkflowDefinition definition, String currentNodeId, 
                                     ExecutionContext context) {
        WorkflowNode currentNode = findNode(definition, currentNodeId);
        if (currentNode == null) {
            return null;
        }

        // 条件节点：评估分支
        if ("condition".equals(currentNode.getNodeType())) {
            return evaluateConditionBranch(currentNode, context);
        }

        // 其他节点：直接返回下一节点
        return currentNode.getNextNodeId();
    }

    // ==================== 节点执行方法 ====================

    private ExecutionResult executeStartNode(WorkflowInstance instance, WorkflowNode node, 
                                             ExecutionContext context) {
        log.info("执行开始节点: instanceId={}", instance.getInstanceId());
        return ExecutionResult.success(node.getNextNodeId());
    }

    private ExecutionResult executeApprovalNode(WorkflowInstance instance, WorkflowNode node,
                                                 ExecutionContext context) {
        log.info("执行审批节点: instanceId={}, nodeName={}", instance.getInstanceId(), node.getNodeName());
        
        // 检查审批人
        List<String> approverIds = node.getApproverIds();
        if (approverIds == null || approverIds.isEmpty()) {
            log.warn("审批节点没有配置审批人: {}", node.getNodeId());
            // 自动通过
            return ExecutionResult.success(node.getNextNodeId());
        }

        // 设置当前审批人信息到上下文
        context.setVariable("approverType", node.getApproverType());
        context.setVariable("approveMode", node.getApproveMode());
        context.setVariable("timeoutHours", node.getTimeoutHours());

        // 返回等待审批
        return ExecutionResult.pending("等待审批: " + node.getNodeName());
    }

    private ExecutionResult executeConditionNode(WorkflowInstance instance, WorkflowNode node,
                                                  ExecutionContext context) {
        log.info("执行条件节点: instanceId={}", instance.getInstanceId());
        
        String nextNodeId = evaluateConditionBranch(node, context);
        if (nextNodeId == null) {
            log.warn("条件节点没有匹配的分支: {}", node.getNodeId());
            return ExecutionResult.failure("条件分支不匹配");
        }
        
        return ExecutionResult.success(nextNodeId);
    }

    private ExecutionResult executeCcNode(WorkflowInstance instance, WorkflowNode node,
                                           ExecutionContext context) {
        log.info("执行抄送节点: instanceId={}", instance.getInstanceId());
        
        // 抄送节点自动通过
        // 实际应发送通知给抄送人
        return ExecutionResult.success(node.getNextNodeId());
    }

    private ExecutionResult executeEndNode(WorkflowInstance instance, WorkflowNode node,
                                            ExecutionContext context) {
        log.info("执行结束节点: instanceId={}", instance.getInstanceId());
        return ExecutionResult.builder()
                .success(true)
                .status("completed")
                .message("流程结束")
                .build();
    }

    // ==================== 事件处理方法 ====================

    /**
     * 超时事件：把「已超过节点时限的待办」写进工作流自有日志表
     * （{@code workflow_task}，{@code task_type=0} 操作记录，action 复用 7-干预 —— 表内无「超时」枚举，
     * 不新造值），并复用已有站内信能力通知当前处理人。不再只 log.warn。
     *
     * <p><b>幂等</b>：以「同实例同节点是否已有 {@code 节点超时} 记录」去重，只在首次落记录并通知，
     * 避免定时扫描重复刷屏。</p>
     *
     * <p>事件数据：{@code taskId} 可选（指定则只检查该条待办），缺省检查实例全部待办。</p>
     */
    private void handleTimeoutEvent(String instanceId, Map<String, Object> eventData) {
        WorkflowInstanceEntity instance = loadInstance(instanceId);
        if (instance == null || !isInFlight(instance)) {
            log.info("忽略超时事件（实例不存在或已终态）: instanceId={}", instanceId);
            return;
        }
        int marked = 0;
        for (WorkflowTaskEntity task : resolveTargetTasks(instance, eventData)) {
            WorkflowNodeEntity node = task.getNodeId() != null
                    ? nodeMapper.selectByIdIncludeDeleted(task.getNodeId()) : null;
            Integer limitHours = node != null ? node.getTimeLimit() : null;
            if (limitHours == null || task.getCreateTime() == null
                    || task.getCreateTime().plusHours(limitHours).isAfter(LocalDateTime.now())) {
                continue; // 未配置时限或尚未到期，不算超时
            }
            if (hasTimeoutRecord(instance.getId(), task.getNodeId(), task.getCreateTime())) {
                continue; // 已记录过，幂等
            }
            String note = "节点超时：[" + task.getNodeName() + "] 已超过节点审批时限 "
                    + limitHours + " 小时仍未处理";
            insertRecord(instance, task.getNodeId(), task.getNodeName(),
                    null, "系统", WorkflowConverter.ACTION_INTERVENE, note);
            notifyAssignee(instance, task, "审批超时提醒", note);
            marked++;
        }
        log.warn("处理超时事件: instanceId={}, 新增超时记录={}", instanceId, marked);
    }

    /**
     * 催办事件：复用已有站内信能力（{@link NotificationService#sendSiteMessage}）通知待办处理人，
     * 并在工作流自有日志表落一条催办记录（action 复用 7-干预，表内无「催办」枚举，不新造值）。
     *
     * <p>事件数据：{@code taskId} 可选（指定则只催该条），{@code operatorId} 为催办发起人。</p>
     */
    private void handleRemindEvent(String instanceId, Map<String, Object> eventData) {
        WorkflowInstanceEntity instance = loadInstance(instanceId);
        if (instance == null || !isInFlight(instance)) {
            log.info("忽略催办事件（实例不存在或已终态）: instanceId={}", instanceId);
            return;
        }
        Long operatorId = toLong(eventData != null ? eventData.get("operatorId") : null);
        List<WorkflowTaskEntity> targets = resolveTargetTasks(instance, eventData);
        if (targets.isEmpty()) {
            log.info("催办无待办任务: instanceId={}", instanceId);
            return;
        }
        for (WorkflowTaskEntity task : targets) {
            String content = "您有审批待办「" + safeTitle(instance) + " / " + task.getNodeName()
                    + "」尚未处理，请尽快处理";
            notifyAssignee(instance, task, "审批催办", content);
            insertRecord(instance, task.getNodeId(), task.getNodeName(),
                    operatorId, null, WorkflowConverter.ACTION_INTERVENE, "催办：" + content);
        }
        log.info("处理催办事件: instanceId={}, 催办任务数={}, operatorId={}",
                instanceId, targets.size(), operatorId);
    }

    /**
     * 取消事件：经 {@link StateTransitionManager} 校验后把实例置为已取消（复用已有状态值
     * {@link WorkflowConverter#INST_CANCELLED}），并回收全部待办（status=1 已处理）。
     *
     * <p>与 {@code WorkflowServiceImpl.cancelWorkflow} 同语义，区别仅在入口
     * （引擎事件 vs 申请人 HTTP 取消）；本条是引擎事件侧的等价实现。</p>
     */
    private void handleCancelEvent(String instanceId, Map<String, Object> eventData) {
        WorkflowInstanceEntity instance = loadInstance(instanceId);
        if (instance == null) {
            log.warn("取消事件失败，实例不存在: instanceId={}", instanceId);
            return;
        }
        if (!isInFlight(instance)) {
            log.info("忽略取消事件（实例已是终态）: instanceId={}, status={}", instanceId, instance.getStatus());
            return;
        }
        Long operatorId = toLong(eventData != null ? eventData.get("operatorId") : null);
        String reason = eventData != null && eventData.get("reason") != null
                ? String.valueOf(eventData.get("reason")) : "流程已取消";

        WorkflowInstance model = new WorkflowInstance();
        model.setInstanceId(instanceId);
        model.setStatus(WorkflowConverter.instanceStatusToString(instance.getStatus()));
        StateTransitionManager.TransitionResult result =
                stateTransitionManager.transition(model, "cancelled", operatorId, reason);
        if (!result.isSuccess()) {
            log.warn("取消事件被状态机拒绝: instanceId={}, error={}", instanceId, result.getErrorMessage());
            return;
        }
        instance.setStatus(WorkflowConverter.INST_CANCELLED);
        instance.setFinishTime(LocalDateTime.now());
        instance.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(instance);

        closePendingTasks(instanceId, "流程已取消（引擎事件）");
        insertRecord(instance, instance.getCurrentNodeId(), instance.getCurrentNodeName(),
                operatorId, null, WorkflowConverter.ACTION_CANCEL, reason);
        log.info("处理取消事件成功: instanceId={}, operatorId={}", instanceId, operatorId);
    }

    // ==================== 事件处理辅助方法 ====================

    private WorkflowInstanceEntity loadInstance(String instanceId) {
        Long id = parseLongOrNull(instanceId);
        return id != null ? instanceMapper.selectById(id) : null;
    }

    /** 在途 = 审批中(0) 或 已挂起(5)，与 WorkflowServiceImpl 的 cancelInFlightByBusiness 同口径 */
    private static boolean isInFlight(WorkflowInstanceEntity instance) {
        Integer status = instance.getStatus();
        return status != null
                && (status == WorkflowConverter.INST_APPROVING || status == WorkflowConverter.INST_SUSPENDED);
    }

    /** 目标待办：eventData.taskId 指定则只取该条，否则取实例全部待办审批任务 */
    private List<WorkflowTaskEntity> resolveTargetTasks(WorkflowInstanceEntity instance,
                                                        Map<String, Object> eventData) {
        Long taskId = eventData != null ? toLong(eventData.get("taskId")) : null;
        LambdaQueryWrapper<WorkflowTaskEntity> wrapper = new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, instance.getId())
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING);
        if (taskId != null) {
            wrapper.eq(WorkflowTaskEntity::getId, taskId);
        }
        return taskMapper.selectList(wrapper);
    }

    /** 该节点自该待办创建以来是否已有「节点超时」记录（超时事件幂等判据） */
    private boolean hasTimeoutRecord(Long instanceId, Long nodeRowId, LocalDateTime taskCreateTime) {
        LambdaQueryWrapper<WorkflowTaskEntity> wrapper = new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, instanceId)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_RECORD)
                .likeRight(WorkflowTaskEntity::getComment, "节点超时");
        if (nodeRowId != null) {
            wrapper.eq(WorkflowTaskEntity::getNodeId, nodeRowId);
        }
        if (taskCreateTime != null) {
            wrapper.ge(WorkflowTaskEntity::getCreateTime, taskCreateTime);
        }
        Long count = taskMapper.selectCount(wrapper);
        return count != null && count > 0;
    }

    /**
     * 站内信通知处理人。占位任务（角色/负责人未解析出具体用户，assignee_id 为空）无接收人，
     * 跳过并记 debug（不静默）；发送失败记 error，不影响事件主流程。
     */
    private void notifyAssignee(WorkflowInstanceEntity instance, WorkflowTaskEntity task,
                                String title, String content) {
        if (task.getAssigneeId() == null) {
            log.debug("占位任务无接收人，跳过通知: instanceId={}, node={}",
                    instance.getId(), task.getNodeName());
            return;
        }
        try {
            notificationService.sendSiteMessage(task.getAssigneeId(), title, content);
        } catch (Exception e) {
            log.error("站内信发送失败: instanceId={}, receiverId={}",
                    instance.getId(), task.getAssigneeId(), e);
        }
    }

    /** 落一条工作流自有操作记录（workflow_task，task_type=0），用于超时/催办/取消留痕 */
    private void insertRecord(WorkflowInstanceEntity instance, Long nodeRowId, String nodeName,
                              Long operatorId, String operatorName, int actionCode, String comment) {
        WorkflowTaskEntity record = new WorkflowTaskEntity();
        record.setInstanceId(instance.getId());
        record.setNodeId(nodeRowId);
        record.setNodeName(nodeName);
        record.setTaskType(WorkflowConverter.TASK_TYPE_RECORD);
        record.setAssigneeId(operatorId);
        record.setAssigneeName(operatorName);
        record.setStatus(WorkflowConverter.TASK_STATUS_DONE);
        record.setAction(actionCode);
        record.setComment(comment);
        record.setHandleTime(LocalDateTime.now());
        record.setTenantId(instance.getTenantId());
        taskMapper.insert(record);
    }

    /** 回收实例全部待办（状态置为已有枚举值 1-已处理） */
    private void closePendingTasks(String instanceId, String note) {
        Long id = parseLongOrNull(instanceId);
        if (id == null) {
            return;
        }
        List<WorkflowTaskEntity> pending = taskMapper.selectList(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, id)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING));
        for (WorkflowTaskEntity task : pending) {
            task.setStatus(WorkflowConverter.TASK_STATUS_DONE);
            task.setComment(note);
            task.setHandleTime(LocalDateTime.now());
            task.setUpdateTime(LocalDateTime.now());
            taskMapper.updateById(task);
        }
    }

    private static String safeTitle(WorkflowInstanceEntity instance) {
        return instance.getTitle() != null ? instance.getTitle() : ("实例" + instance.getId());
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Long parseLongOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ==================== 辅助方法 ====================

    private WorkflowNode findNode(WorkflowDefinition definition, String nodeId) {
        if (definition.getNodes() == null) {
            return null;
        }
        return definition.getNodes().stream()
                .filter(n -> nodeId.equals(n.getNodeId()))
                .findFirst()
                .orElse(null);
    }

    private String evaluateConditionBranch(WorkflowNode conditionNode, ExecutionContext context) {
        List<ConditionBranch> branches = conditionNode.getBranches();
        if (branches == null || branches.isEmpty()) {
            return conditionNode.getNextNodeId();
        }

        // 按顺序评估每个分支
        for (ConditionBranch branch : branches) {
            if (evaluateCondition(branch.getExpression(), context)) {
                log.debug("条件分支匹配: branch={}, target={}", branch.getName(), branch.getTargetNodeId());
                return branch.getTargetNodeId();
            }
        }

        // 没有匹配的分支，返回默认下一节点
        return conditionNode.getNextNodeId();
    }
}
