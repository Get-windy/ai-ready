package cn.aiedge.workflow.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.config.TenantAdminConfig;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.Department;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.service.SysConfigService;
import cn.aiedge.workflow.engine.ExecutionContext;
import cn.aiedge.workflow.engine.StateTransitionManager;
import cn.aiedge.workflow.engine.WorkflowEngine;
import cn.aiedge.workflow.event.ApprovalCompletedEvent;
import cn.aiedge.workflow.entity.WorkflowDefinitionEntity;
import cn.aiedge.workflow.entity.WorkflowInstanceEntity;
import cn.aiedge.workflow.entity.WorkflowNodeEntity;
import cn.aiedge.workflow.entity.WorkflowTaskEntity;
import cn.aiedge.workflow.mapper.WorkflowDefinitionMapper;
import cn.aiedge.workflow.mapper.WorkflowInstanceMapper;
import cn.aiedge.workflow.mapper.WorkflowNodeMapper;
import cn.aiedge.workflow.mapper.WorkflowTaskMapper;
import cn.aiedge.workflow.model.*;
import cn.aiedge.workflow.model.WorkflowDefinition.WorkflowNode;
import cn.aiedge.workflow.service.WorkflowService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;

/**
 * 审批流程服务实现（PostgreSQL 持久化版本）
 *
 * 持久层：workflow_definition / workflow_node / workflow_instance / workflow_task 四张表。
 * 已完全移除 Redis CacheService 依赖，无 Redis 时全部功能可用。
 * 状态流转统一经 StateTransitionManager 校验；条件节点路由经 WorkflowEngine 的 SpEL 求值。
 *
 * 审批人解析：user 直取用户ID；role 经 sys_role.role_code → sys_user_role；
 * leader 取流程发起者所在部门的负责人，dept_leader 取节点配置部门的负责人；
 * dept 取节点配置部门（approverIds 逐项为部门ID）的全体正常成员（sys_user.status=1 启用，仅本部门不递归）。
 * 部门负责人取值：读 sys_department，leader_id 优先（直连用户），没有才按 leader_name 走 用户ID(纯数字) → username → real_name 匹配 sys_user；
 * 部门 leader 为空/停用或解析失败时沿 parent 链向上找。四级兜底：
 * 部门负责人/节点配置 → 租户最终兜底人（sys_config）→ 租户管理员（TENANT_ADMIN）；
 * 四级全落空（如申请人本人是唯一管理员）才落占位任务（assignee_id 为空）。
 * 每一格都回避申请人本人，并在 workflow_task.assignee_source 留痕。
 *
 * <h3>租户口径：四表「按表分治」（审计 B1 / 决策 D-2，2026-10-02）</h3>
 *
 * <p>四张表的租户语义**本来就不一样**，此前被当一类处理（全部登记在
 * {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}，一律靠本类手写条件）。现在拆成两组：</p>
 *
 * <ul>
 *   <li><b>{@code workflow_definition} / {@code workflow_node} —— 共享定义 + 租户覆盖，保留显式过滤。</b>
 *       读口径 {@code tenant_id IN (:当前租户, 0)}：内置流程落在 {@code tenant_id = 0}
 *       （{@link cn.aiedge.workflow.WorkflowSeedRunner} 与迁移种子），租户自建落本租户 ——
 *       详见 {@link #getWorkflowDefinitions}。写口径**必须落当前租户**：新建/更新定义与镜像节点
 *       都用会话租户（{@link #saveWorkflowDefinition} / {@link #mirrorNodes}），
 *       不允许把租户自建流程写成 {@code tenant_id = 0} 的"伪全局"行（那会跨租户可见）。
 *       ⇒ **不给这两张表加自动注入**（加了内置流程对任何租户会话都读不到）。</li>
 *
 *   <li><b>{@code workflow_instance} / {@code workflow_task} —— 在途实例与待办，无共享语义，强制隔离。</b>
 *       已移出忽略清单 ⇒ 读/改由多租户插件按**会话租户**自动注入，写入由插件 processInsert 兜底盖章
 *       （本类各写入点仍显式 {@code setTenantId}，插件见列已存在即不覆盖）。
 *       最容易出事的是"按 id 直取"的路径（{@code selectById / updateById}）：以前它们**不带任何租户条件**，
 *       任意租户拿到 id 就能读改别家实例；现在插件统一补上归属条件。
 *       ⚠️ 手工 SQL 例外：{@code WorkflowInstanceMapper} / {@code WorkflowTaskMapper} 的 4 条统计 SQL
 *       逐条 {@code @InterceptorIgnore(tenantLine = "true")} 并自写 {@code tenant_id} 条件，
 *       由 {@link #resolveSessionTenant} 供值（避开插件解析 {@code FILTER}/{@code INTERVAL}/JOIN 的风险）。</li>
 * </ul>
 *
 * <p><b>超管语义（刻意保留，不是漏洞）</b>：平台超管（{@code is_super_admin} / 角色 {@code SUPER_ADMIN}）
 * 经 {@code MyBatisPlusConfig.isTenantScopeExempt()} 对租户插件**整体豁免**，
 * 仍可跨租户巡检 / 用 {@code X-Tenant-Id} 切换租户。普通租户会话则由
 * {@code TenantHeaderInterceptor} 保证 {@code X-Tenant-Id == 会话租户}（不等直接 403），
 * 所以本类里"按请求头手写的显式条件"与"插件的自动注入值"对普通用户必然一致，不会互相打架。
 * 任何"收紧到连超管也读不到别家实例"的改法都会破坏平台巡检能力，故一律保留豁免。</p>
 *
 * <p><b>产品决策留档：租户能否修改系统流程（definition/node）—— 当前未定，尚未实现。</b>
 * 现状：{@link #getWorkflowDefinitions} 的列表里，内置流程（{@code tenant_id = 0}）与租户自建流程
 * 是同列表呈现的，前端看不出哪条是系统级；{@link #updateWorkflowDefinition} /
 * {@link #deleteWorkflowDefinition} 也**不做归属判定**（拿到 definitionId 就能改/删）。
 * 两种选择的后果：</p>
 * <ul>
 *   <li><b>不允许租户改系统流程</b>（推荐方向）：系统流程全局唯一、行为一致，平台升级不受存量租户影响；
 *       代价是需要"复制为租户流程"的入口，否则租户想微调任何一个节点都得整条重建。</li>
 *   <li><b>允许租户改系统流程</b>：灵活，且不用引入复制/覆盖机制；代价是同一份内置流程在不同租户下
 *       行为分叉，平台的流程升级只能"跳过被改过的租户"，排障时也难判定"这条规则是谁改的"。</li>
 * </ul>
 * <p>⚠️ 无论选哪边，都必须先补上"写操作的归属判定"（当前 {@code update/delete} 无归属校验，
 * 属于本组改造未覆盖的越权面），本组改造只解决"读得到哪些行"，不回答"能不能改系统流程"。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowServiceImpl implements WorkflowService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowInstanceMapper instanceMapper;
    private final WorkflowTaskMapper taskMapper;
    private final StateTransitionManager stateTransitionManager;
    private final WorkflowEngine workflowEngine;
    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final DepartmentMapper departmentMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final SysConfigService sysConfigService;
    private final TenantAdminConfig tenantAdminConfig;

    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 审批人来源（四级兜底：部门负责人 → 节点配置 → 租户兜底人 → 租户管理员） */
    private static final String SOURCE_DEPT_LEADER = "DEPT_LEADER";
    private static final String SOURCE_CONFIG = "CONFIG";
    private static final String SOURCE_FALLBACK = "FALLBACK";
    private static final String SOURCE_TENANT_ADMIN = "TENANT_ADMIN";
    private static final String SOURCE_APPLICANT_SELF = "APPLICANT_SELF";
    /** 与费用审批共用的租户兜底人配置（sys_config 单列 key） */
    private static final String CFG_FALLBACK = "expense.approval.fallback.approverId";

    // ==================== 流程定义管理 ====================

    @Override
    public WorkflowDefinition getWorkflowDefinition(String definitionId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        return entity == null ? null : WorkflowConverter.toModel(entity);
    }

    @Override
    public List<WorkflowDefinition> getWorkflowDefinitions(String type, Long tenantId) {
        LambdaQueryWrapper<WorkflowDefinitionEntity> wrapper = new LambdaQueryWrapper<>();
        if (tenantId != null) {
            // 读口径 = 「全局默认模板 + 租户自定义」，与本系统菜单树 / sys_config 的
            // 「tenant_id = 0 为全局默认、租户行覆盖之」完全同口径：
            //   内置流程由 WorkflowSeedRunner 写入 tenant_id = 0，迁移种子的流程也是 0；
            //   前端恒发 X-Tenant-Id = 1，若按严格 eq(tenant_id, 1) 过滤 → 台账恒空。
            // ⚠️ 仅**读**路径放开到 0；写入（saveWorkflowDefinition）仍落当前租户，
            //    不得把租户新建的流程写到全局行（否则会跨租户可见）。
            wrapper.and(w -> w.eq(WorkflowDefinitionEntity::getTenantId, tenantId)
                    .or().eq(WorkflowDefinitionEntity::getTenantId, 0L));
        }
        Integer processType = WorkflowConverter.processTypeToInt(type);
        if (processType != null) {
            wrapper.eq(WorkflowDefinitionEntity::getProcessType, processType);
        }
        wrapper.orderByAsc(WorkflowDefinitionEntity::getId);
        List<WorkflowDefinition> result = new ArrayList<>();
        for (WorkflowDefinitionEntity entity : definitionMapper.selectList(wrapper)) {
            result.add(WorkflowConverter.toModel(entity));
        }
        return result;
    }

    @Override
    public WorkflowDefinition saveWorkflowDefinition(WorkflowDefinition definition, Long tenantId) {
        if (definition.getDefinitionId() == null || definition.getDefinitionId().isBlank()) {
            // 新建
            WorkflowDefinitionEntity entity = new WorkflowDefinitionEntity();
            entity.setProcessCode(definition.getCode() != null && !definition.getCode().isBlank()
                    ? definition.getCode()
                    : "WF_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase());
            entity.setProcessName(definition.getName());
            entity.setProcessType(WorkflowConverter.processTypeToInt(definition.getType()));
            entity.setDescription(definition.getDescription());
            entity.setProcessConfig(WorkflowConverter.nodesToJson(definition.getNodes()));
            entity.setVersion(Math.max(definition.getVersion(), 1));
            entity.setIsDefault(1);
            entity.setStatus(definition.isEnabled() ? 1 : 0);
            entity.setTenantId(tenantId);
            definitionMapper.insert(entity);
            mirrorNodes(entity.getId(), definition.getNodes(), tenantId);
            log.info("新建流程定义: id={}, code={}", entity.getId(), entity.getProcessCode());
            return WorkflowConverter.toModel(definitionMapper.selectById(entity.getId()));
        }
        // 更新（保持既有契约：POST 带 definitionId 即为更新）
        return updateWorkflowDefinition(definition.getDefinitionId(), definition, tenantId);
    }

    @Override
    public WorkflowDefinition updateWorkflowDefinition(String definitionId, WorkflowDefinition definition, Long tenantId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        if (entity == null) {
            throw new RuntimeException("流程定义不存在: " + definitionId);
        }
        // ⚠️ 审计 14 模块 P1：已启用(status=1)的流程定义原先可以**原地改写** ——
        //    `process_config`（节点/审批人/条件）被直接覆盖，只有 version 自增、没有历史快照。
        //    正在流转中的实例会按新配置继续走，于是「同一张单前后两步按两套规则审批」，
        //    事后既看不出改过、也查不到改之前是什么。
        //    口径：要改先停用（POST /api/workflow/definitions/{id}/disable），改完再发布。
        //    （真正的版本快照是更大的改造，本次先把"改活流程"这条旁路堵住。）
        if (entity.getStatus() != null && entity.getStatus() == 1) {
            throw new RuntimeException("流程定义已启用，不能直接修改；请先停用，改完再发布");
        }
        if (definition.getName() != null) {
            entity.setProcessName(definition.getName());
        }
        if (definition.getCode() != null && !definition.getCode().isBlank()) {
            entity.setProcessCode(definition.getCode());
        }
        if (definition.getType() != null) {
            entity.setProcessType(WorkflowConverter.processTypeToInt(definition.getType()));
        }
        if (definition.getDescription() != null) {
            entity.setDescription(definition.getDescription());
        }
        if (definition.getNodes() != null) {
            entity.setProcessConfig(WorkflowConverter.nodesToJson(definition.getNodes()));
        }
        entity.setVersion((entity.getVersion() != null ? entity.getVersion() : 1) + 1);
        entity.setStatus(definition.isEnabled() ? 1 : 2);
        entity.setUpdateTime(LocalDateTime.now());
        definitionMapper.updateById(entity);
        if (definition.getNodes() != null) {
            mirrorNodes(entity.getId(), definition.getNodes(), tenantId);
        }
        log.info("更新流程定义: id={}, version={}", entity.getId(), entity.getVersion());
        return WorkflowConverter.toModel(definitionMapper.selectById(entity.getId()));
    }

    @Override
    public boolean publishWorkflowDefinition(String definitionId, Long tenantId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        if (entity == null) {
            return false;
        }
        entity.setStatus(1);
        entity.setUpdateTime(LocalDateTime.now());
        definitionMapper.updateById(entity);
        log.info("发布流程定义: id={}", entity.getId());
        return true;
    }

    @Override
    public boolean disableWorkflowDefinition(String definitionId, Long tenantId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        if (entity == null) {
            return false;
        }
        entity.setStatus(2);
        entity.setUpdateTime(LocalDateTime.now());
        definitionMapper.updateById(entity);
        log.info("停用流程定义: id={}", entity.getId());
        return true;
    }

    @Override
    public long countDefinitionInstances(String definitionId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        if (entity == null) {
            return 0;
        }
        return instanceMapper.selectCount(new LambdaQueryWrapper<WorkflowInstanceEntity>()
                .eq(WorkflowInstanceEntity::getDefinitionId, entity.getId()));
    }

    @Override
    public boolean deleteWorkflowDefinition(String definitionId, Long tenantId) {
        WorkflowDefinitionEntity entity = findDefinitionEntity(definitionId);
        if (entity == null) {
            return false;
        }
        long instanceCount = countDefinitionInstances(definitionId);
        if (instanceCount > 0) {
            log.warn("流程定义存在 {} 个实例引用，禁止删除: {}", instanceCount, definitionId);
            return false;
        }
        definitionMapper.deleteById(entity.getId());
        nodeMapper.delete(new LambdaQueryWrapper<WorkflowNodeEntity>()
                .eq(WorkflowNodeEntity::getDefinitionId, entity.getId()));
        log.info("删除流程定义: id={}", entity.getId());
        return true;
    }

    // ==================== 流程实例管理 ====================

    @Override
    public WorkflowInstance startWorkflow(String definitionId, String businessType,
            String businessId, Map<String, Object> businessData, Long applicantId, Long tenantId) {

        WorkflowDefinition definition = getWorkflowDefinition(definitionId);
        if (definition == null) {
            throw new RuntimeException("流程定义不存在: " + definitionId);
        }
        if (!definition.isEnabled()) {
            throw new RuntimeException("流程定义未发布或已停用: " + definitionId);
        }

        Long defDbId = Long.valueOf(definition.getDefinitionId());
        WorkflowNode firstNode = findFirstApprovalNode(definition);

        WorkflowInstanceEntity entity = new WorkflowInstanceEntity();
        entity.setDefinitionId(defDbId);
        entity.setBusinessId(parseLongOrNull(businessId));
        entity.setBusinessType(businessType);
        entity.setTitle(definition.getName());
        entity.setApplicantId(applicantId);
        entity.setApplicantName(resolveUserName(applicantId));
        entity.setStatus(WorkflowConverter.INST_APPROVING);
        entity.setTenantId(tenantId);
        entity.setFormData(WorkflowConverter.toJson(businessData));

        if (firstNode != null) {
            WorkflowNodeEntity nodeRow = findNodeRow(defDbId, firstNode.getNodeId());
            entity.setCurrentNodeId(nodeRow != null ? nodeRow.getId() : null);
            entity.setCurrentNodeName(firstNode.getNodeName());
        }
        instanceMapper.insert(entity);

        // 提交记录
        insertRecordTask(entity, null, "发起申请", applicantId, entity.getApplicantName(),
                WorkflowConverter.ACTION_SUBMIT, "提交审批申请");

        // 首个审批节点的待办任务
        if (firstNode != null) {
            createPendingTasks(entity, firstNode);
        }

        log.info("发起流程: instanceId={}, definitionId={}", entity.getId(), definitionId);
        return getWorkflowInstance(String.valueOf(entity.getId()));
    }

    @Override
    public WorkflowInstance getWorkflowInstance(String instanceId) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        return entity == null ? null : toInstanceModel(entity);
    }

    @Override
    public List<WorkflowInstance> getMyPendingApprovals(Long userId, int page, int pageSize, Long tenantId) {
        if (userId == null) {
            return List.of();
        }
        Page<WorkflowTaskEntity> taskPage = taskMapper.selectPage(new Page<>(page, pageSize),
                new LambdaQueryWrapper<WorkflowTaskEntity>()
                        .eq(WorkflowTaskEntity::getAssigneeId, userId)
                        .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING)
                        .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL)
                        .orderByDesc(WorkflowTaskEntity::getId));
        return loadInstancesPreserveOrder(taskPage.getRecords().stream()
                .map(WorkflowTaskEntity::getInstanceId).toList());
    }

    @Override
    public List<WorkflowInstance> getMyApproved(Long userId, int page, int pageSize, Long tenantId) {
        if (userId == null) {
            return List.of();
        }
        Page<WorkflowTaskEntity> taskPage = taskMapper.selectPage(new Page<>(page, pageSize),
                new LambdaQueryWrapper<WorkflowTaskEntity>()
                        .eq(WorkflowTaskEntity::getAssigneeId, userId)
                        .in(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_DONE,
                                WorkflowConverter.TASK_STATUS_TRANSFERRED)
                        .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL)
                        .orderByDesc(WorkflowTaskEntity::getId));
        return loadInstancesPreserveOrder(taskPage.getRecords().stream()
                .map(WorkflowTaskEntity::getInstanceId).toList());
    }

    @Override
    public List<WorkflowInstance> getMyApplications(Long userId, int page, int pageSize, Long tenantId) {
        if (userId == null) {
            return List.of();
        }
        Page<WorkflowInstanceEntity> entityPage = instanceMapper.selectPage(new Page<>(page, pageSize),
                new LambdaQueryWrapper<WorkflowInstanceEntity>()
                        .eq(WorkflowInstanceEntity::getApplicantId, userId)
                        .orderByDesc(WorkflowInstanceEntity::getId));
        List<WorkflowInstance> result = new ArrayList<>();
        for (WorkflowInstanceEntity entity : entityPage.getRecords()) {
            result.add(toInstanceModel(entity));
        }
        return result;
    }

    @Override
    public boolean cancelWorkflow(String instanceId, Long userId, String reason) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null || !Objects.equals(entity.getApplicantId(), userId)) {
            return false;
        }
        if (!transitionTo(entity, "cancelled", userId, reason)) {
            return false;
        }
        entity.setFinishTime(LocalDateTime.now());
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        closePendingTasks(entity.getId(), "流程已取消");
        insertRecordTask(entity, entity.getCurrentNodeId(), entity.getCurrentNodeName(),
                userId, resolveUserName(userId), WorkflowConverter.ACTION_CANCEL, reason);

        log.info("取消流程: instanceId={}, userId={}", instanceId, userId);
        return true;
    }

    @Override
    public int cancelInFlightByBusiness(String businessType, Long businessId, Long operatorId, String reason) {
        if (businessType == null || businessId == null) {
            return 0;
        }
        // 在途 = 审批中 + 已挂起（均为非终态，防止同一单据堆积多条进行中实例）
        List<WorkflowInstanceEntity> inFlight = instanceMapper.selectList(
                new LambdaQueryWrapper<WorkflowInstanceEntity>()
                        .eq(WorkflowInstanceEntity::getBusinessType, businessType)
                        .eq(WorkflowInstanceEntity::getBusinessId, businessId)
                        .in(WorkflowInstanceEntity::getStatus,
                                WorkflowConverter.INST_APPROVING, WorkflowConverter.INST_SUSPENDED));
        int cancelled = 0;
        for (WorkflowInstanceEntity entity : inFlight) {
            if (!transitionTo(entity, "cancelled", operatorId, reason)) {
                log.warn("取消在途实例失败(状态机拒绝): instanceId={}, status={}", entity.getId(), entity.getStatus());
                continue;
            }
            entity.setFinishTime(LocalDateTime.now());
            entity.setUpdateTime(LocalDateTime.now());
            instanceMapper.updateById(entity);

            closePendingTasks(entity.getId(), "流程已取消");
            insertRecordTask(entity, entity.getCurrentNodeId(), entity.getCurrentNodeName(),
                    operatorId, resolveUserName(operatorId), WorkflowConverter.ACTION_CANCEL, reason);
            cancelled++;
        }
        if (cancelled > 0) {
            log.info("取消在途审批实例: bizType={}, bizId={}, count={}, reason={}",
                    businessType, businessId, cancelled, reason);
        }
        return cancelled;
    }

    @Override
    public Map<String, Object> findInFlightByBusiness(String businessType, Long businessId) {
        if (businessType == null || businessId == null) {
            return null;
        }
        // 在途 = 审批中 + 已挂起（与 cancelInFlightByBusiness 口径一致），取最新一条
        WorkflowInstanceEntity entity = instanceMapper.selectOne(
                new LambdaQueryWrapper<WorkflowInstanceEntity>()
                        .eq(WorkflowInstanceEntity::getBusinessType, businessType)
                        .eq(WorkflowInstanceEntity::getBusinessId, businessId)
                        .in(WorkflowInstanceEntity::getStatus,
                                WorkflowConverter.INST_APPROVING, WorkflowConverter.INST_SUSPENDED)
                        .orderByDesc(WorkflowInstanceEntity::getId)
                        .last("LIMIT 1"));
        if (entity == null) {
            return null;
        }
        Map<String, Object> result = new HashMap<>();
        result.put("instanceId", String.valueOf(entity.getId()));
        WorkflowTaskEntity pending = findPendingTask(entity.getId(), null);
        result.put("currentTaskId", pending != null ? String.valueOf(pending.getId()) : null);
        return result;
    }

    // ==================== 审批操作 ====================

    @Override
    public boolean approve(String instanceId, Long userId, String comment) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null || !Objects.equals(entity.getStatus(), WorkflowConverter.INST_APPROVING)) {
            return false;
        }
        WorkflowDefinition definition = getWorkflowDefinition(String.valueOf(entity.getDefinitionId()));
        if (definition == null) {
            log.warn("流程定义缺失，无法审批: definitionId={}", entity.getDefinitionId());
            return false;
        }

        // 完成当前用户的待办任务（返回该任务行，供 approveMode 节点级判定定位节点）
        WorkflowTaskEntity currentTask =
                completeUserTask(entity, userId, WorkflowConverter.ACTION_APPROVE, comment);

        // approveMode（或签/会签）节点级判定：未通过则不流转，等待同节点其余审批人。
        // 只在此既有入口上加分支，不改状态机。
        if (!nodePassedAfterApprove(entity, definition, currentTask)) {
            log.info("审批节点未通过（approveMode={}），等待其余审批人: instanceId={}, userId={}",
                    resolveTaskApproveMode(definition, currentTask), instanceId, userId);
            return true;
        }

        // 经引擎计算下一节点（线性 nextNodeId 或条件节点的 SpEL 分支求值）
        ExecutionContext context = ExecutionContext.builder()
                .instanceId(instanceId)
                .definitionId(definition.getDefinitionId())
                .businessData(WorkflowConverter.parseMap(entity.getFormData()))
                .applicantId(entity.getApplicantId())
                .approverId(userId)
                .comment(comment)
                .build();

        WorkflowNode nextNode = resolveNextNode(definition, resolveNodeCode(entity.getCurrentNodeId()), context, entity);

        if (nextNode == null || "end".equals(nextNode.getNodeType())) {
            // 流程结束
            if (!transitionTo(entity, "approved", userId, comment)) {
                return false;
            }
            entity.setResult(0);
            entity.setFinishTime(LocalDateTime.now());
        } else {
            // 推进到下一审批节点
            Long defDbId = entity.getDefinitionId();
            WorkflowNodeEntity nodeRow = findNodeRow(defDbId, nextNode.getNodeId());
            entity.setCurrentNodeId(nodeRow != null ? nodeRow.getId() : null);
            entity.setCurrentNodeName(nextNode.getNodeName());
        }
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        if (nextNode != null && !"end".equals(nextNode.getNodeType())) {
            createPendingTasks(entity, nextNode);
        } else {
            // 第二期：实例到达 approved 终态，发布事件（事务提交后异步回调业务模块回写单据）
            publishApprovalCompleted(entity, "approved", userId, comment);
        }

        log.info("审批通过: instanceId={}, userId={}", instanceId, userId);
        return true;
    }

    @Override
    public boolean reject(String instanceId, Long userId, String comment) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null || !Objects.equals(entity.getStatus(), WorkflowConverter.INST_APPROVING)) {
            return false;
        }

        completeUserTask(entity, userId, WorkflowConverter.ACTION_REJECT, comment);

        if (!transitionTo(entity, "rejected", userId, comment)) {
            return false;
        }
        entity.setResult(1);
        entity.setFinishTime(LocalDateTime.now());
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        // 任一审批人拒绝即节点拒绝、流程终止：回收本实例其余待办（会签场景下避免残留无人认领的待办）
        closePendingTasks(entity.getId(), "流程已驳回");

        // 第二期：实例到达 rejected 终态，发布事件（事务提交后异步回调业务模块回写单据）
        publishApprovalCompleted(entity, "rejected", userId, comment);

        log.info("审批拒绝: instanceId={}, userId={}", instanceId, userId);
        return true;
    }

    @Override
    public boolean transfer(String instanceId, Long fromUserId, Long toUserId, String comment) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null || toUserId == null) {
            return false;
        }

        // 定位待办任务：优先转出人本人的，其次该实例任意待办（兼容实例级接口调用）
        WorkflowTaskEntity task = findPendingTask(entity.getId(), fromUserId);
        if (task == null) {
            task = findPendingTask(entity.getId(), null);
        }
        if (task == null) {
            log.warn("转交失败，实例无待办任务: instanceId={}", instanceId);
            return false;
        }

        task.setStatus(WorkflowConverter.TASK_STATUS_TRANSFERRED);
        task.setAction(WorkflowConverter.ACTION_TRANSFER);
        task.setComment(comment);
        task.setHandleTime(LocalDateTime.now());
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.updateById(task);

        WorkflowTaskEntity newTask = new WorkflowTaskEntity();
        newTask.setInstanceId(entity.getId());
        newTask.setNodeId(task.getNodeId());
        newTask.setNodeName(task.getNodeName());
        newTask.setTaskType(WorkflowConverter.TASK_TYPE_APPROVAL);
        newTask.setAssigneeId(toUserId);
        newTask.setAssigneeName(resolveUserName(toUserId));
        newTask.setStatus(WorkflowConverter.TASK_STATUS_PENDING);
        newTask.setTenantId(entity.getTenantId());
        taskMapper.insert(newTask);

        log.info("转交审批: instanceId={}, from={}, to={}", instanceId, fromUserId, toUserId);
        return true;
    }

    @Override
    public boolean withdraw(String instanceId, Long userId, String reason) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null || !Objects.equals(entity.getApplicantId(), userId)) {
            return false;
        }
        if (!transitionTo(entity, "withdrawn", userId, reason)) {
            return false;
        }
        entity.setFinishTime(LocalDateTime.now());
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        closePendingTasks(entity.getId(), "流程已撤回");
        insertRecordTask(entity, entity.getCurrentNodeId(), entity.getCurrentNodeName(),
                userId, resolveUserName(userId), WorkflowConverter.ACTION_WITHDRAW, reason);

        log.info("撤回流程: instanceId={}, userId={}", instanceId, userId);
        return true;
    }

    // ==================== 审批记录 ====================

    @Override
    public List<ApprovalRecord> getApprovalRecords(String instanceId) {
        List<WorkflowTaskEntity> tasks = taskMapper.selectList(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, parseLongOrNull(instanceId))
                .orderByAsc(WorkflowTaskEntity::getCreateTime)
                .orderByAsc(WorkflowTaskEntity::getId));
        List<ApprovalRecord> result = new ArrayList<>();
        for (WorkflowTaskEntity task : tasks) {
            result.add(WorkflowConverter.toRecord(task));
        }
        return result;
    }

    @Override
    public List<ApprovalRecord> getApprovalHistory(String businessType, String businessId) {
        WorkflowInstanceEntity entity = instanceMapper.selectOne(new LambdaQueryWrapper<WorkflowInstanceEntity>()
                .eq(WorkflowInstanceEntity::getBusinessType, businessType)
                .eq(WorkflowInstanceEntity::getBusinessId, parseLongOrNull(businessId))
                .orderByDesc(WorkflowInstanceEntity::getId)
                .last("LIMIT 1"));
        if (entity == null) {
            return new ArrayList<>();
        }
        return getApprovalRecords(String.valueOf(entity.getId()));
    }

    // ==================== 统计查询 ====================

    @Override
    public int getPendingCount(Long userId, Long tenantId) {
        if (userId == null) {
            return 0;
        }
        Long count = taskMapper.selectCount(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getAssigneeId, userId)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL));
        return count != null ? count.intValue() : 0;
    }

    @Override
    public Map<String, Object> getWorkflowStatus(String instanceId) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null) {
            return Map.of("exists", false);
        }

        Map<String, Object> status = new HashMap<>();
        status.put("exists", true);
        status.put("instanceId", instanceId);
        status.put("status", WorkflowConverter.instanceStatusToString(entity.getStatus()));
        status.put("currentNode", entity.getCurrentNodeName());
        status.put("applicantId", entity.getApplicantId());
        status.put("applyTime", entity.getCreateTime());
        status.put("completeTime", entity.getFinishTime());

        List<ApprovalRecord> records = getApprovalRecords(instanceId);
        status.put("approvalCount", records.size());
        status.put("records", records);

        return status;
    }

    // ==================== 分页查询 ====================

    @Override
    public Map<String, Object> pageInstances(int pageNum, int pageSize, String processName, String status,
                                             String startDate, String endDate, Long tenantId) {
        // 流程名称过滤：先匹配定义再按 definition_id 过滤（null = 未按名称过滤；空列表 = 无匹配定义 → 结果必空）
        List<Long> defIds = resolveDefinitionIdsByName(processName);
        if (defIds != null && defIds.isEmpty()) {
            return pageResult(List.of(), 0, pageNum, pageSize);
        }

        LambdaQueryWrapper<WorkflowInstanceEntity> wrapper = instanceWrapper(defIds, startDate, endDate, tenantId);
        // 状态过滤（兼容监控页词汇 running/completed 与规范词汇 approving/approved 等；未知值不过滤）
        Integer statusInt = WorkflowConverter.instanceStatusToInt(status);
        if (statusInt != null) {
            wrapper.eq(WorkflowInstanceEntity::getStatus, statusInt);
        }
        wrapper.orderByDesc(WorkflowInstanceEntity::getId);

        Page<WorkflowInstanceEntity> entityPage = instanceMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);

        List<Map<String, Object>> records = new ArrayList<>();
        for (WorkflowInstanceEntity entity : entityPage.getRecords()) {
            records.add(toMonitorRecord(entity));
        }
        return pageResult(records, entityPage.getTotal(), pageNum, pageSize);
    }

    @Override
    public Map<String, Object> statInstances(String processName, String status,
                                             String startDate, String endDate, Long tenantId) {
        Map<String, Object> stat = new LinkedHashMap<>();
        // 与列表完全同口径的筛选条件（名称 / 时间区间 / 租户 / 状态），保证「统计卡 = 全量真聚合」
        List<Long> defIds = resolveDefinitionIdsByName(processName);
        Integer statusInt = WorkflowConverter.instanceStatusToInt(status);

        if (defIds != null && defIds.isEmpty()) {
            // 按流程名称过滤但无匹配定义 → 所有分组为 0
            stat.put("total", 0L);
            stat.put("running", 0L);
            stat.put("completed", 0L);
            stat.put("rejected", 0L);
            stat.put("withdrawn", 0L);
            stat.put("cancelled", 0L);
            stat.put("suspended", 0L);
            stat.put("terminated", 0L);
            return stat;
        }

        // 逐状态计数（status 为空行不计入任何分组，但计入 total）
        long total = 0L;
        for (int s = WorkflowConverter.INST_APPROVING; s <= WorkflowConverter.INST_TERMINATED; s++) {
            long count = 0L;
            if (statusInt == null || statusInt == s) {
                LambdaQueryWrapper<WorkflowInstanceEntity> wrapper = instanceWrapper(defIds, startDate, endDate, tenantId);
                wrapper.eq(WorkflowInstanceEntity::getStatus, s);
                count = instanceMapper.selectCount(wrapper);
            }
            stat.put(statKeyOf(s), count);
            total += count;
        }
        // total 单独取一次：覆盖「状态列为空」的历史脏行，与分页 total 口径严格一致
        LambdaQueryWrapper<WorkflowInstanceEntity> totalWrapper = instanceWrapper(defIds, startDate, endDate, tenantId);
        if (statusInt != null) {
            totalWrapper.eq(WorkflowInstanceEntity::getStatus, statusInt);
        }
        stat.put("total", instanceMapper.selectCount(totalWrapper));
        // 统计卡口径：卡片仅「终止」计数，不含「挂起」（旧实现把二者合并，见《流程实例开发文档》§5.4）
        return stat;
    }

    /** 状态码 → 统计字段名（卡片直接按字段取值） */
    private static String statKeyOf(int status) {
        return switch (status) {
            case WorkflowConverter.INST_APPROVED -> "completed";
            case WorkflowConverter.INST_REJECTED -> "rejected";
            case WorkflowConverter.INST_WITHDRAWN -> "withdrawn";
            case WorkflowConverter.INST_CANCELLED -> "cancelled";
            case WorkflowConverter.INST_SUSPENDED -> "suspended";
            case WorkflowConverter.INST_TERMINATED -> "terminated";
            default -> "running";
        };
    }

    /**
     * 流程名称 → 定义ID集合
     *
     * @return null 表示「未按流程名称过滤」；空列表表示「按名称过滤但无匹配定义」（调用方应返回空结果）
     */
    private List<Long> resolveDefinitionIdsByName(String processName) {
        if (processName == null || processName.isBlank()) {
            return null;
        }
        return definitionMapper.selectList(new LambdaQueryWrapper<WorkflowDefinitionEntity>()
                        .like(WorkflowDefinitionEntity::getProcessName, processName))
                .stream().map(WorkflowDefinitionEntity::getId).toList();
    }

    /**
     * 解析「当前会话租户」作用域 —— instance / task 两张强制隔离表的统一租户判据。
     *
     * <p><b>优先级与理由</b>：</p>
     * <ol>
     *   <li><b>平台超管</b>（{@code isTenantScopeExempt}）⇒ 返回请求头带来的 {@code headerTenantId}。
     *       超管对多租户插件整体豁免（可跨租户巡检、可用 {@code X-Tenant-Id} 切换租户），
     *       此时"头"就是唯一判据：带头 = 按该租户收敛，不带头（null）= 全局视野。
     *       <b>这是刻意保留的能力</b>，不是漏注。</li>
     *   <li><b>普通登录会话</b> ⇒ 返回会话租户（{@code session.tenantId}）。
     *       不用请求头：{@code TenantHeaderInterceptor} 已保证头与会话租户一致（不等即 403），
     *       但万一某条路径没走到那个拦截器，也必须以会话为准 —— 头是客户端可改的，
     *       以头为准等于把隔离交给调用方。</li>
     *   <li><b>无会话租户</b>（登录入口/异步回调/调度线程）⇒ 退回 {@code headerTenantId}（通常为 null）
     *       并返回 null。调用方此时**不写租户条件**，与插件对"未登录线程整体跳过注入"
     *       的既有口径一致（见 {@code AiReadyTenantLineInnerInterceptor#shouldSkip}）——
     *       异步/无会话链路本来就没有租户上下文，强行 fail-closed 会把审批回调整体打断。</li>
     * </ol>
     *
     * @param headerTenantId 控制器透传的 {@code X-Tenant-Id}（可空）
     * @return 用于 WHERE 的租户值；null = 不加租户条件（超管全局 / 无租户上下文）
     */
    private Long resolveSessionTenant(Long headerTenantId) {
        if (MyBatisPlusConfig.isTenantScopeExempt()) {
            return headerTenantId;
        }
        Long sessionTenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (sessionTenantId != null) {
            return sessionTenantId;
        }
        return headerTenantId;
    }

    /**
     * 流程实例查询公共条件（租户 / 定义 / 开始时间区间）
     *
     * <p>说明：{@code workflow_instance} 已**移出**租户插件忽略清单（审计 B1 / D-2），
     * Mapper 的 wrapper 查询由插件按会话租户自动注入；此处仍显式再写一遍租户条件，
     * 目的是**超管可切换租户**：插件对超管整体豁免，若这里不写，超管带
     * {@code X-Tenant-Id = 2} 时也会看到全部租户的实例，"切换租户"就失灵了。
     * 对普通会话两者取值必然相同（{@code TenantHeaderInterceptor} 保证），是冗余但无害的防线。</p>
     */
    private LambdaQueryWrapper<WorkflowInstanceEntity> instanceWrapper(List<Long> defIds,
                                                                      String startDate, String endDate, Long tenantId) {
        LambdaQueryWrapper<WorkflowInstanceEntity> wrapper = new LambdaQueryWrapper<>();
        Long scopedTenantId = resolveSessionTenant(tenantId);
        if (scopedTenantId != null) {
            wrapper.eq(WorkflowInstanceEntity::getTenantId, scopedTenantId);
        }
        if (defIds != null) {
            wrapper.in(WorkflowInstanceEntity::getDefinitionId, defIds);
        }
        // 开始时间（create_time）闭区间：YYYY-MM-DD 解析失败即忽略该边界（不静默失效，也不报错）
        LocalDateTime from = parseDayStart(startDate);
        if (from != null) {
            wrapper.ge(WorkflowInstanceEntity::getCreateTime, from);
        }
        LocalDateTime to = parseDayStart(endDate);
        if (to != null) {
            wrapper.lt(WorkflowInstanceEntity::getCreateTime, to.plusDays(1));
        }
        return wrapper;
    }

    /** YYYY-MM-DD → 当日 00:00；空值或非法格式返回 null */
    private static LocalDateTime parseDayStart(String day) {
        if (day == null || day.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(day.trim()).atStartOfDay();
        } catch (Exception e) {
            log.warn("[workflow] 日期参数非法，已忽略: {}", day);
            return null;
        }
    }

    @Override
    public Map<String, Object> pageTasks(String tab, Long userId, int pageNum, int pageSize, Long tenantId) {
        return pageTasks(tab, userId, pageNum, pageSize, tenantId, null, null, null, null, null);
    }

    @Override
    public Map<String, Object> pageTasks(String tab, Long userId, int pageNum, int pageSize, Long tenantId,
                                         String taskName, String processName) {
        return pageTasks(tab, userId, pageNum, pageSize, tenantId, taskName, processName, null, null, null);
    }

    @Override
    public Map<String, Object> pageTasks(String tab, Long userId, int pageNum, int pageSize, Long tenantId,
                                         String taskName, String processName, String priority,
                                         String startDate, String endDate) {
        if (userId == null) {
            return pageResult(List.of(), 0, pageNum, pageSize);
        }
        // 流程名称 → 实例ID集合。空集必须短路返回空页（按不存在的流程名过滤不得退化成全量）
        List<Long> instanceIds = resolveInstanceIdsByProcessName(processName);
        if (instanceIds != null && instanceIds.isEmpty()) {
            return pageResult(List.of(), 0, pageNum, pageSize);
        }
        QueryWrapper<WorkflowTaskEntity> wrapper =
                taskWrapper(tab, userId, tenantId, taskName, instanceIds, priority, startDate, endDate, null);
        wrapper.orderByDesc("id");

        Page<WorkflowTaskEntity> taskPage = taskMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);

        List<Map<String, Object>> records = new ArrayList<>();
        for (WorkflowTaskEntity task : taskPage.getRecords()) {
            records.add(toTaskRecord(task));
        }
        return pageResult(records, taskPage.getTotal(), pageNum, pageSize);
    }

    @Override
    public Map<String, Object> statTasks(String tab, Long userId, Long tenantId, String taskName,
                                         String processName, String priority, String startDate, String endDate) {
        Map<String, Object> stat = new LinkedHashMap<>();
        List<Long> instanceIds = resolveInstanceIdsByProcessName(processName);
        if (userId == null || (instanceIds != null && instanceIds.isEmpty())) {
            // 无登录人 / 流程名无匹配定义 → 全部计数为 0（与分页空页同口径）
            for (String key : TASK_STAT_KEYS) {
                stat.put(key, 0L);
            }
            return stat;
        }

        // total 单独取一次：与分页 total 严格同口径（含 status/action/priority 为 NULL 的历史脏行）
        stat.put("total", countTasks(tab, userId, tenantId, taskName, instanceIds,
                priority, startDate, endDate, null));

        // 状态 / 动作 / 优先级三组分布各用一次 GROUP BY（服务端全量真聚合，不是当页条数）
        Map<String, Long> byStatus = groupCount(tab, userId, tenantId, taskName, instanceIds,
                priority, startDate, endDate, "status");
        stat.put("pending", byStatus.getOrDefault(String.valueOf(WorkflowConverter.TASK_STATUS_PENDING), 0L));
        stat.put("done", byStatus.getOrDefault(String.valueOf(WorkflowConverter.TASK_STATUS_DONE), 0L));
        stat.put("transferred", byStatus.getOrDefault(String.valueOf(WorkflowConverter.TASK_STATUS_TRANSFERRED), 0L));

        Map<String, Long> byPriority = groupCount(tab, userId, tenantId, taskName, instanceIds,
                priority, startDate, endDate, "priority");
        stat.put("priorityHigh", byPriority.getOrDefault("high", 0L));
        stat.put("priorityMedium", byPriority.getOrDefault("medium", 0L));
        stat.put("priorityLow", byPriority.getOrDefault("low", 0L));
        stat.put("priorityUnset", byPriority.getOrDefault("null", 0L));

        Map<String, Long> byAction = groupCount(tab, userId, tenantId, taskName, instanceIds,
                priority, startDate, endDate, "action");
        stat.put("actionApprove", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_APPROVE), 0L));
        stat.put("actionReject", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_REJECT), 0L));
        stat.put("actionTransfer", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_TRANSFER), 0L));
        stat.put("actionSubmit", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_SUBMIT), 0L));
        stat.put("actionWithdraw", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_WITHDRAW), 0L));
        stat.put("actionCancel", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_CANCEL), 0L));
        stat.put("actionIntervene", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_INTERVENE), 0L));
        stat.put("actionReturn", byAction.getOrDefault(String.valueOf(WorkflowConverter.ACTION_RETURN), 0L));
        stat.put("actionUnset", byAction.getOrDefault("null", 0L));

        // 超时：截止时间不落库，= create_time + 节点 time_limit（小时）；此处用子查询真聚合
        stat.put("overdue", countTasks(tab, userId, tenantId, taskName, instanceIds, priority,
                startDate, endDate, w -> w.apply(OVERDUE_TASK_SQL)));
        // 今日新增：create_time >= 今日 00:00（服务端时间）
        stat.put("today", countTasks(tab, userId, tenantId, taskName, instanceIds, priority,
                startDate, endDate, w -> w.ge("create_time", LocalDate.now().atStartOfDay())));
        return stat;
    }

    /** 统计卡字段名（与前端约定；顺序即响应字段顺序） */
    private static final List<String> TASK_STAT_KEYS = List.of(
            "total", "pending", "done", "transferred",
            "priorityHigh", "priorityMedium", "priorityLow", "priorityUnset",
            "overdue", "today",
            "actionApprove", "actionReject", "actionReturn", "actionTransfer",
            "actionSubmit", "actionWithdraw", "actionCancel", "actionIntervene", "actionUnset");

    /**
     * 超时判定子查询：节点的 time_limit（小时）存在且 create_time + time_limit &lt; now()。
     *
     * <p>⚠️ 本串经 {@code wrapper.apply(...)} 内嵌，插件对 apply/inSql 内嵌 SQL **不解析**
     * （本仓已知陷阱）—— 这里刚好不需要它解析：外层主表 {@code workflow_task} 的租户条件
     * 由 {@link #taskWrapper} 显式写 + 插件对主表自动注入，子查询里的
     * {@code workflow_node} 属「保留忽略」的共享定义表，本就不该带租户条件。</p>
     */
    private static final String OVERDUE_TASK_SQL =
            "EXISTS (SELECT 1 FROM workflow_node n WHERE n.id = workflow_task.node_id "
            + "AND n.deleted = 0 AND n.time_limit IS NOT NULL "
            + "AND workflow_task.create_time + (n.time_limit * INTERVAL '1 hour') < now())";

    /**
     * 任务查询公共条件（待办/已办口径 + 租户 + 名称 + 优先级 + 创建时间区间）
     *
     * <p>说明：{@code workflow_task} 已**移出**租户插件忽略清单（审计 B1 / D-2），wrapper 查询由插件
     * 按会话租户自动注入；此处再显式写一遍，口径与理由同
     * {@link #instanceWrapper}（超管可切换租户 + 冗余防线）。</p>
     *
     * @param instanceIds 流程名称过滤反查出的实例ID集合；null = 不过滤；空集合由调用方短路
     * @param extra       额外条件（统计按状态/动作/优先级分组时逐项追加）
     */
    private QueryWrapper<WorkflowTaskEntity> taskWrapper(String tab, Long userId, Long tenantId,
                                                         String taskName, List<Long> instanceIds,
                                                         String priority, String startDate, String endDate,
                                                         Consumer<QueryWrapper<WorkflowTaskEntity>> extra) {
        // 用 QueryWrapper（字符串列名）而非 LambdaQueryWrapper：统计侧需要 select(...) + groupBy(...) 做分组计数，
        // 本仓既有分组计数也一律用 QueryWrapper（见 SaleReturnServiceImpl / ProductServiceImpl）。
        QueryWrapper<WorkflowTaskEntity> wrapper = new QueryWrapper<>();
        wrapper.eq("assignee_id", userId);
        wrapper.eq("task_type", WorkflowConverter.TASK_TYPE_APPROVAL);
        if ("done".equals(tab)) {
            // 已办 = 已处理 ∪ 已转交
            wrapper.in("status", WorkflowConverter.TASK_STATUS_DONE, WorkflowConverter.TASK_STATUS_TRANSFERRED);
        } else {
            wrapper.eq("status", WorkflowConverter.TASK_STATUS_PENDING);
        }
        Long scopedTenantId = resolveSessionTenant(tenantId);
        if (scopedTenantId != null) {
            wrapper.eq("tenant_id", scopedTenantId);
        }
        if (taskName != null && !taskName.isBlank()) {
            wrapper.like("node_name", taskName);
        }
        if (instanceIds != null) {
            wrapper.in("instance_id", instanceIds);
        }
        if (priority != null && !priority.isBlank()) {
            wrapper.eq("priority", priority.trim());
        }
        // 创建时间闭区间：YYYY-MM-DD 解析失败即忽略该边界（与流程实例页口径一致）
        LocalDateTime from = parseDayStart(startDate);
        if (from != null) {
            wrapper.ge("create_time", from);
        }
        LocalDateTime to = parseDayStart(endDate);
        if (to != null) {
            wrapper.lt("create_time", to.plusDays(1));
        }
        if (extra != null) {
            extra.accept(wrapper);
        }
        return wrapper;
    }

    private long countTasks(String tab, Long userId, Long tenantId, String taskName, List<Long> instanceIds,
                            String priority, String startDate, String endDate,
                            Consumer<QueryWrapper<WorkflowTaskEntity>> extra) {
        Long count = taskMapper.selectCount(
                taskWrapper(tab, userId, tenantId, taskName, instanceIds, priority, startDate, endDate, extra));
        return count != null ? count : 0L;
    }

    /**
     * 单列 GROUP BY 计数（服务端真聚合）。
     * 键统一转成字符串：PG 下 int 列返回 Integer、bigint 返回 Long，且 NULL 分组无法直接查表，故用 "null" 表示空值组。
     */
    private Map<String, Long> groupCount(String tab, Long userId, Long tenantId, String taskName,
                                         List<Long> instanceIds, String priority, String startDate, String endDate,
                                         String column) {
        QueryWrapper<WorkflowTaskEntity> wrapper =
                taskWrapper(tab, userId, tenantId, taskName, instanceIds, priority, startDate, endDate, null);
        wrapper.select(column, "count(*) AS cnt").groupBy(column);
        Map<String, Long> result = new HashMap<>();
        for (Map<String, Object> row : taskMapper.selectMaps(wrapper)) {
            Object key = row.get(column);
            result.put(key != null ? String.valueOf(key) : "null", toLong(row.get("cnt")));
        }
        return result;
    }

    /**
     * 流程名称 → 实例ID集合（供任务列表按流程名过滤）
     *
     * @return null = 未指定流程名（不过滤）；空列表 = 指定了但无匹配（调用方必须短路返回空结果）
     */
    private List<Long> resolveInstanceIdsByProcessName(String processName) {
        List<Long> defIds = resolveDefinitionIdsByName(processName);
        if (defIds == null) {
            return null;
        }
        if (defIds.isEmpty()) {
            return List.of();
        }
        return instanceMapper.selectList(new LambdaQueryWrapper<WorkflowInstanceEntity>()
                        .in(WorkflowInstanceEntity::getDefinitionId, defIds))
                .stream().map(WorkflowInstanceEntity::getId).toList();
    }

    // ==================== 流程监控 ====================

    @Override
    public Map<String, Object> getInstanceDiagram(String instanceId) {
        WorkflowInstance instance = getWorkflowInstance(instanceId);
        if (instance == null) {
            Map<String, Object> empty = new HashMap<>();
            empty.put("svg", "");
            empty.put("imageUrl", "");
            return empty;
        }

        WorkflowDefinition definition = getWorkflowDefinition(instance.getDefinitionId());
        if (definition == null) {
            Map<String, Object> empty = new HashMap<>();
            empty.put("svg", "");
            empty.put("imageUrl", "");
            return empty;
        }

        // 生成简单 SVG 流程图
        StringBuilder svg = new StringBuilder();
        svg.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 400 ")
                .append(definition.getNodes().size() * 80 + 40).append("\">");
        svg.append("<rect width=\"100%\" height=\"100%\" fill=\"#fafafa\"/>");
        svg.append("<text x=\"200\" y=\"24\" text-anchor=\"middle\" font-size=\"14\" font-weight=\"bold\">")
                .append(escapeXml(definition.getName())).append("</text>");

        int y = 50;
        for (WorkflowNode node : definition.getNodes()) {
            boolean isCurrent = node.getNodeId().equals(instance.getCurrentNodeId());
            String fillColor = isCurrent ? "#1890ff" : "#ffffff";
            String strokeColor = isCurrent ? "#1890ff" : "#d9d9d9";
            String textColor = isCurrent ? "#ffffff" : "#333333";

            if ("start".equals(node.getNodeType()) || "end".equals(node.getNodeType())) {
                // 椭圆形
                svg.append("<ellipse cx=\"200\" cy=\"").append(y + 20)
                        .append("\" rx=\"60\" ry=\"20\" fill=\"").append(fillColor)
                        .append("\" stroke=\"").append(strokeColor).append("\" stroke-width=\"2\"/>");
            } else {
                // 矩形
                svg.append("<rect x=\"120\" y=\"").append(y)
                        .append("\" width=\"160\" height=\"40\" rx=\"4\" fill=\"").append(fillColor)
                        .append("\" stroke=\"").append(strokeColor).append("\" stroke-width=\"2\"/>");
            }
            svg.append("<text x=\"200\" y=\"").append(y + (isCurrent ? 26 : 24))
                    .append("\" text-anchor=\"middle\" font-size=\"12\" fill=\"").append(textColor).append("\">")
                    .append(escapeXml(node.getNodeName())).append("</text>");

            y += 80;

            // 箭头
            if (node.getNextNodeId() != null && !node.getNextNodeId().isEmpty()) {
                int arrowY = y - 60;
                svg.append("<line x1=\"200\" y1=\"").append(arrowY)
                        .append("\" x2=\"200\" y2=\"").append(arrowY + 20)
                        .append("\" stroke=\"#999\" stroke-width=\"1.5\" marker-end=\"url(#arrow)\"/>");
            }
        }

        svg.append("<defs><marker id=\"arrow\" viewBox=\"0 0 10 10\" refX=\"10\" refY=\"5\"")
                .append(" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\">")
                .append("<path d=\"M 0 0 L 10 5 L 0 10 z\" fill=\"#999\"/></marker></defs>");
        svg.append("</svg>");

        Map<String, Object> result = new HashMap<>();
        result.put("svg", svg.toString());
        result.put("imageUrl", "");
        return result;
    }

    @Override
    public boolean interveneInstance(String instanceId, String action, Long userId, String reason) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null) {
            log.warn("[workflow] 干预失败，实例不存在: {}", instanceId);
            return false;
        }

        log.info("[workflow] 流程干预: instanceId={}, action={}, userId={}", instanceId, action, userId);

        String targetStatus = switch (action) {
            case "terminate" -> "terminated";
            case "suspend" -> "suspended";
            case "resume" -> "approving";
            default -> null;
        };
        if (targetStatus == null) {
            log.warn("[workflow] 未知干预动作: {}", action);
            return false;
        }
        // 干预是强审计动作：理由不允许为空。HTTP 入口已在 WorkflowController 硬校验
        // （空白 → 400「请填写干预理由」）；此处保留兜底文案，覆盖非 HTTP 调用方。
        // 审计文案落 workflow_task.comment
        String auditComment = "流程干预[" + action + "]: "
                + (reason != null && !reason.isBlank() ? reason.trim() : "未填写理由");
        if (!transitionTo(entity, targetStatus, userId, auditComment)) {
            return false;
        }
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        if ("terminate".equals(action)) {
            closePendingTasks(entity.getId(), "流程已终止");
            // 第三期：实例终止视同驳回回写单据——发布终态事件（result=terminated），
            // dispatcher 将其映射为 onRejected（comment 前缀"流程终止"），单据回退草稿可重新提交
            publishApprovalCompleted(entity, "terminated", userId, null);
        }

        // 记录干预操作（理由落 workflow_task.comment，详情抽屉时间线可见）
        insertRecordTask(entity, entity.getCurrentNodeId(), entity.getCurrentNodeName(),
                userId, resolveUserName(userId), WorkflowConverter.ACTION_INTERVENE, auditComment);

        log.info("[workflow] 流程干预成功: instanceId={}, action={}", instanceId, action);
        return true;
    }

    // ==================== 任务级操作（Step 2） ====================

    @Override
    public Map<String, Object> getInstanceDetail(String instanceId) {
        WorkflowInstanceEntity entity = instanceMapper.selectById(parseLongOrNull(instanceId));
        if (entity == null) {
            return null;
        }
        Map<String, Object> detail = new HashMap<>();
        String canonicalStatus = WorkflowConverter.instanceStatusToString(entity.getStatus());
        detail.put("instanceId", String.valueOf(entity.getId()));
        detail.put("definitionId", String.valueOf(entity.getDefinitionId()));
        detail.put("processName", resolveDefinitionName(entity.getDefinitionId()));
        detail.put("status", WorkflowConverter.toMonitorStatus(canonicalStatus));
        detail.put("canonicalStatus", canonicalStatus);
        detail.put("initiator", entity.getApplicantName() != null
                ? entity.getApplicantName() : String.valueOf(entity.getApplicantId()));
        detail.put("applicantId", entity.getApplicantId());
        detail.put("startTime", formatTime(entity.getCreateTime()));
        detail.put("endTime", formatTime(entity.getFinishTime()));
        detail.put("currentNode", entity.getCurrentNodeName());
        detail.put("businessType", entity.getBusinessType());
        detail.put("businessData", entity.getFormData());
        detail.put("result", entity.getResult());

        List<Map<String, Object>> records = new ArrayList<>();
        for (ApprovalRecord record : getApprovalRecords(instanceId)) {
            Map<String, Object> item = new HashMap<>();
            item.put("nodeName", record.getNodeName());
            item.put("approverName", record.getApproverName());
            item.put("action", record.getAction());
            item.put("comment", record.getComment());
            item.put("time", formatTime(record.getApproveTime()));
            records.add(item);
        }
        detail.put("records", records);
        return detail;
    }

    @Override
    public Map<String, Object> getTaskDetail(String taskId) {
        WorkflowTaskEntity task = taskMapper.selectById(parseLongOrNull(taskId));
        if (task == null) {
            return null;
        }
        WorkflowInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());

        Map<String, Object> detail = new HashMap<>();
        detail.put("taskId", String.valueOf(task.getId()));
        detail.put("taskName", task.getNodeName());
        detail.put("instanceId", String.valueOf(task.getInstanceId()));
        detail.put("processName", instance != null ? resolveDefinitionName(instance.getDefinitionId()) : null);
        // 优先级：如实回传 workflow_task.priority（可空列，V11.405.0 新增）。
        // 本系统暂无优先级写入来源 → 通常为 null，前端显示「-」；不再硬编码成 "medium" 造假。
        detail.put("priority", task.getPriority());
        detail.put("assignee", task.getAssigneeName() != null
                ? task.getAssigneeName()
                : (task.getAssigneeId() != null ? "用户" + task.getAssigneeId() : "未指定"));
        detail.put("currentNode", instance != null ? instance.getCurrentNodeName() : task.getNodeName());
        detail.put("createTime", formatTime(task.getCreateTime()));
        detail.put("dueTime", formatTime(computeDueTime(task)));
        detail.put("status", task.getStatus());
        detail.put("action", WorkflowConverter.taskActionToString(task.getAction()));
        detail.put("comment", task.getComment());
        // 处理时间：workflow_task.handle_time 已有列，此前任务接口未出参（已办台账看不到「我什么时候办的」）
        detail.put("handleTime", formatTime(task.getHandleTime()));
        if (instance != null) {
            WorkflowDefinitionEntity def = definitionMapper.selectById(instance.getDefinitionId());
            detail.put("description", def != null ? def.getDescription() : null);
            detail.put("businessType", instance.getBusinessType());
            detail.put("businessData", instance.getFormData());
        }
        return detail;
    }

    @Override
    public boolean approveTask(String taskId, Long userId, String action, String comment, String returnNode) {
        WorkflowTaskEntity task = taskMapper.selectById(parseLongOrNull(taskId));
        if (task == null || !Objects.equals(task.getStatus(), WorkflowConverter.TASK_STATUS_PENDING)) {
            log.warn("任务审批失败，任务不存在或已处理: taskId={}", taskId);
            return false;
        }
        Long operator = userId != null ? userId : task.getAssigneeId();
        String instanceId = String.valueOf(task.getInstanceId());
        return switch (action != null ? action : "") {
            case "approve" -> approve(instanceId, operator, comment);
            case "reject" -> reject(instanceId, operator, comment);
            // 退回：真实的节点回退（回退至发起人 / 上一节点并重建待办），不再是「reject + 备注」
            case "return" -> returnTask(taskId, userId, returnNode, comment);
            default -> {
                log.warn("任务审批失败，未知动作: action={}", action);
                yield false;
            }
        };
    }

    /**
     * 按任务退回（真实节点回退）
     *
     * 与「驳回」的区别：驳回把实例置为终态 rejected（流程结束）；退回把实例**留在审批中**，
     * 只把 current_node 指回目标节点并重建待办，让目标处理人（发起人或上一节点审批人）重新处理。
     * 若无法定位回退目标（例如当前已在首个节点却要求「退回上一节点」），退化为「驳回」并把原因
     * 写进意见——保证「界面提示」与「实际结果」一致，绝不悄悄终止流程。
     */
    @Override
    public boolean returnTask(String taskId, Long userId, String returnNode, String comment) {
        WorkflowTaskEntity task = taskMapper.selectById(parseLongOrNull(taskId));
        if (task == null || !Objects.equals(task.getStatus(), WorkflowConverter.TASK_STATUS_PENDING)) {
            log.warn("任务退回失败，任务不存在或已处理: taskId={}", taskId);
            return false;
        }
        WorkflowInstanceEntity entity = instanceMapper.selectById(task.getInstanceId());
        if (entity == null || !Objects.equals(entity.getStatus(), WorkflowConverter.INST_APPROVING)) {
            log.warn("任务退回失败，流程实例不存在或不在审批中: taskId={}, instanceId={}", taskId, task.getInstanceId());
            return false;
        }

        boolean toApplicant = !"previous".equals(returnNode);
        String targetLabel = toApplicant ? "发起人" : "上一节点";
        String note = "[退回至" + targetLabel + "] " + (comment != null ? comment : "");

        WorkflowDefinition definition = getWorkflowDefinition(String.valueOf(entity.getDefinitionId()));
        if (definition == null) {
            log.warn("流程定义缺失，无法退回: definitionId={}", entity.getDefinitionId());
            return false;
        }
        // 当前节点编码：优先取任务行所属节点（同实例会签时更准确），退化取实例当前节点
        String currentCode = resolveNodeCode(task.getNodeId());
        if (currentCode == null) {
            currentCode = resolveNodeCode(entity.getCurrentNodeId());
        }
        WorkflowNode targetNode = toApplicant
                ? findStartNode(definition)
                : findPreviousApprovalNode(definition, currentCode);
        if (targetNode == null) {
            Long operator = userId != null ? userId : task.getAssigneeId();
            log.warn("退回目标节点不存在，退化为驳回: taskId={}, returnNode={}, currentCode={}",
                    taskId, returnNode, currentCode);
            return reject(String.valueOf(entity.getId()), operator, note + "（无可回退节点，已驳回）");
        }

        // 1) 结束当前待办：动作记为「退回」，已办台账能如实回看这一步是「退回」而不是「驳回」
        task.setStatus(WorkflowConverter.TASK_STATUS_DONE);
        task.setAction(WorkflowConverter.ACTION_RETURN);
        task.setComment(note);
        task.setHandleTime(LocalDateTime.now());
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.updateById(task);

        // 2) 实例回到目标节点，**保持审批中**（不置终态、不发审批完成回调）
        WorkflowNodeEntity targetRow = findNodeRow(entity.getDefinitionId(), targetNode.getNodeId());
        entity.setCurrentNodeId(targetRow != null ? targetRow.getId() : null);
        entity.setCurrentNodeName(targetNode.getNodeName());
        entity.setUpdateTime(LocalDateTime.now());
        instanceMapper.updateById(entity);

        // 3) 为目标节点重建待办
        rebuildPendingTask(entity, targetNode, targetRow);

        log.info("任务退回: taskId={}, instanceId={}, returnNode={}, targetNode={}",
                taskId, entity.getId(), returnNode, targetNode.getNodeId());
        return true;
    }

    /** 流程定义中的开始节点（无 nodeType=start 的历史定义退化取首个节点） */
    private WorkflowNode findStartNode(WorkflowDefinition definition) {
        List<WorkflowNode> nodes = definition != null ? definition.getNodes() : null;
        if (nodes == null || nodes.isEmpty()) {
            return null;
        }
        for (WorkflowNode node : nodes) {
            if ("start".equals(node.getNodeType())) {
                return node;
            }
        }
        return nodes.get(0);
    }

    /**
     * 「上一节点」= 节点序列中当前节点之前最近的、可承载待办的节点（跳过结束 / 条件 / 抄送节点）。
     * 历史定义里 nodeType 为空的节点按审批节点处理（与 WorkflowConverter.nodeTypeToInt 的默认值一致）。
     */
    private WorkflowNode findPreviousApprovalNode(WorkflowDefinition definition, String currentCode) {
        List<WorkflowNode> nodes = definition != null ? definition.getNodes() : null;
        if (nodes == null || nodes.isEmpty() || currentCode == null) {
            return null;
        }
        int idx = -1;
        for (int i = 0; i < nodes.size(); i++) {
            if (currentCode.equals(nodes.get(i).getNodeId())) {
                idx = i;
                break;
            }
        }
        if (idx <= 0) {
            return null;
        }
        for (int i = idx - 1; i >= 0; i--) {
            String type = nodes.get(i).getNodeType();
            if (type == null || "start".equals(type) || "approval".equals(type)) {
                return nodes.get(i);
            }
        }
        return null;
    }

    /**
     * 退回后为目标节点重建待办。
     * 开始节点在流程定义里**没有审批人配置**，不能走 resolveAssignees（否则会落一条 assignee_id 为空的
     * 占位任务，发起人自己都看不到）→ 显式指派给流程发起人（「退回重提」语义）。
     */
    private void rebuildPendingTask(WorkflowInstanceEntity instance, WorkflowNode node, WorkflowNodeEntity nodeRow) {
        if ("start".equals(node.getNodeType())) {
            if (instance.getApplicantId() != null) {
                createPendingTaskForUser(instance, nodeRow, instance.getApplicantId(), node.getNodeName());
            } else {
                log.warn("退回至发起人但实例无申请人ID，未重建待办: instanceId={}", instance.getId());
            }
            return;
        }
        createPendingTasks(instance, node);
    }

    /** 为指定用户创建节点待办（退回至发起人专用） */
    private void createPendingTaskForUser(WorkflowInstanceEntity instance, WorkflowNodeEntity nodeRow,
                                          Long userId, String nodeName) {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setInstanceId(instance.getId());
        task.setNodeId(nodeRow != null ? nodeRow.getId() : null);
        task.setNodeName(nodeName);
        task.setTaskType(WorkflowConverter.TASK_TYPE_APPROVAL);
        task.setAssigneeId(userId);
        task.setAssigneeName(resolveUserName(userId));
        task.setStatus(WorkflowConverter.TASK_STATUS_PENDING);
        task.setTenantId(instance.getTenantId());
        taskMapper.insert(task);
    }

    @Override
    public boolean transferTask(String taskId, Long userId, Long targetUserId, String comment) {
        WorkflowTaskEntity task = taskMapper.selectById(parseLongOrNull(taskId));
        if (task == null || !Objects.equals(task.getStatus(), WorkflowConverter.TASK_STATUS_PENDING)) {
            log.warn("任务转交失败，任务不存在或已处理: taskId={}", taskId);
            return false;
        }
        Long fromUser = task.getAssigneeId() != null ? task.getAssigneeId() : userId;
        return transfer(String.valueOf(task.getInstanceId()), fromUser, targetUserId, comment);
    }

    // ==================== 流程分析（Step 2） ====================

    @Override
    public Map<String, Object> getAnalysisSummary(String processName, Long tenantId) {
        // 空白串一律归一为 null（「全部流程」），避免 SQL 里出现 process_name = '' 的假筛选
        String nodeProcessFilter = (processName != null && !processName.isBlank()) ? processName : null;
        // 分析页 4 条手写 SQL 逐条 @InterceptorIgnore，租户条件必须显式传下去（口径见 resolveSessionTenant）
        Long scopedTenantId = resolveSessionTenant(tenantId);

        Map<String, Object> stats = instanceMapper.selectOverallStats(scopedTenantId);
        Long todoTasks = taskMapper.selectCount(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL));

        Map<String, Object> statistics = new HashMap<>();
        statistics.put("totalInstances", toLong(stats.get("total_instances")));
        statistics.put("runningInstances", toLong(stats.get("running_instances")));
        statistics.put("todoTasks", todoTasks != null ? todoTasks : 0L);
        statistics.put("avgDuration", round1(toDouble(stats.get("avg_duration_days"))));

        // 按流程分组的耗时
        List<Map<String, Object>> processDuration = new ArrayList<>();
        for (Map<String, Object> row : instanceMapper.selectProcessDurations(scopedTenantId)) {
            Map<String, Object> item = new HashMap<>();
            item.put("processName", row.get("process_name"));
            item.put("instanceCount", toLong(row.get("instance_count")));
            item.put("avgDuration", formatDays(toDouble(row.get("avg_days"))));
            item.put("maxDuration", formatDays(toDouble(row.get("max_days"))));
            item.put("minDuration", formatDays(toDouble(row.get("min_days"))));
            processDuration.add(item);
        }

        // 按节点分组的耗时与超时（processName 非空时按流程过滤，供前端「节点耗时分析」下拉使用）
        List<Map<String, Object>> nodeDuration = new ArrayList<>();
        for (Map<String, Object> row : taskMapper.selectNodeDurations(nodeProcessFilter, scopedTenantId)) {
            Map<String, Object> item = new HashMap<>();
            long taskCount = toLong(row.get("task_count"));
            long overdueCount = toLong(row.get("overdue_count"));
            item.put("nodeName", row.get("node_name"));
            item.put("taskCount", taskCount);
            item.put("avgDuration", round1(toDouble(row.get("avg_hours"))) + "h");
            item.put("overdueCount", overdueCount);
            item.put("overdueRate", taskCount > 0 ? round1(overdueCount * 100.0 / taskCount) + "%" : "0%");
            nodeDuration.add(item);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("data", statistics);
        result.put("statistics", statistics);
        result.put("processDuration", processDuration);
        result.put("nodeDuration", nodeDuration);
        result.put("refreshedAt", formatTime(LocalDateTime.now()));
        return result;
    }

    @Override
    public Map<String, Object> getAnalysisReport(String startDate, String endDate, Long tenantId) {
        LocalDate end = parseDateOrDefault(endDate, LocalDate.now());
        LocalDate start = parseDateOrDefault(startDate, end.minusDays(6));
        // 手写 SQL 的租户条件需显式传参（@InterceptorIgnore 已关闭插件注入）
        Long scopedTenantId = resolveSessionTenant(tenantId);

        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> row : taskMapper.selectDailyTaskStats(start.toString(), end.toString(), scopedTenantId)) {
            long total = toLong(row.get("total_tasks"));
            long completed = toLong(row.get("completed_tasks"));
            int completionRate = total > 0 ? (int) Math.round(completed * 100.0 / total) : 0;
            Map<String, Object> item = new HashMap<>();
            item.put("date", row.get("day"));
            item.put("totalTasks", total);
            item.put("completedTasks", completed);
            item.put("completionRate", completionRate);
            item.put("avgDuration", formatDays(toDouble(row.get("avg_days"))));
            item.put("overdueTasks", toLong(row.get("overdue_tasks")));
            item.put("efficiency", round1(completionRate / 20.0));
            records.add(item);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("data", Map.of("records", records));
        result.put("records", records);
        result.put("startDate", start.toString());
        result.put("endDate", end.toString());
        return result;
    }

    // ==================== 私有方法 ====================

    /**
     * 按 definitionId 查找定义实体：数值按主键，非数值按 process_code（兼容内置流程编码）
     *
     * 读口径与列表一致（全局默认 + 租户自定义）：定义详情/节点解析必须能读到
     * tenant_id = 0 的内置流程，否则「按编码发起流程 / 查看内置流程设计」全部失败，
     * 故此处**不加**租户条件（写路径不经过本方法做归属判定）。
     */
    private WorkflowDefinitionEntity findDefinitionEntity(String definitionId) {
        if (definitionId == null || definitionId.isBlank()) {
            return null;
        }
        Long id = parseLongOrNull(definitionId);
        if (id != null) {
            return definitionMapper.selectById(id);
        }
        return definitionMapper.selectOne(new LambdaQueryWrapper<WorkflowDefinitionEntity>()
                .eq(WorkflowDefinitionEntity::getProcessCode, definitionId)
                .orderByDesc(WorkflowDefinitionEntity::getId)
                .last("LIMIT 1"));
    }

    /**
     * 节点明细镜像：逻辑删除旧节点后按当前定义重写（定义更新场景）
     */
    private void mirrorNodes(Long definitionId, List<WorkflowNode> nodes, Long tenantId) {
        nodeMapper.delete(new LambdaQueryWrapper<WorkflowNodeEntity>()
                .eq(WorkflowNodeEntity::getDefinitionId, definitionId));
        if (nodes == null) {
            return;
        }
        int order = 0;
        for (WorkflowNode node : nodes) {
            nodeMapper.insert(WorkflowConverter.nodeToEntity(definitionId, node, order++, tenantId));
        }
    }

    private WorkflowNodeEntity findNodeRow(Long definitionId, String nodeCode) {
        if (definitionId == null || nodeCode == null) {
            return null;
        }
        return nodeMapper.selectOne(new LambdaQueryWrapper<WorkflowNodeEntity>()
                .eq(WorkflowNodeEntity::getDefinitionId, definitionId)
                .eq(WorkflowNodeEntity::getNodeCode, nodeCode)
                .orderByAsc(WorkflowNodeEntity::getNodeOrder)
                .last("LIMIT 1"));
    }

    /**
     * 节点行ID → 模型层节点编码（含已逻辑删除的旧版本节点）
     */
    private String resolveNodeCode(Long nodeRowId) {
        if (nodeRowId == null) {
            return null;
        }
        WorkflowNodeEntity row = nodeMapper.selectByIdIncludeDeleted(nodeRowId);
        return row != null ? row.getNodeCode() : null;
    }

    private String resolveDefinitionName(Long definitionId) {
        if (definitionId == null) {
            return null;
        }
        WorkflowDefinitionEntity def = definitionMapper.selectById(definitionId);
        return def != null ? def.getProcessName() : null;
    }

    private WorkflowInstance toInstanceModel(WorkflowInstanceEntity entity) {
        return WorkflowConverter.toModel(entity, resolveDefinitionName(entity.getDefinitionId()),
                this::resolveNodeCode);
    }

    private List<WorkflowInstance> loadInstancesPreserveOrder(List<Long> instanceIds) {
        List<WorkflowInstance> result = new ArrayList<>();
        for (Long id : instanceIds) {
            WorkflowInstanceEntity entity = instanceMapper.selectById(id);
            if (entity != null) {
                result.add(toInstanceModel(entity));
            }
        }
        return result;
    }

    /**
     * 发布审批终态事件：由 ApprovalCallbackDispatcher 在事务提交后（无事务时经
     * fallbackExecution 立即）异步分发给各业务模块的 ApprovalCallback 实现回写单据。
     * 发布失败仅记日志，不影响引擎审批结果（终态已落库）。
     */
    private void publishApprovalCompleted(WorkflowInstanceEntity entity, String result, Long operatorId, String comment) {
        try {
            eventPublisher.publishEvent(new ApprovalCompletedEvent(
                    String.valueOf(entity.getId()), entity.getBusinessType(), entity.getBusinessId(),
                    result, operatorId, resolveUserName(operatorId), comment, entity.getTenantId()));
        } catch (Exception e) {
            log.error("发布审批终态事件失败: instanceId={}, result={}, error={}",
                    entity.getId(), result, e.getMessage(), e);
        }
    }

    /**
     * 经 StateTransitionManager 校验并执行实例状态流转
     */
    private boolean transitionTo(WorkflowInstanceEntity entity, String targetStatus, Long operatorId, String reason) {
        cn.aiedge.workflow.model.WorkflowInstance model = new cn.aiedge.workflow.model.WorkflowInstance();
        model.setInstanceId(String.valueOf(entity.getId()));
        model.setStatus(WorkflowConverter.instanceStatusToString(entity.getStatus()));
        StateTransitionManager.TransitionResult result =
                stateTransitionManager.transition(model, targetStatus, operatorId, reason);
        if (!result.isSuccess()) {
            return false;
        }
        entity.setStatus(WorkflowConverter.instanceStatusToInt(targetStatus));
        if (model.getCompleteTime() != null) {
            entity.setFinishTime(model.getCompleteTime());
        }
        return true;
    }

    private WorkflowTaskEntity findPendingTask(Long instanceId, Long assigneeId) {
        LambdaQueryWrapper<WorkflowTaskEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WorkflowTaskEntity::getInstanceId, instanceId)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL);
        if (assigneeId != null) {
            wrapper.eq(WorkflowTaskEntity::getAssigneeId, assigneeId);
        }
        wrapper.orderByDesc(WorkflowTaskEntity::getId).last("LIMIT 1");
        return taskMapper.selectOne(wrapper);
    }

    /**
     * 完成用户在当前实例上的待办任务
     *
     * @return 被处理的任务行（未找到则为 null）—— approveMode 节点级判定需要它定位节点
     */
    private WorkflowTaskEntity completeUserTask(WorkflowInstanceEntity instance, Long userId,
                                                int actionCode, String comment) {
        WorkflowTaskEntity task = findPendingTask(instance.getId(), userId);
        if (task == null) {
            log.warn("未找到用户待办任务: instanceId={}, userId={}", instance.getId(), userId);
            return null;
        }
        task.setStatus(WorkflowConverter.TASK_STATUS_DONE);
        task.setAction(actionCode);
        task.setComment(comment);
        task.setHandleTime(LocalDateTime.now());
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.updateById(task);
        return task;
    }

    // ==================== approveMode（或签/会签）节点级判定 ====================

    /**
     * 审批方式归一化。
     *
     * <p>本仓同时存在三套词汇，必须一起认（任一漏认都会让 UI 上的配置"配了不生效"）：</p>
     * <ol>
     *   <li>流程设计器 UI（pc-admin 的 {@code APPROVE_MODE_MAP}）：{@code single}/{@code or}/{@code and}；</li>
     *   <li>模型 Schema 注释与 {@link cn.aiedge.workflow.WorkflowSeedRunner}：{@code any}/{@code all}/{@code sequence}；</li>
     *   <li>存量 {@code workflow_node.branch_nodes}：{@code any} 或 null（实测）。</li>
     * </ol>
     *
     * @return {@code "any"} = 或签，{@code "all"} = 会签；{@code null} = 保持既有行为
     *         （single / sequence / 空 / 未知值）。其中 sequence（顺序审批）本批**未接线** ——
     *         现存数据无该取值，不为不存在的语义臆造实现。
     */
    private static String normalizeApproveMode(String approveMode) {
        if (approveMode == null || approveMode.isBlank()) {
            return null;
        }
        return switch (approveMode.trim().toLowerCase()) {
            case "any", "or", "or-sign", "orsign", "or_sign" -> "any";
            case "all", "and", "countersign" -> "all";
            default -> null;
        };
    }

    /**
     * 取某个待办任务所属节点的审批方式（节点行ID → 节点编码 → 定义内节点）。
     * 任务/定义为空返回 null（调用方按"保持既有行为"处理）。
     */
    private String resolveTaskApproveMode(WorkflowDefinition definition, WorkflowTaskEntity task) {
        if (task == null || task.getNodeId() == null || definition == null) {
            return null;
        }
        WorkflowNode node = findNode(definition, resolveNodeCode(task.getNodeId()));
        return node != null ? node.getApproveMode() : null;
    }

    /**
     * approveMode 的节点级判定 —— 只在既有「任务完成 → 流转」入口上加分支，不重写状态机。
     *
     * <ul>
     *   <li><b>或签（any/or）</b>：本节点任一审批人通过即视为节点通过，同节点其余待办自动作废
     *       （用表内已有枚举值，见 {@link #closePeerPendingTasks}）。</li>
     *   <li><b>会签（all/and）</b>：同节点全部待办处理完才算通过；仍有 pending 即返回 false，
     *       本次不流转，等其余审批人再走同一入口。任一审批人拒绝仍走 {@link #reject}，
     *       节点/实例直接驳回。</li>
     * </ul>
     *
     * <p><b>边界</b>：节点配置只有 approveMode，<b>没有</b>通过比例/人数阈值字段
     * （{@link WorkflowNode} 无此类字段），故会签按「全员通过」最简语义实现，不新增字段。</p>
     *
     * @param currentTask 本次刚处理完的任务（已置为已处理）；为 null 时不做判定（保持既有行为）
     * @return true = 节点通过，可继续流转；false = 等待其余审批人
     */
    private boolean nodePassedAfterApprove(WorkflowInstanceEntity instance, WorkflowDefinition definition,
                                           WorkflowTaskEntity currentTask) {
        if (currentTask == null || currentTask.getNodeId() == null) {
            return true;
        }
        String mode = normalizeApproveMode(resolveTaskApproveMode(definition, currentTask));
        if (mode == null) {
            return true;
        }
        Long nodeRowId = currentTask.getNodeId();
        if ("any".equals(mode)) {
            closePeerPendingTasks(instance.getId(), nodeRowId, currentTask.getId(),
                    "或签：节点已由他人通过，本待办自动作废");
            return true;
        }
        // 会签：本次任务已置为已处理，若同节点仍有待办则节点未通过
        Long remaining = taskMapper.selectCount(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, instance.getId())
                .eq(WorkflowTaskEntity::getNodeId, nodeRowId)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING));
        return remaining == null || remaining == 0;
    }

    /**
     * 或签通过后作废同节点其余待办。
     *
     * <p>状态沿用表内**已有**枚举值：{@code status=1}（已处理）+ {@code action=6}（取消）+
     * comment 写明原因。{@code workflow_task.status} 只有 0/1/2（待处理/已处理/已转交），
     * 表里没有「已跳过」枚举，故不新造值。</p>
     */
    private void closePeerPendingTasks(Long instanceId, Long nodeRowId, Long excludeTaskId, String note) {
        List<WorkflowTaskEntity> peers = taskMapper.selectList(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, instanceId)
                .eq(WorkflowTaskEntity::getNodeId, nodeRowId)
                .eq(WorkflowTaskEntity::getTaskType, WorkflowConverter.TASK_TYPE_APPROVAL)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING)
                .ne(excludeTaskId != null, WorkflowTaskEntity::getId, excludeTaskId));
        for (WorkflowTaskEntity peer : peers) {
            peer.setStatus(WorkflowConverter.TASK_STATUS_DONE);
            peer.setAction(WorkflowConverter.ACTION_CANCEL);
            peer.setComment(note);
            peer.setHandleTime(LocalDateTime.now());
            peer.setUpdateTime(LocalDateTime.now());
            taskMapper.updateById(peer);
        }
        if (!peers.isEmpty()) {
            log.info("或签作废同节点其余待办: instanceId={}, nodeRowId={}, count={}",
                    instanceId, nodeRowId, peers.size());
        }
    }

    private void closePendingTasks(Long instanceId, String note) {
        List<WorkflowTaskEntity> pending = taskMapper.selectList(new LambdaQueryWrapper<WorkflowTaskEntity>()
                .eq(WorkflowTaskEntity::getInstanceId, instanceId)
                .eq(WorkflowTaskEntity::getStatus, WorkflowConverter.TASK_STATUS_PENDING));
        for (WorkflowTaskEntity task : pending) {
            task.setStatus(WorkflowConverter.TASK_STATUS_DONE);
            task.setComment(note);
            task.setHandleTime(LocalDateTime.now());
            task.setUpdateTime(LocalDateTime.now());
            taskMapper.updateById(task);
        }
    }

    private void insertRecordTask(WorkflowInstanceEntity instance, Long nodeRowId, String nodeName,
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

    /**
     * 本实例已出现过的审批人（待办 + 操作记录）。
     * 用于「同一人不得在同一单重复出现」——兜底人如果前面已经审过，后一级不再兜给他。
     */
    private Set<Long> usedAssigneeIds(Long instanceId) {
        Set<Long> ids = new HashSet<>();
        if (instanceId == null) {
            return ids;
        }
        try {
            List<WorkflowTaskEntity> tasks = taskMapper.selectList(new LambdaQueryWrapper<WorkflowTaskEntity>()
                    .eq(WorkflowTaskEntity::getInstanceId, instanceId)
                    .in(WorkflowTaskEntity::getTaskType,
                            WorkflowConverter.TASK_TYPE_APPROVAL, WorkflowConverter.TASK_TYPE_RECORD)
                    .isNotNull(WorkflowTaskEntity::getAssigneeId));
            for (WorkflowTaskEntity task : tasks) {
                ids.add(task.getAssigneeId());
            }
        } catch (Exception e) {
            log.warn("读取本实例已审批人失败: instanceId={}, {}", instanceId, e.getMessage());
        }
        return ids;
    }

    /**
     * 为审批节点创建待办任务（含审批人解析）
     */
    private void createPendingTasks(WorkflowInstanceEntity instance, WorkflowNode node) {
        AssigneeResolution resolution = resolveAssignees(node, instance.getApplicantId(), instance.getTenantId(),
                usedAssigneeIds(instance.getId()));
        List<Long> assigneeIds = resolution.userIds();
        WorkflowNodeEntity nodeRow = findNodeRow(instance.getDefinitionId(), node.getNodeId());
        Long nodeRowId = nodeRow != null ? nodeRow.getId() : null;

        if (assigneeIds.isEmpty()) {
            // 四级兜底后仍无人可用（例如申请人本人是唯一管理员）时的占位任务（见类注释 TODO）
            WorkflowTaskEntity task = new WorkflowTaskEntity();
            task.setInstanceId(instance.getId());
            task.setNodeId(nodeRowId);
            task.setNodeName(node.getNodeName());
            task.setTaskType(WorkflowConverter.TASK_TYPE_APPROVAL);
            task.setStatus(WorkflowConverter.TASK_STATUS_PENDING);
            task.setAssigneeName(unresolvedAssigneeLabel(node));
            task.setTenantId(instance.getTenantId());
            if (node.getTimeoutHours() > 0) {
                // 截止时间由查询侧按 create_time + time_limit 推算，此处不落库
            }
            taskMapper.insert(task);
            return;
        }
        for (Long assigneeId : assigneeIds) {
            WorkflowTaskEntity task = new WorkflowTaskEntity();
            task.setInstanceId(instance.getId());
            task.setNodeId(nodeRowId);
            task.setNodeName(node.getNodeName());
            task.setTaskType(WorkflowConverter.TASK_TYPE_APPROVAL);
            task.setAssigneeId(assigneeId);
            task.setAssigneeName(resolveUserName(assigneeId));
            task.setAssigneeSource(resolution.source());
            task.setStatus(WorkflowConverter.TASK_STATUS_PENDING);
            task.setTenantId(instance.getTenantId());
            taskMapper.insert(task);
        }
    }

    private String unresolvedAssigneeLabel(WorkflowNode node) {
        String ids = node.getApproverIds() != null ? String.join(",", node.getApproverIds()) : "";
        return switch (node.getApproverType() != null ? node.getApproverType() : "") {
            case "role" -> "角色:" + ids;
            case "leader", "dept_leader" -> "部门负责人";
            case "dept" -> "部门:" + ids;
            default -> ids.isEmpty() ? "未指定审批人" : ids;
        };
    }

    /**
     * 解析审批节点的具体审批人。
     * user: 直接使用配置的用户ID；role: 经 sys_role.role_code → sys_user_role 解析；
     * applicant_self: 申请人本人；leader: 发起者所在部门的负责人；
     * dept_leader: 节点配置部门（approverIds 为部门ID）的负责人；
     * dept: 节点配置部门（approverIds 逐项为部门ID）的全体正常成员
     * （sys_user.status=1 启用且未删除，仅本部门不递归子部门）。
     * 本级取不到可用人时依次落租户兜底人、租户管理员；四级全空才返回空（由调用方落占位任务）。
     * 除 applicant_self 外一律回避申请人本人，并返回来源用于留痕。
     */
    private AssigneeResolution resolveAssignees(WorkflowNode node, Long applicantId, Long tenantId,
                                                Set<Long> usedAssigneeIds) {
        String approverType = node.getApproverType() != null ? node.getApproverType() : "user";
        List<String> configured = node.getApproverIds() != null ? node.getApproverIds() : List.of();
        Set<Long> userIds = new LinkedHashSet<>();
        String source = null;

        switch (approverType) {
            case "user" -> {
                for (String id : configured) {
                    Long uid = parseLongOrNull(id);
                    if (uid != null) {
                        userIds.add(uid);
                    }
                }
                source = SOURCE_CONFIG;
            }
            case "role" -> {
                Set<Long> roleIds = new LinkedHashSet<>();
                for (String roleKey : configured) {
                    Long roleId = parseLongOrNull(roleKey);
                    if (roleId != null) {
                        roleIds.add(roleId);
                        continue;
                    }
                    try {
                        SysRole role = sysRoleMapper.selectByRoleCode(roleKey, tenantId);
                        if (role != null) {
                            roleIds.add(role.getId());
                        }
                    } catch (Exception e) {
                        log.warn("角色解析失败: roleCode={}, {}", roleKey, e.getMessage());
                    }
                }
                if (!roleIds.isEmpty()) {
                    List<SysUserRole> userRoles = sysUserRoleMapper.selectList(
                            new LambdaQueryWrapper<SysUserRole>().in(SysUserRole::getRoleId, roleIds));
                    for (SysUserRole ur : userRoles) {
                        userIds.add(ur.getUserId());
                    }
                }
                source = SOURCE_CONFIG;
                if (userIds.isEmpty()) {
                    log.warn("角色审批人未解析到用户: roles={}", configured);
                }
            }
            case "applicant_self" -> {
                if (applicantId != null) {
                    userIds.add(applicantId);
                    source = SOURCE_APPLICANT_SELF;
                }
            }
            case "leader" -> {
                // 流程发起者所在部门的负责人
                Long deptId = null;
                if (applicantId != null) {
                    SysUser applicant = sysUserMapper.selectById(applicantId);
                    if (applicant != null) {
                        deptId = applicant.getDeptId();
                    }
                }
                Long leaderId = resolveDeptLeader(deptId, tenantId);
                if (leaderId != null) {
                    userIds.add(leaderId);
                    source = SOURCE_DEPT_LEADER;
                } else {
                    log.warn("部门负责人未解析到用户: approverType=leader, applicantId={}, deptId={}", applicantId, deptId);
                }
            }
            case "dept_leader" -> {
                // 节点配置的指定部门的负责人（approverIds 为部门ID）
                for (String configuredDept : configured) {
                    Long deptId = parseLongOrNull(configuredDept);
                    if (deptId == null) {
                        log.warn("dept_leader 配置的部门ID无法解析: {}", configuredDept);
                        continue;
                    }
                    Long leaderId = resolveDeptLeader(deptId, tenantId);
                    if (leaderId != null) {
                        userIds.add(leaderId);
                    }
                }
                source = SOURCE_DEPT_LEADER;
                if (userIds.isEmpty()) {
                    log.warn("部门负责人未解析到用户: approverType=dept_leader, depts={}", configured);
                }
            }
            case "dept" -> {
                // 指定部门全体成员（approverIds 逐项为部门ID）。仅本部门、不递归子部门：
                // 递归会把下级部门员工卷入上级部门审批，越权面大于漏派；需子部门参与时应显式配置多个部门
                Set<Long> deptIds = new LinkedHashSet<>();
                for (String configuredDept : configured) {
                    Long deptId = parseLongOrNull(configuredDept);
                    if (deptId != null) {
                        deptIds.add(deptId);
                    } else {
                        log.warn("dept 配置的部门ID无法解析: {}", configuredDept);
                    }
                }
                if (!deptIds.isEmpty()) {
                    // sys_user.status 的权威语义是「1 = 启用，0 = 禁用/待审批」——
                    // 口径来源：`SysUserServiceImpl#login:101` 用 `getStatus() != 1` 拒绝登录；
                    // `TenantRegistrationService` 注册时 `setStatus(0)`（待审批）、审批通过 `setStatus(1)`。
                    // deleted=0 由 @TableLogic 自动过滤。
                    //
                    // 2026-09-19 修正：此处原写 `.eq(getStatus, 0)`，注释引用的是一个方向写反的
                    // 旧鉴权实现（该类与 @Primary 版本重名并存，已于同日清理）。
                    // 原写法会把**已停用账号**选成部门审批人 ⇒ 审批授权 fail-open（选到不该审批的人）。
                    List<SysUser> members = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                            .in(SysUser::getDeptId, deptIds)
                            .eq(SysUser::getStatus, 1)
                            .eq(tenantId != null, SysUser::getTenantId, tenantId));
                    for (SysUser member : members) {
                        userIds.add(member.getId());
                    }
                }
                source = SOURCE_CONFIG;
                if (userIds.isEmpty()) {
                    log.warn("部门成员未解析到用户: approverType=dept, depts={}", configured);
                }
            }
            default -> log.warn("TODO: 审批人类型暂未实现解析: {}", approverType);
        }

        // 回避本人（applicant_self 是显式配置"自己审"，不回避）+ 在岗有效校验
        if (!"applicant_self".equals(approverType)) {
            userIds.removeIf(id -> Objects.equals(id, applicantId) || !isActiveUser(id, tenantId));
        }

        // 本级（部门负责人 / 节点配置）取不到可用人：③ 租户兜底人 → ④ 租户管理员
        if (userIds.isEmpty() && !"applicant_self".equals(approverType)) {
            // 「同一人不得在同一单重复出现」：兜底时排除本实例已出现过的人；
            // 显式节点配置与部门负责人不在此列（那是租户/组织的明确意志）
            Long fallbackId = resolveFallbackApprover(tenantId, applicantId, usedAssigneeIds);
            if (fallbackId != null) {
                userIds.add(fallbackId);
                source = SOURCE_FALLBACK;
            } else {
                Long adminId = firstTenantAdminId(tenantId, applicantId, usedAssigneeIds);
                if (adminId != null) {
                    userIds.add(adminId);
                    source = SOURCE_TENANT_ADMIN;
                }
            }
        }
        return new AssigneeResolution(new ArrayList<>(userIds), userIds.isEmpty() ? null : source);
    }

    /** 审批人解析结果：具体用户 + 这些用户对应的来源（用于 workflow_task.assignee_source 留痕） */
    private record AssigneeResolution(List<Long> userIds, String source) {}

    /** 用户是否有效在岗（status=1 且属于该租户） */
    private boolean isActiveUser(Long userId, Long tenantId) {
        if (userId == null) {
            return false;
        }
        try {
            SysUser user = sysUserMapper.selectById(userId);
            if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
                return false;
            }
            return tenantId == null || user.getTenantId() == null || tenantId.equals(user.getTenantId());
        } catch (Exception e) {
            log.warn("校验审批人有效性失败: userId={}, {}", userId, e.getMessage());
            return false;
        }
    }

    /** 租户配置的最终兜底人（sys_config 单列 key）；未配置/停用/等于申请人/本单已出现过时返回 null */
    private Long resolveFallbackApprover(Long tenantId, Long applicantId, Set<Long> usedAssigneeIds) {
        if (sysConfigService == null) {
            return null;
        }
        try {
            String raw = sysConfigService.getValue(CFG_FALLBACK, null);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            Long userId = parseLongOrNull(raw.trim());
            if (userId == null || userId.equals(applicantId) || !isActiveUser(userId, tenantId)
                    || (usedAssigneeIds != null && usedAssigneeIds.contains(userId))) {
                return null;
            }
            return userId;
        } catch (Exception e) {
            log.warn("读取审批兜底人失败: {}", e.getMessage());
            return null;
        }
    }

    /** 租户管理员：按 TenantAdminConfig 的角色码取第一个有效在岗、且不是申请人/本单已出现过的用户 */
    private Long firstTenantAdminId(Long tenantId, Long applicantId, Set<Long> usedAssigneeIds) {
        if (tenantId == null || tenantAdminConfig == null) {
            return null;
        }
        for (String roleCode : tenantAdminConfig.getRoleCodes()) {
            try {
                SysRole role = sysRoleMapper.selectByRoleCode(roleCode, tenantId);
                // sys_role.status：0 = 启用（与 sys_user.status 语义相反）
                if (role == null || (role.getStatus() != null && role.getStatus() != 0)) {
                    continue;
                }
                List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(role.getId());
                if (userIds == null || userIds.isEmpty()) {
                    continue;
                }
                for (Long userId : userIds.stream().sorted().toList()) {
                    if (!userId.equals(applicantId)
                            && (usedAssigneeIds == null || !usedAssigneeIds.contains(userId))
                            && isActiveUser(userId, tenantId)) {
                        return userId;
                    }
                }
            } catch (Exception e) {
                log.warn("解析租户管理员失败: roleCode={}, tenantId={}, {}", roleCode, tenantId, e.getMessage());
            }
        }
        return null;
    }

    /**
     * 解析部门负责人：读**活表** {@code sys_department}，优先 {@code leader_id}（直连用户），
     * 没有才按 {@code leader_name} 走 用户ID(纯数字) → username → real_name 匹配 sys_user；
     * 当前部门取不到人时沿 parent 链向上找，全链无果返回 null（由调用方落占位任务）。
     *
     * <p>改造前读的是 {@code sys_dept}（0 行死表），所以这里**一直静默返回 null** ——
     * 工作流的"部门负责人"节点从来没解析出过人。</p>
     */
    private Long resolveDeptLeader(Long deptId, Long tenantId) {
        Set<Long> visited = new HashSet<>();
        Long currentDeptId = deptId;
        while (currentDeptId != null && visited.add(currentDeptId)) {
            Department dept;
            try {
                dept = departmentMapper.selectById(currentDeptId);
            } catch (Exception e) {
                log.warn("部门查询失败: deptId={}, {}", currentDeptId, e.getMessage());
                return null;
            }
            if (dept == null) {
                return null;
            }
            // leader_id 直连用户，优先；没有才按 leader_name 解析
            Long leaderId = dept.getLeaderId() != null
                    ? resolveLeaderUser(String.valueOf(dept.getLeaderId()), tenantId)
                    : resolveLeaderUser(dept.getLeaderName(), tenantId);
            // 负责人停用/离职时不能卡在本级：继续沿 parent 链向上找
            if (leaderId != null && isActiveUser(leaderId, tenantId)) {
                return leaderId;
            }
            currentDeptId = dept.getParentId();
        }
        return null;
    }

    /**
     * 将部门负责人标识解析为 sys_user 用户ID（leader_id 走"纯数字即用户ID"这支）：
     * 纯数字优先按用户ID解析，否则按 username 再按 real_name 匹配；均无果返回 null。
     */
    private Long resolveLeaderUser(String leader, Long tenantId) {
        if (leader == null || leader.isBlank()) {
            return null;
        }
        String key = leader.trim();
        try {
            Long uid = parseLongOrNull(key);
            if (uid != null) {
                SysUser user = sysUserMapper.selectById(uid);
                if (user != null
                        && (tenantId == null || user.getTenantId() == null || tenantId.equals(user.getTenantId()))) {
                    return user.getId();
                }
            }
            LambdaQueryWrapper<SysUser> byUsername = new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getUsername, key)
                    .eq(tenantId != null, SysUser::getTenantId, tenantId)
                    .last("LIMIT 1");
            SysUser user = sysUserMapper.selectOne(byUsername);
            if (user == null) {
                LambdaQueryWrapper<SysUser> byRealName = new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getRealName, key)
                        .eq(tenantId != null, SysUser::getTenantId, tenantId)
                        .last("LIMIT 1");
                user = sysUserMapper.selectOne(byRealName);
            }
            return user != null ? user.getId() : null;
        } catch (Exception e) {
            log.warn("部门负责人解析失败: leader={}, {}", key, e.getMessage());
            return null;
        }
    }

    private String resolveUserName(Long userId) {
        if (userId == null) {
            return null;
        }
        try {
            SysUser user = sysUserMapper.selectById(userId);
            if (user != null) {
                if (user.getNickname() != null && !user.getNickname().isBlank()) {
                    return user.getNickname();
                }
                return user.getUsername();
            }
        } catch (Exception e) {
            log.debug("用户名解析失败: userId={}, {}: {}", userId, e.getClass().getSimpleName(), e.getMessage());
        }
        return "用户" + userId;
    }

    private WorkflowNode findFirstApprovalNode(WorkflowDefinition definition) {
        if (definition.getNodes() == null) {
            return null;
        }
        for (WorkflowNode node : definition.getNodes()) {
            if ("approval".equals(node.getNodeType())) {
                return node;
            }
        }
        return null;
    }

    /**
     * 计算并跳过中间节点：条件节点经引擎 SpEL 求值，抄送节点记录后直通
     */
    private WorkflowNode resolveNextNode(WorkflowDefinition definition, String currentNodeCode,
                                         ExecutionContext context, WorkflowInstanceEntity instance) {
        if (currentNodeCode == null) {
            return null;
        }
        String nextCode = workflowEngine.calculateNextNode(definition, currentNodeCode, context);
        WorkflowNode nextNode = findNode(definition, nextCode);
        int guard = 0;
        while (nextNode != null && guard++ < 20) {
            if ("condition".equals(nextNode.getNodeType())) {
                nextCode = workflowEngine.calculateNextNode(definition, nextNode.getNodeId(), context);
                nextNode = findNode(definition, nextCode);
            } else if ("cc".equals(nextNode.getNodeType())) {
                // 抄送节点：留抄送记录后直通
                WorkflowNodeEntity ccRow = findNodeRow(instance.getDefinitionId(), nextNode.getNodeId());
                insertRecordTask(instance, ccRow != null ? ccRow.getId() : null,
                        nextNode.getNodeName(), null, "抄送", WorkflowConverter.ACTION_SUBMIT, "抄送");
                nextCode = nextNode.getNextNodeId();
                nextNode = findNode(definition, nextCode);
            } else {
                break;
            }
        }
        return nextNode;
    }

    private WorkflowNode findNode(WorkflowDefinition definition, String nodeId) {
        if (nodeId == null || definition.getNodes() == null) {
            return null;
        }
        for (WorkflowNode node : definition.getNodes()) {
            if (nodeId.equals(node.getNodeId())) {
                return node;
            }
        }
        return null;
    }

    // ==================== 记录组装（监控页/任务页） ====================

    /**
     * 实例 → 监控页记录（状态使用监控页词汇 running/completed/...）
     */
    private Map<String, Object> toMonitorRecord(WorkflowInstanceEntity entity) {
        Map<String, Object> record = new HashMap<>();
        String canonicalStatus = WorkflowConverter.instanceStatusToString(entity.getStatus());
        record.put("instanceId", String.valueOf(entity.getId()));
        record.put("definitionId", String.valueOf(entity.getDefinitionId()));
        String defName = resolveDefinitionName(entity.getDefinitionId());
        record.put("processName", defName != null ? defName : entity.getTitle());
        record.put("workflowName", defName != null ? defName : entity.getTitle());
        record.put("status", WorkflowConverter.toMonitorStatus(canonicalStatus));
        record.put("canonicalStatus", canonicalStatus);
        record.put("currentNode", entity.getCurrentNodeName());
        record.put("currentNodeName", entity.getCurrentNodeName());
        record.put("initiator", entity.getApplicantName() != null
                ? entity.getApplicantName() : String.valueOf(entity.getApplicantId()));
        record.put("startTime", formatTime(entity.getCreateTime()));
        record.put("endTime", formatTime(entity.getFinishTime()));
        record.put("duration", formatDuration(entity.getCreateTime(), entity.getFinishTime()));
        record.put("businessType", entity.getBusinessType());
        record.put("tenantId", entity.getTenantId());
        return record;
    }

    /**
     * 任务 → 任务管理页记录
     */
    private Map<String, Object> toTaskRecord(WorkflowTaskEntity task) {
        Map<String, Object> record = new HashMap<>();
        record.put("taskId", String.valueOf(task.getId()));
        record.put("taskName", task.getNodeName());
        record.put("instanceId", String.valueOf(task.getInstanceId()));
        WorkflowInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        record.put("processName", instance != null ? resolveDefinitionName(instance.getDefinitionId()) : null);
        // 优先级：如实回传 workflow_task.priority（V11.405.0 新增的可空列），不再硬编码 "medium"
        record.put("priority", task.getPriority());
        record.put("assignee", task.getAssigneeName() != null
                ? task.getAssigneeName()
                : (task.getAssigneeId() != null ? "用户" + task.getAssigneeId() : "未指定"));
        record.put("createTime", formatTime(task.getCreateTime()));
        record.put("dueTime", formatTime(computeDueTime(task)));
        record.put("status", task.getStatus());
        record.put("action", WorkflowConverter.taskActionToString(task.getAction()));
        record.put("comment", task.getComment());
        // 处理时间（已办台账必备列；workflow_task.handle_time 早已有列，此前未出参）
        record.put("handleTime", formatTime(task.getHandleTime()));
        return record;
    }

    /**
     * 截止时间 = 任务创建时间 + 节点审批时限（小时）
     */
    private LocalDateTime computeDueTime(WorkflowTaskEntity task) {
        if (task.getNodeId() == null || task.getCreateTime() == null) {
            return null;
        }
        WorkflowNodeEntity node = nodeMapper.selectByIdIncludeDeleted(task.getNodeId());
        if (node == null || node.getTimeLimit() == null) {
            return null;
        }
        return task.getCreateTime().plusHours(node.getTimeLimit());
    }

    // ==================== 工具方法 ====================

    private Map<String, Object> pageResult(List<?> records, long total, int pageNum, int pageSize) {
        Map<String, Object> result = new HashMap<>();
        result.put("records", records);
        result.put("total", total);
        result.put("page", pageNum);
        result.put("pageSize", pageSize);
        return result;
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

    private static String formatTime(LocalDateTime time) {
        return time != null ? time.format(DATETIME_FMT) : null;
    }

    private static String formatDuration(LocalDateTime start, LocalDateTime finish) {
        if (start == null) {
            return null;
        }
        Duration duration = Duration.between(start, finish != null ? finish : LocalDateTime.now());
        double hours = duration.toMinutes() / 60.0;
        if (hours < 48) {
            return round1(hours) + "h";
        }
        return round1(hours / 24.0) + "天";
    }

    private static String formatDays(double days) {
        return round1(days) + "天";
    }

    private static double round1(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return 0L;
    }

    private static double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return 0.0;
    }

    private static LocalDate parseDateOrDefault(String value, LocalDate defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private String escapeXml(String text) {
        if (text == null) return "";
        return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
