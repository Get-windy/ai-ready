package cn.aiedge.base.log.aspect;

import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.log.config.OperationLogProperties;
import cn.aiedge.base.security.EmployeeIdentityResolver;
import cn.aiedge.base.service.SysOperLogService;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.utils.ClientIpUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 操作日志切面（自动留痕）
 *
 * <p><b>切点演进（待办 #39）</b>：原先只拦方法上带 {@code @OperationLog} 的方法，
 * 覆盖率不足 —— 大量写操作（如 SysUserController#updateUser / #deleteUser /
 * #batchDeleteUsers）并没有标注，等于这些改动没有留痕。现改为自动拦截所有
 * {@code @RestController} 的方法，由三条防噪规则决定是否落库：
 *
 * <ol>
 *   <li><b>只记非 GET</b>：POST/PUT/DELETE/PATCH 之外的请求（GET/HEAD/OPTIONS…）
 *       一律不记 —— 查询是流量的绝大多数，且无审计价值；</li>
 *   <li><b>无 HTTP 上下文不记</b>：取不到 {@link RequestContextHolder}（定时任务、
 *   内部调用、直接单测）即非用户操作，不记；</li>
 *   <li><b>排除清单</b>：高频心跳/轮询/客户端专用接口见
 *   {@link OperationLogProperties#getExcludePaths()}。</li>
 * </ol>
 *
 * <p>{@code @OperationLog} 未废弃，而是退化为<b>覆盖点</b>：默认描述取自
 * {@code @Operation.summary}、模块取自类上的 {@code @Tag}、操作类型按 HTTP 方法推断；
 * 需要更精确的措辞 / 指定 module / 指定 type / 开关参数与响应记录时，在方法上标注即可。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class OperationLogAspect {

    /** 只记录写操作。用白名单而非「非 GET」取反 —— HEAD/OPTIONS/TRACE 也不该留痕 */
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");

    /** 敏感字段的遮蔽值 */
    private static final String MASK = "***";

    /** 请求参数序列化后的最大长度，超出截断 —— 避免超大 body 撑爆 sys_oper_log.request_params */
    private static final int MAX_PARAM_LENGTH = 2000;

    private final SysOperLogService sysOperLogService;
    private final ObjectMapper objectMapper;
    private final OperationLogProperties properties;

    /**
     * 可选的「操作员 → 员工」解析器（HR 模块提供）。
     *
     * <p>操作员绑定员工后，审计留痕按员工姓名记录；未启用 HR / 未绑定时回落登录账号。
     * 用可选注入而不是构造器依赖，保证 core-base 不依赖 HR 模块。</p>
     */
    @Autowired(required = false)
    private EmployeeIdentityResolver employeeIdentityResolver;

    /**
     * 自动留痕切点：所有 {@code @RestController} 的方法。
     *
     * <p>注意：非 controller 上标注的 {@code @OperationLog} 不再被本切面拦截 ——
     * 操作日志的语义是「用户通过 HTTP 做了什么」，脱离请求上下文的方法本就不该产生
     * 用户操作日志（规则②同理）。
     */
    @Around("@within(org.springframework.web.bind.annotation.RestController)")
    public Object around(ProceedingJoinPoint point) throws Throwable {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        // 规则②：无 HTTP 上下文 = 非用户请求
        if (attributes == null) {
            return point.proceed();
        }
        HttpServletRequest request = attributes.getRequest();
        // 规则①：只记写操作
        if (!WRITE_METHODS.contains(request.getMethod())) {
            return point.proceed();
        }
        // 规则③：排除清单
        if (properties.isExcluded(request.getRequestURI())) {
            return point.proceed();
        }

        Method method = ((MethodSignature) point.getSignature()).getMethod();
        OperationLog annotation = AnnotatedElementUtils.findMergedAnnotation(method, OperationLog.class);

        long startTime = System.currentTimeMillis();

        Object result = null;
        Exception exception = null;
        try {
            result = point.proceed();
            return result;
        } catch (Exception e) {
            exception = e;
            throw e;
        } finally {
            long executionTime = System.currentTimeMillis() - startTime;
            try {
                saveOperLog(annotation, method, request, point.getArgs(), result, exception, executionTime);
            } catch (Exception e) {
                log.error("保存操作日志失败", e);
            }
        }
    }

    private void saveOperLog(OperationLog annotation, Method method, HttpServletRequest request,
                             Object[] args, Object result, Exception exception, long executionTime) {
        SysOperLog operLog = new SysOperLog();

        // 模块与操作
        operLog.setModule(resolveModule(annotation, method));
        operLog.setAction(resolveAction(annotation, request));
        operLog.setMethod(resolveOperationName(annotation, method));

        // 请求信息
        operLog.setRequestUrl(request.getRequestURI());
        operLog.setRequestMethod(request.getMethod());
        operLog.setOperIp(ClientIpUtils.getClientIp(request));

        // 执行耗时
        operLog.setCostTime(executionTime);
        operLog.setOperTime(LocalDateTime.now());

        boolean saveParams = annotation == null || annotation.saveParams();
        boolean saveResponse = annotation != null && annotation.saveResponse();

        // 请求参数（跳过不可序列化的 Servlet 对象 + 遮蔽凭据字段）
        if (saveParams && args != null && args.length > 0) {
            operLog.setRequestParams(serializeArgs(args));
        }

        // 响应结果（同样遮蔽，避免回显的 token 落库）
        if (saveResponse && result != null) {
            operLog.setResponseResult(serializeMasked(result));
        }

        // 操作状态
        if (exception != null) {
            operLog.setStatus(1); // 失败
            operLog.setErrorMsg(exception.getMessage());
        } else {
            operLog.setStatus(0); // 成功
        }

        // 用户与租户：无租户则留空，由 recordLog 回退默认租户
        try {
            Long userId = SecurityUtils.getCurrentUserId();
            if (userId != null) {
                operLog.setUserId(userId);
                String username = SecurityUtils.getCurrentUsername();
                // 操作员绑定了员工 ⇒ 操作以员工名义留痕（userId 仍保留真实登录账号，便于追溯）
                if (employeeIdentityResolver != null) {
                    try {
                        String employeeName = employeeIdentityResolver.getEmployeeNameByUserId(userId);
                        if (employeeName != null && !employeeName.isBlank()) {
                            username = employeeName;
                        }
                    } catch (Exception e) {
                        log.debug("解析操作员绑定员工失败，按登录账号记录: userId={}", userId, e);
                    }
                }
                operLog.setUsername(username);
            }
            operLog.setTenantId(SecurityUtils.getCurrentTenantId());
        } catch (Exception e) {
            log.warn("获取当前用户信息失败", e);
        }

        // 异步保存
        sysOperLogService.recordLogAsync(operLog);
    }

    /**
     * 操作名：{@code @OperationLog.desc}（人工措辞最准）→ {@code @Operation.summary}
     * （swagger 覆盖率极高）→ {@code 类名#方法名}。
     *
     * <p>不能直接退化成 {@code method.getName()}：那会让审计日志变成一堆
     * save / create / update，等于没记。
     */
    private String resolveOperationName(OperationLog annotation, Method method) {
        if (annotation != null && !annotation.desc().isBlank()) {
            return annotation.desc();
        }
        Operation operation = AnnotatedElementUtils.findMergedAnnotation(method, Operation.class);
        if (operation != null && !operation.summary().isBlank()) {
            return operation.summary();
        }
        return method.getDeclaringClass().getSimpleName() + "#" + method.getName();
    }

    /** 模块：{@code @OperationLog.module} → 类上的 {@code @Tag.name} → 类简名 */
    private String resolveModule(OperationLog annotation, Method method) {
        if (annotation != null && !annotation.module().isBlank()) {
            return annotation.module();
        }
        Tag tag = AnnotatedElementUtils.findMergedAnnotation(method.getDeclaringClass(), Tag.class);
        if (tag != null && !tag.name().isBlank()) {
            return tag.name();
        }
        return method.getDeclaringClass().getSimpleName();
    }

    /**
     * 操作类型：{@code @OperationLog.type}（非 OTHER 时）→ 按 HTTP 方法推断。
     *
     * <p>POST 一律推断为 CREATE —— 它覆盖了绝大多数「新建」语义；登录/登出按路径特判
     * （登录审计是等保重点，不能混在 CREATE 里）。少数语义不符的 POST（如「分配角色」）
     * 应在方法上标注 {@code @OperationLog(type = "UPDATE")} 显式纠正。
     */
    private String resolveAction(OperationLog annotation, HttpServletRequest request) {
        if (annotation != null && !"OTHER".equals(annotation.type())) {
            return annotation.type();
        }
        String uri = request.getRequestURI();
        if (uri != null) {
            if (uri.endsWith("/login")) {
                return "LOGIN";
            }
            if (uri.endsWith("/logout")) {
                return "LOGOUT";
            }
        }
        switch (request.getMethod()) {
            case "POST":
                return "CREATE";
            case "PUT":
            case "PATCH":
                return "UPDATE";
            case "DELETE":
                return "DELETE";
            default:
                return "OTHER";
        }
    }

    /** 过滤掉不可（也不应）序列化的 Web 运行时参数后序列化并遮蔽 */
    private String serializeArgs(Object[] args) {
        List<Object> serializable = new ArrayList<>(args.length);
        for (Object arg : args) {
            if (arg == null || isNonSerializable(arg)) {
                continue;
            }
            serializable.add(arg);
        }
        if (serializable.isEmpty()) {
            return null;
        }
        return serializeMasked(serializable);
    }

    /** Servlet 请求/响应/会话、文件上传、流 —— 序列化它们要么报错、要么产出巨量无意义内容 */
    private boolean isNonSerializable(Object arg) {
        return arg instanceof ServletRequest
                || arg instanceof ServletResponse
                || arg instanceof HttpSession
                || arg instanceof MultipartFile
                || arg instanceof InputStream
                || arg instanceof OutputStream;
    }

    /** 转 JSON 树 → 遮蔽敏感字段 → 截断 */
    private String serializeMasked(Object value) {
        try {
            JsonNode node = objectMapper.valueToTree(value);
            maskSensitive(node);
            String json = objectMapper.writeValueAsString(node);
            if (json.length() > MAX_PARAM_LENGTH) {
                return json.substring(0, MAX_PARAM_LENGTH) + "...(截断)";
            }
            return json;
        } catch (Exception e) {
            log.warn("序列化操作日志内容失败", e);
            return null;
        }
    }

    /** 递归遮蔽对象/数组中的敏感字段（先收集键再改，避免遍历时修改） */
    private void maskSensitive(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            ObjectNode objectNode = (ObjectNode) node;
            List<String> keys = new ArrayList<>();
            objectNode.fieldNames().forEachRemaining(keys::add);
            for (String key : keys) {
                if (properties.isSensitiveKey(key)) {
                    objectNode.put(key, MASK);
                } else {
                    maskSensitive(objectNode.get(key));
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                maskSensitive(child);
            }
        }
    }
}
