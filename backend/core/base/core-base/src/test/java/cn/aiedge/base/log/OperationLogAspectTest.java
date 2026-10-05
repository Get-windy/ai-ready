package cn.aiedge.base.log;

import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.log.aspect.OperationLogAspect;
import cn.aiedge.base.log.config.OperationLogProperties;
import cn.aiedge.base.service.SysOperLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.aspectj.AspectJExpressionPointcut;
import org.springframework.web.bind.annotation.RestController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 操作日志自动留痕切面的行为测试（待办 #39）
 *
 * <p>覆盖三条防噪规则与参数遮蔽 —— 这几点是「自动留痕」能安全上线的前提：
 * 一旦规则失效，日志量会失控；一旦遮蔽失效，明文口令 / authKey 会写进 sys_oper_log。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
class OperationLogAspectTest {

    private SysOperLogService sysOperLogService;
    private OperationLogAspect aspect;
    private HttpServletRequest request;

    @BeforeEach
    void setUp() {
        sysOperLogService = mock(SysOperLogService.class);
        aspect = new OperationLogAspect(sysOperLogService, new ObjectMapper(), new OperationLogProperties());

        request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/user");
        when(request.getMethod()).thenReturn("POST");
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** 规则①：GET 等只读请求不记 */
    @Test
    void readRequest_shouldNotRecord() throws Throwable {
        when(request.getMethod()).thenReturn("GET");

        aspect.around(joinPointFor("create", new Class[]{CreateReq.class}, new Object[]{new CreateReq()}));

        verify(sysOperLogService, never()).recordLogAsync(any());
    }

    /** 规则②：无 HTTP 上下文（定时任务 / 内部调用）不记 */
    @Test
    void noRequestContext_shouldNotRecord() throws Throwable {
        RequestContextHolder.resetRequestAttributes();

        aspect.around(joinPointFor("create", new Class[]{CreateReq.class}, new Object[]{new CreateReq()}));

        verify(sysOperLogService, never()).recordLogAsync(any());
    }

    /** 规则③：排除清单（打印客户端心跳）不记 */
    @Test
    void excludedPath_shouldNotRecord() throws Throwable {
        when(request.getRequestURI()).thenReturn("/api/v2/print/client/heartbeat");

        aspect.around(joinPointFor("create", new Class[]{CreateReq.class}, new Object[]{new CreateReq()}));

        verify(sysOperLogService, never()).recordLogAsync(any());
    }

    /** 写操作应记录，且操作名取 @Operation.summary、口令被遮蔽 */
    @Test
    void writeRequest_shouldRecord_andMaskSecret() throws Throwable {
        aspect.around(joinPointFor("create", new Class[]{CreateReq.class}, new Object[]{new CreateReq()}));

        SysOperLog log = captured();
        assertEquals("POST", log.getRequestMethod());
        assertEquals("/api/user", log.getRequestUrl());
        assertEquals("CREATE", log.getAction());
        assertEquals("创建订单", log.getMethod(), "操作名应取 @Operation.summary");
        assertNotNull(log.getRequestParams(), "写操作应记录请求参数");
        assertTrue(log.getRequestParams().contains("***"), "口令应被遮蔽: " + log.getRequestParams());
        assertFalse(log.getRequestParams().contains("secret123"), "明文口令不得落库");
        assertEquals(0, log.getStatus());
    }

    /** @OperationLog 是覆盖点：desc / module / type 优先于自动推断值 */
    @Test
    void annotationOverridesAutoResolvedValues() throws Throwable {
        aspect.around(joinPointFor("update", new Class[]{CreateReq.class}, new Object[]{new CreateReq()}));

        SysOperLog log = captured();
        assertEquals("订单管理", log.getModule(), "@OperationLog.module 应覆盖 @Tag");
        assertEquals("UPDATE", log.getAction(), "@OperationLog.type 应覆盖按 HTTP 方法的推断");
        assertEquals("调整订单收货信息", log.getMethod(), "@OperationLog.desc 应优先于 @Operation.summary");
    }

    /**
     * 切点表达式必须可解析，且准确匹配 @RestController —— 这是「自动留痕」真正生效的前提。
     * 若表达式写错（拼错全限定名 / 用了 Spring AOP 不支持的写法），切面会**静默不生效**：
     * 编译与单测都过得去，但生产上一条日志都不记。
     */
    @Test
    void pointcutExpression_matchesRestControllerOnly() throws Exception {
        AspectJExpressionPointcut pointcut = new AspectJExpressionPointcut();
        pointcut.setExpression("@within(org.springframework.web.bind.annotation.RestController)");

        assertTrue(pointcut.matches(RestFixture.class.getMethod("create", CreateReq.class), RestFixture.class),
                "应匹配 @RestController 的方法");
        assertFalse(pointcut.matches(FakeController.class.getMethod("create", CreateReq.class), FakeController.class),
                "不应匹配未标注 @RestController 的普通类");
    }

    @RestController
    static class RestFixture {
        public void create(CreateReq req) {
        }
    }

    private SysOperLog captured() {
        ArgumentCaptor<SysOperLog> captor = ArgumentCaptor.forClass(SysOperLog.class);
        verify(sysOperLogService).recordLogAsync(captor.capture());
        return captor.getValue();
    }

    private ProceedingJoinPoint joinPointFor(String methodName, Class<?>[] paramTypes, Object[] args) throws Throwable {
        ProceedingJoinPoint point = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(point.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(FakeController.class.getMethod(methodName, paramTypes));
        when(point.getArgs()).thenReturn(args);
        when(point.proceed()).thenReturn(null);
        return point;
    }

    /** 请求体夹具：含一个必须被遮蔽的口令字段 */
    static class CreateReq {
        private final String username = "alice";
        private final String password = "secret123";

        public String getUsername() {
            return username;
        }

        public String getPassword() {
            return password;
        }
    }

    /** 夹具控制器：只提供 method 元数据，不参与 Spring 织入 */
    static class FakeController {

        @Operation(summary = "创建订单")
        public void create(CreateReq req) {
        }

        @Operation(summary = "更新订单")
        @OperationLog(module = "订单管理", type = "UPDATE", desc = "调整订单收货信息")
        public void update(CreateReq req) {
        }
    }
}
