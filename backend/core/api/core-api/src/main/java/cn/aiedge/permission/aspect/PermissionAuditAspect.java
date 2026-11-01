package cn.aiedge.permission.aspect;

import cn.aiedge.audit.model.AuditLog;
import cn.aiedge.audit.service.AuditLogService;
import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.security.EmployeeIdentityResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.base.service.SysOperLogService;
import cn.aiedge.common.utils.ClientIpUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 权限变更审计切面
 * <p>
 * 自动记录所有权限相关操作的审计日志，包括：
 * <ul>
 *   <li>角色创建、更新、删除</li>
 *   <li>权限分配、菜单分配</li>
 *   <li>单据类型权限分配</li>
 *   <li>用户角色分配</li>
 *   <li>权限模板应用</li>
 * </ul>
 *
 * <p><b>2026-10-02 按 T4#1 接线 beforeData</b>：授权类操作的审计改为 {@code @Around}，
 * 在业务方法执行前按目标类型采集"变更前的授权现状"并写入 {@code sys_audit_log.before_data}
 * （此前该字段"字段在、逻辑无"）。
 *
 * <p><b>两套留痕的分工边界</b>（二者并存属分工，不是重复）：
 * <ul>
 *   <li>{@code sys_audit_log}（本切面，含 beforeData/afterData）= <b>权限/安全类</b>变更审计；</li>
 *   <li>{@code sys_oper_log.diff_data}（{@code FieldChangeAuditRecorder}）= <b>业务单据字段级</b>变更留痕。</li>
 * </ul>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class PermissionAuditAspect {

    private final SysOperLogService operLogService;
    private final AuditLogService auditLogService;
    private final SecurityContext securityContext;
    /** 只读采集"变更前授权现状"用；JdbcTemplate 不走 MyBatis-Plus 租户拦截器，条件需自行写全 */
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 可选：操作员绑定的员工（HR 模块提供），用于「操作以员工名义留痕」 */
    @Autowired(required = false)
    private EmployeeIdentityResolver employeeIdentityResolver;

    /** 审计留痕里的操作人：绑定员工时显示员工姓名，否则回落登录账号 */
    private String resolveActorName() {
        String username = securityContext.getCurrentUsername();
        if (employeeIdentityResolver != null) {
            Long userId = securityContext.getCurrentUserId();
            if (userId != null) {
                try {
                    String employeeName = employeeIdentityResolver.getEmployeeNameByUserId(userId);
                    if (employeeName != null && !employeeName.isBlank()) {
                        username = employeeName;
                    }
                } catch (Exception ignored) {
                    // 解析失败按登录账号记录，不影响审计
                }
            }
        }
        return username;
    }

    // ==================== 切点定义 ====================

    /** 旧版角色管理操作（base 模块） */
    @Pointcut("execution(* cn.aiedge.base.controller.SysRoleController.*(..))")
    public void roleOperations() {}

    /** 新版角色管理操作（core-api 模块，通配符避免类不存在时启动失败） */
    @Pointcut("execution(* cn.aiedge..role.controller.RoleController.*(..))")
    public void newRoleOperations() {}

    /** 权限管理操作（base 模块 SysPermissionController，接管原 PermissionControllerExt 的审计覆盖） */
    @Pointcut("execution(* cn.aiedge.base.controller.SysPermissionController.*(..))")
    public void permissionOperations() {}

    /** 旧版权限管理操作（PermissionController - 含授权 API） */
    @Pointcut("execution(* cn.aiedge.permission.controller.PermissionController.assignRolePermissions(..)) || " +
              "execution(* cn.aiedge.permission.controller.PermissionController.assignUserRoles(..)) || " +
              "execution(* cn.aiedge.permission.controller.PermissionController.clearRolePermissions(..)) || " +
              "execution(* cn.aiedge.permission.controller.PermissionController.clearUserRoles(..))")
    public void grantOperations() {}

    /** 旧版用户角色分配 */
    @Pointcut("execution(* cn.aiedge.base.controller.SysUserController.assignRoles(..))")
    public void userRoleAssignment() {}

    /** 新版用户角色分配 */
    @Pointcut("execution(* cn.aiedge.user.controller.UserController.assignRoles(..))")
    public void newUserRoleAssignment() {}

    /** 菜单管理操作 */
    @Pointcut("execution(* cn.aiedge.base.controller.SysMenuController.*(..))")
    public void menuOperations() {}

    /** 角色继承管理 */
    @Pointcut("execution(* cn.aiedge.base.controller.RoleInheritanceController.*(..))")
    public void roleInheritanceOperations() {}

    /** 权限模板操作 */
    @Pointcut("execution(* cn.aiedge.base.controller.PermissionTemplateController.*(..))")
    public void permissionTemplateOperations() {}

    /** 单据类型权限分配 */
    @Pointcut("execution(* cn.aiedge.base.controller.RoleBillTypeController.assignBillTypes(..))")
    public void billTypeAssignment() {}

    /** 会话管理（强制下线等） */
    @Pointcut("execution(* cn.aiedge.base.controller.SessionController.kickout*(..)) || " +
              "execution(* cn.aiedge.base.controller.SessionController.disable*(..)) || " +
              "execution(* cn.aiedge.base.controller.SessionController.enable*(..))")
    public void sessionManagement() {}

    // ==================== 通知 ====================

    /**
     * 权限变更审计（授权类操作含变更前快照 beforeData）
     *
     * <p><b>2026-10-02 按 T4#1 接线 beforeData</b>：由 {@code @AfterReturning} 改为
     * {@code @Around}，在 {@code proceed()} <b>之前</b>采集"变更前的授权现状"，
     * proceed 成功后再按原逻辑写 {@code sys_oper_log} 与 {@code sys_audit_log}。
     *
     * <p><b>分工边界</b>：{@code sys_audit_log}（本切面，权限/安全类变更，含 before/after）
     * 与 {@code sys_oper_log.diff_data}（{@code FieldChangeAuditRecorder}，业务单据字段级变更）
     * 域不同、消费方不同，二者是分工而非重复。
     *
     * <p>审计失败绝不影响业务：采集与写库异常均被吞掉并只记日志；
     * 业务方法自身的异常原样抛出，不由审计吞掉。
     */
    @Around("roleOperations() || newRoleOperations() || " +
            "permissionOperations() || grantOperations() || " +
            "userRoleAssignment() || newUserRoleAssignment() || " +
            "menuOperations() || roleInheritanceOperations() || " +
            "permissionTemplateOperations() || billTypeAssignment() || " +
            "sessionManagement()")
    public Object auditPermissionChange(ProceedingJoinPoint joinPoint) throws Throwable {
        String methodName = "";
        String className = "";
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            methodName = signature.getMethod().getName();
            className = joinPoint.getTarget().getClass().getSimpleName();
        } catch (Exception e) {
            // 取不到方法信息时退化为"只执行业务、不写审计"，不影响业务
            log.debug("解析权限审计切点信息失败: {}", e.getMessage());
        }

        // 跳过查询类操作（get/list/page/tree/check/export）
        boolean skipAudit = methodName.startsWith("get") || methodName.startsWith("list") ||
                            methodName.startsWith("page") || methodName.startsWith("tree") ||
                            methodName.startsWith("check") || methodName.startsWith("export");

        // 判断是否授权类操作
        boolean isGrantOp = methodName.startsWith("assign") ||
                            methodName.startsWith("batch") ||
                            methodName.startsWith("clear");

        // proceed 之前采集"变更前的授权现状"（仅授权类操作；采集失败返回 null，不影响业务）
        String beforeData = (!skipAudit && isGrantOp)
                ? captureBeforeData(joinPoint, className, methodName)
                : null;

        // 执行原业务方法：业务异常原样抛出，审计不吞
        Object result = joinPoint.proceed();

        if (skipAudit) {
            return result;
        }

        try {
            // 构建 SysOperLog 日志
            SysOperLog operLog = new SysOperLog();
            operLog.setTenantId(securityContext.getCurrentTenantId());
            operLog.setUserId(securityContext.getCurrentUserId());
            operLog.setUsername(resolveActorName());
            operLog.setModule(getModule(className));
            operLog.setAction(getAction(methodName, className));
            operLog.setMethod(className + "." + methodName);
            operLog.setRequestUrl(getRequestUrl());
            operLog.setOperIp(getClientIpFromContext());
            operLog.setStatus(0); // 成功
            operLog.setOperTime(LocalDateTime.now());
            operLog.setCostTime(0L);
            operLog.setRequestParams(buildRequestParams(joinPoint));

            // 异步写入 SysOperLog
            operLogService.recordLogAsync(operLog);

            // 对授权类操作，额外记录详细审计日志（含 beforeData/afterData）
            if (isGrantOp) {
                AuditLog auditLog = buildAuditLog(joinPoint, className, methodName);
                if (beforeData != null) {
                    auditLog.setBeforeData(beforeData);
                }
                auditLogService.recordAsync(auditLog);
            }

        } catch (Exception e) {
            log.warn("记录权限审计日志失败: {}", e.getMessage());
        }
        return result;
    }

    // ==================== 辅助方法 ====================

    /**
     * 采集"变更前的授权现状"并 JSON 化，供 {@code sys_audit_log.before_data} 落库。
     *
     * <p>口径（按目标类型查当前授权现状，不猜不编）：
     * <ul>
     *   <li>ROLE + 菜单类方法（方法名含 menu）→ {@code sys_role_menu.menu_id}（deleted = 0）；</li>
     *   <li>ROLE + 其余授权 → {@code sys_role_permission.permission_id}；</li>
     *   <li>USER → {@code sys_user_role.role_id}；</li>
     *   <li>PERMISSION → 仓库内无"权限互授"关联表，beforeData 不适用，留空。</li>
     * </ul>
     *
     * <p>目标 id 取自第一个参数（与 {@link #buildAuditLog} 一致；首个参数为请求 DTO 时，
     * 从中读取 userId/roleId/id 字段）。查不到目标或查库异常时返回 {@code null} 并记 debug，
     * <b>绝不因此让业务或审计失败</b>。
     */
    private String captureBeforeData(JoinPoint joinPoint, String className, String methodName) {
        try {
            Object[] args = joinPoint.getArgs();
            if (args == null || args.length == 0) {
                return null;
            }
            String targetType = resolveTargetType(className);
            Long targetId = resolveTargetId(args[0]);
            if (targetId == null) {
                log.debug("beforeData 跳过：无法从 args[0] 解析目标ID (class={}, method={})", className, methodName);
                return null;
            }

            String relation;
            List<Long> ids;
            if ("ROLE".equals(targetType)) {
                if (methodName.toLowerCase().contains("menu")) {
                    // 角色-菜单授权：该角色当前已分配的菜单ID
                    relation = "sys_role_menu.menu_id";
                    ids = jdbcTemplate.queryForList(
                            "SELECT menu_id FROM sys_role_menu WHERE role_id = ? AND deleted = 0",
                            Long.class, targetId);
                } else {
                    // 角色-权限授权：该角色当前已分配的权限ID
                    relation = "sys_role_permission.permission_id";
                    ids = jdbcTemplate.queryForList(
                            "SELECT permission_id FROM sys_role_permission WHERE role_id = ?",
                            Long.class, targetId);
                }
            } else if ("USER".equals(targetType)) {
                // 用户-角色授权：该用户当前已分配的角色ID
                relation = "sys_user_role.role_id";
                ids = jdbcTemplate.queryForList(
                        "SELECT role_id FROM sys_user_role WHERE user_id = ?",
                        Long.class, targetId);
            } else {
                // PERMISSION：该目标类型无授权关联表（无 permission→permission 互授关系表），beforeData 不适用
                log.debug("beforeData 跳过：目标类型 {} 无授权关联表 (class={}, method={})",
                        targetType, className, methodName);
                return null;
            }

            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("targetType", targetType);
            snapshot.put("targetId", targetId);
            snapshot.put("relation", relation);
            snapshot.put("ids", ids);
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            log.debug("采集 beforeData 失败，已跳过（不影响业务）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 判定审计目标类型（沿用 buildAuditLog 原有逻辑：Role→ROLE、User→USER、其余→PERMISSION）。
     */
    private String resolveTargetType(String className) {
        return className.contains("Role") || className.contains("role")
                ? "ROLE" : className.contains("User") || className.contains("user")
                ? "USER" : "PERMISSION";
    }

    /**
     * 解析审计目标ID：数字/数字字符串直接用；DTO/Map 类首个参数则读取其中的 userId/roleId/id 字段。
     */
    private Long resolveTargetId(Object arg) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof Number number) {
            return number.longValue();
        }
        if (arg instanceof CharSequence cs) {
            return parseLong(cs.toString());
        }
        try {
            Map<?, ?> map = objectMapper.convertValue(arg, Map.class);
            for (String key : new String[]{"userId", "roleId", "id", "targetId"}) {
                Long parsed = toLong(map.get(key));
                if (parsed != null) {
                    return parsed;
                }
            }
        } catch (IllegalArgumentException e) {
            log.debug("args[0] 无法解析为审计目标ID (type={})", arg.getClass().getSimpleName());
        }
        return null;
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof CharSequence cs) {
            return parseLong(cs.toString());
        }
        return null;
    }

    private Long parseLong(String text) {
        try {
            return Long.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String getModule(String className) {
        return switch (className) {
            case "SysRoleController", "RoleController" -> "角色管理";
            case "PermissionControllerExt", "PermissionController" -> "权限管理";
            case "SysUserController", "UserController" -> "用户管理";
            case "SysMenuController" -> "菜单管理";
            case "RoleInheritanceController" -> "角色继承";
            case "PermissionTemplateController" -> "权限模板";
            case "RoleBillTypeController" -> "单据类型权限";
            case "SessionController" -> "会话管理";
            default -> "权限系统";
        };
    }

    private String getAction(String methodName, String className) {
        if (methodName.startsWith("create") || methodName.startsWith("add")) return "新增";
        if (methodName.startsWith("update") || methodName.startsWith("edit")) return "修改";
        if (methodName.startsWith("delete") || methodName.startsWith("remove")) return "删除";
        if (methodName.startsWith("assign") || methodName.startsWith("batch")) return "分配";
        if (methodName.startsWith("clear")) return "清除";
        if (methodName.startsWith("kickout")) return "强制下线";
        if (methodName.startsWith("disable")) return "禁用账号";
        if (methodName.startsWith("enable")) return "解除禁用";
        if (methodName.startsWith("apply")) return "应用";
        if (methodName.startsWith("set")) return "设置";
        if (methodName.startsWith("reset")) return "重置";
        return methodName;
    }

    private String getApiPrefix(String className) {
        return switch (className) {
            case "SysRoleController", "RoleController" -> "role";
            case "PermissionControllerExt", "PermissionController" -> "permission";
            case "SysUserController", "UserController" -> "user";
            case "SysMenuController" -> "menu";
            case "RoleInheritanceController" -> "role-inheritance";
            case "PermissionTemplateController" -> "permission-template";
            case "RoleBillTypeController" -> "role-bill-type";
            case "SessionController" -> "session";
            default -> "permission";
        };
    }

    private String buildRequestParams(JoinPoint joinPoint) {
        try {
            Map<String, Object> params = new HashMap<>();
            String[] paramNames = ((MethodSignature) joinPoint.getSignature()).getParameterNames();
            Object[] paramValues = joinPoint.getArgs();

            if (paramNames == null || paramValues == null) return "{}";

            for (int i = 0; i < Math.min(paramNames.length, paramValues.length); i++) {
                Object val = paramValues[i];
                // 对密码等敏感信息脱敏
                if (paramNames[i].toLowerCase().contains("password") ||
                    paramNames[i].toLowerCase().contains("secret")) {
                    params.put(paramNames[i], "****");
                } else if (val != null) {
                    params.put(paramNames[i], val.toString().length() > 500
                            ? val.toString().substring(0, 500) + "..."
                            : val.toString());
                }
            }
            return objectMapper.writeValueAsString(params);
        } catch (Exception e) {
            return "{\"error\": \"failed to serialize params\"}";
        }
    }

    /**
     * 构建详细的权限变更审计日志（含 beforeData/afterData）
     */
    private AuditLog buildAuditLog(JoinPoint joinPoint, String className, String methodName) {
        AuditLog auditLog = new AuditLog();
        auditLog.setTenantId(securityContext.getCurrentTenantId());
        auditLog.setAuditType(AuditLog.AuditType.GRANT.getCode());
        auditLog.setModule(getModule(className));
        auditLog.setAction(getAction(methodName, className));
        auditLog.setUserId(securityContext.getCurrentUserId());
        auditLog.setUsername(resolveActorName());
        auditLog.setOperTime(LocalDateTime.now());
        auditLog.setResult("SUCCESS");
        auditLog.setRequestMethod(getRequestMethod());
        auditLog.setRequestUrl(getRequestUrl());
        auditLog.setRequestParams(buildRequestParams(joinPoint));
        auditLog.setOperIp(getClientIpFromContext());

        // 提取参数中的目标信息
        Object[] args = joinPoint.getArgs();
        if (args != null && args.length > 0) {
            // 第一个参数通常是目标ID（角色ID/用户ID）
            if (args[0] != null) {
                auditLog.setTargetId(String.valueOf(args[0]));
                auditLog.setTargetName(className + ":" + methodName);
            }
            // 如果有第二个参数而且是 List，记录为 afterData
            if (args.length > 1 && args[1] instanceof List) {
                try {
                    auditLog.setAfterData(objectMapper.writeValueAsString(args[1]));
                } catch (Exception e) {
                    log.warn("序列化afterData失败", e);
                }
            }
            // 如果是 PermissionController.assignRolePermissions，第二个参数是 tenantId，第三个是 permissionIds
            if (args.length > 2 && args[2] instanceof List) {
                try {
                    auditLog.setAfterData(objectMapper.writeValueAsString(args[2]));
                } catch (Exception e) {
                    log.warn("序列化permissionIds失败", e);
                }
            }
        }

        auditLog.setTargetType(resolveTargetType(className));

        return auditLog;
    }

    private String getClientIpFromContext() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            return attrs == null ? null : ClientIpUtils.getClientIp(attrs.getRequest());
        } catch (Exception e) {
            return null;
        }
    }

    private String getRequestUrl() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                HttpServletRequest request = attrs.getRequest();
                return request.getRequestURI();
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private String getRequestMethod() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                return attrs.getRequest().getMethod();
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
