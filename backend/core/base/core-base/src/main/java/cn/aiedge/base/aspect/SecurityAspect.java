package cn.aiedge.base.aspect;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.utils.ClientIpUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Slf4j
@Aspect
@Component
public class SecurityAspect {

    @Autowired(required = false)
    private RedisTemplate<String, Object> redisTemplate;

    private static final Pattern SQL_INJECTION_PATTERN = Pattern.compile(
        "(?i)(\\b(select|insert|update|delete|drop|truncate|union|exec|execute)\\b|\\bscript\\b|\\balert\\b)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern XSS_PATTERN = Pattern.compile(
        "(?i)(<script[^>]*>|javascript:|\\bon\\w+\\s*=|alert\\(|confirm\\(|prompt\\()",
        Pattern.CASE_INSENSITIVE
    );

    private static final int RATE_LIMIT_REQUESTS = 120;
    private static final int RATE_LIMIT_WINDOW_SECONDS = 60;
    private static final int RATE_LIMIT_GLOBAL_REQUESTS = 300;

    @Pointcut("@within(org.springframework.web.bind.annotation.RestController)")
    public void controllerMethods() {}

    @Around("controllerMethods()")
    public Object aroundController(ProceedingJoinPoint joinPoint) throws Throwable {
        HttpServletRequest request = getCurrentRequest();
        if (request == null) {
            return joinPoint.proceed();
        }

        String clientIp = ClientIpUtils.getClientIp(request);
        String requestUri = request.getRequestURI();
        String requestMethod = request.getMethod();

        try {
            if (redisTemplate != null) {
                checkRateLimit(clientIp, requestUri);
            }
            checkSqlInjection(joinPoint.getArgs());
            checkXssAttack(joinPoint.getArgs());

            if (isSensitiveOperation(requestUri, requestMethod)) {
                logSensitiveOperation(request, joinPoint);
            }

            Object result = joinPoint.proceed();
            log.debug("请求处理成功: {} {} from {}", requestMethod, requestUri, clientIp);
            return result;

        } catch (BusinessException e) {
            log.warn("安全检查拦截: {} {} from {} - {}", requestMethod, requestUri, clientIp, e.getMessage());
            throw e;
        } catch (Exception e) {
            if (isExpectedRequestException(e)) {
                // 鉴权失败与客户端提前断开都是预期控制流，由全局异常处理器映射状态码。
                // 2026-11-18 日志实测：一次并发登录把 401 和断连刷成 17 条 ERROR 堆栈。
                log.debug("请求提前结束: {} {} - {}", requestMethod, requestUri, e.getMessage());
            } else {
                log.error("安全检查异常: {} {} from {}", requestMethod, requestUri, clientIp, e);
            }
            throw e;
        }
    }

    /**
     * 预期内的控制流异常：权限/登录失败、客户端在响应写出前断开。
     *
     * <p>这些异常仍要原样抛给全局异常处理器决定 HTTP 状态码，只是不该在切面里
     * 以 ERROR + 堆栈记一遍。</p>
     */
    private static boolean isExpectedRequestException(Throwable error) {
        for (Throwable cursor = error; cursor != null; cursor = cursor.getCause()) {
            if (cursor instanceof cn.dev33.satoken.exception.NotLoginException
                    || cursor instanceof cn.dev33.satoken.exception.NotPermissionException
                    || cursor instanceof cn.dev33.satoken.exception.NotRoleException) {
                return true;
            }
            String name = cursor.getClass().getName();
            if ("org.springframework.web.context.request.async.AsyncRequestNotUsableException".equals(name)
                    || "org.apache.catalina.connector.ClientAbortException".equals(name)
                    // 集成 API 的鉴权/参数失败属于客户端预期错误（如外部调用方凭据错误），
                    // 不应在切面里刷 ERROR + 堆栈；仍原样抛给全局异常处理器。
                    || "cn.aiedge.integration.ai.IntegrationApiException".equals(name)) {
                return true;
            }
        }
        return false;
    }

    private void checkRateLimit(String clientIp, String requestUri) {
        if (redisTemplate == null) return;
        
        String rateKey = String.format("rate:limit:%s:%s", clientIp, requestUri);
        String globalRateKey = String.format("rate:limit:%s:global", clientIp);

        Long currentCount = redisTemplate.opsForValue().increment(rateKey);
        if (currentCount != null && currentCount == 1) {
            redisTemplate.expire(rateKey, RATE_LIMIT_WINDOW_SECONDS, TimeUnit.SECONDS);
        }

        Long globalCount = redisTemplate.opsForValue().increment(globalRateKey);
        if (globalCount != null && globalCount == 1) {
            redisTemplate.expire(globalRateKey, RATE_LIMIT_WINDOW_SECONDS, TimeUnit.SECONDS);
        }

        if (currentCount != null && currentCount > RATE_LIMIT_REQUESTS) {
            throw new BusinessException(429, "请求过于频繁，请稍后再试");
        }

        if (globalCount != null && globalCount > RATE_LIMIT_GLOBAL_REQUESTS) {
            throw new BusinessException(429, "全局请求过于频繁，请稍后再试");
        }
    }

    private void checkSqlInjection(Object[] args) {
        if (args == null) return;
        for (Object arg : args) {
            if (arg == null) continue;
            // 只检查字符串类型参数，跳过DTO对象（避免toString()误报）
            if (!(arg instanceof String)) continue;
            if (SQL_INJECTION_PATTERN.matcher((String) arg).find()) {
                log.warn("检测到SQL注入攻击: {}", arg);
                throw new BusinessException(400, "请求参数包含非法字符");
            }
        }
    }

    private void checkXssAttack(Object[] args) {
        if (args == null) return;
        for (Object arg : args) {
            if (arg == null) continue;
            // 只检查字符串类型参数，跳过DTO对象（避免toString()误报）
            if (!(arg instanceof String)) continue;
            if (XSS_PATTERN.matcher((String) arg).find()) {
                log.warn("检测到XSS攻击: {}", arg);
                throw new BusinessException(400, "请求参数包含非法脚本");
            }
        }
    }

    private boolean isSensitiveOperation(String requestUri, String requestMethod) {
        if ("DELETE".equals(requestMethod)) return true;
        String[] sensitivePatterns = {"/password", "/reset", "/assign", "/permission", "/role"};
        for (String pattern : sensitivePatterns) {
            if (requestUri.contains(pattern)) return true;
        }
        return false;
    }

    private void logSensitiveOperation(HttpServletRequest request, ProceedingJoinPoint joinPoint) {
        try {
            String clientIp = ClientIpUtils.getClientIp(request);
            String requestUri = request.getRequestURI();
            String requestMethod = request.getMethod();
            log.info("敏感操作审计: method={}, uri={}, ip={}", requestMethod, requestUri, clientIp);
        } catch (Exception e) {
            log.error("记录敏感操作日志失败", e);
        }
    }

    private HttpServletRequest getCurrentRequest() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attributes != null ? attributes.getRequest() : null;
    }

}