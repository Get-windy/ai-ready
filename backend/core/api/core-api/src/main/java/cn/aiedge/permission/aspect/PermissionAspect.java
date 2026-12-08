package cn.aiedge.permission.aspect;

import cn.aiedge.permission.annotation.RequirePermission;
import cn.aiedge.permission.annotation.RequireRole;
import cn.aiedge.permission.exception.PermissionDeniedException;
import cn.aiedge.permission.service.PermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

/**
 * 权限验证切面
 * 拦截带有 @RequirePermission 或 @RequireRole 注解的方法进行权限验证
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Aspect
@Component
@Order(1)
@RequiredArgsConstructor
public class PermissionAspect {

    private final PermissionService permissionService;

    /**
     * 权限验证切面
     */
    @Around("@annotation(cn.aiedge.permission.annotation.RequirePermission) || " +
            "@within(cn.aiedge.permission.annotation.RequirePermission)")
    public Object checkPermission(ProceedingJoinPoint joinPoint) throws Throwable {
        RequirePermission annotation = resolveAnnotation(joinPoint, RequirePermission.class);
        if (annotation != null) {
            checkPermission(annotation);
        }
        
        return joinPoint.proceed();
    }

    /**
     * 角色验证切面
     */
    @Around("@annotation(cn.aiedge.permission.annotation.RequireRole) || " +
            "@within(cn.aiedge.permission.annotation.RequireRole)")
    public Object checkRole(ProceedingJoinPoint joinPoint) throws Throwable {
        RequireRole annotation = resolveAnnotation(joinPoint, RequireRole.class);
        if (annotation != null) {
            checkRole(annotation);
        }
        
        return joinPoint.proceed();
    }

    /**
     * 解析方法/类上的注解。
     *
     * <p>不能直接用 {@link Method#getAnnotation(Class)}：JDK 代理下 {@code signature.getMethod()}
     * 返回的是**接口方法**，而注解通常标在实现类方法上；此时取不到注解会**静默放行**。
     * 这里先用 {@link AopUtils#getMostSpecificMethod} 定位实现方法，再用
     * {@link AnnotatedElementUtils#findMergedAnnotation} 合并查找（与 Spring 自身的注解解析口径一致）。</p>
     */
    private <A extends java.lang.annotation.Annotation> A resolveAnnotation(
            ProceedingJoinPoint joinPoint, Class<A> annotationType) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Class<?> targetClass = joinPoint.getTarget() == null
                ? method.getDeclaringClass() : joinPoint.getTarget().getClass();
        Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);

        A annotation = AnnotatedElementUtils.findMergedAnnotation(specificMethod, annotationType);
        if (annotation == null) {
            // 注解可能标在接口方法上（签名方法即接口方法）
            annotation = AnnotatedElementUtils.findMergedAnnotation(method, annotationType);
        }
        if (annotation == null) {
            annotation = AnnotatedElementUtils.findMergedAnnotation(
                    method.getDeclaringClass(), annotationType);
        }
        if (annotation == null) {
            annotation = AnnotatedElementUtils.findMergedAnnotation(targetClass, annotationType);
        }
        return annotation;
    }

    /**
     * 检查权限
     */
    private void checkPermission(RequirePermission annotation) {
        String[] permissions = annotation.value();
        if (permissions.length == 0) {
            return;
        }

        // 超级管理员跳过检查（放在查询权限之前，避免无谓的权限加载）
        if (permissionService.isSuperAdmin()) {
            return;
        }

        // 获取当前用户权限
        Set<String> userPermissions = permissionService.getCurrentUserPermissions();

        // 根据逻辑关系验证
        boolean hasPermission;
        if (annotation.logical() == RequirePermission.Logical.AND) {
            hasPermission = Arrays.stream(permissions)
                    .allMatch(userPermissions::contains);
        } else {
            hasPermission = Arrays.stream(permissions)
                    .anyMatch(userPermissions::contains);
        }

        if (!hasPermission) {
            log.warn("权限不足，需要权限: {}, 用户权限: {}", 
                    Arrays.toString(permissions), userPermissions);
            throw new PermissionDeniedException(
                    "权限不足，需要权限: " + Arrays.toString(permissions));
        }
    }

    /**
     * 检查角色
     */
    private void checkRole(RequireRole annotation) {
        String[] roles = annotation.value();
        if (roles.length == 0) {
            return;
        }

        // 超级管理员跳过检查（放在查询角色之前，避免无谓的加载）
        if (permissionService.isSuperAdmin()) {
            return;
        }

        // 获取当前用户角色
        Set<String> userRoles = permissionService.getCurrentUserRoles();

        // 根据逻辑关系验证
        boolean hasRole;
        if (annotation.logical() == RequirePermission.Logical.AND) {
            hasRole = Arrays.stream(roles)
                    .allMatch(userRoles::contains);
        } else {
            hasRole = Arrays.stream(roles)
                    .anyMatch(userRoles::contains);
        }

        if (!hasRole) {
            log.warn("角色不足，需要角色: {}, 用户角色: {}", 
                    Arrays.toString(roles), userRoles);
            throw new PermissionDeniedException(
                    "角色不足，需要角色: " + Arrays.toString(roles));
        }
    }
}
