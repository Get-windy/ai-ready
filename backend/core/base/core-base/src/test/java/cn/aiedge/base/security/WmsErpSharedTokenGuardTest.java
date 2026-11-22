package cn.aiedge.base.security;

import cn.aiedge.base.config.SaTokenConfig;
import cn.aiedge.base.config.SecurityInterceptor;
import cn.dev33.satoken.interceptor.SaInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.stereotype.Component;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `/api/wms/erp/**` 准入不变量守卫（待办 #32 收尾）。
 *
 * <p><b>被锁住的不变量</b>：「白名单 <b>不等于</b> 匿名可达」。`SaTokenConfig` 把
 * `/api/wms/erp/**` 放进两处 {@code excludePathPatterns}，只为放行<b>可达性</b>——
 * 该链路上游是无会话的机器调用（ERP），Sa-Token 那两道对它本就不适用；
 * 真正的准入<b>唯一</b>由 {@code WmsErpSharedTokenInterceptor} 承担
 * （必须携带 {@code X-WMS-ERP-Token}，与环境变量 {@code WMS_ERP_SHARED_TOKEN} 常量时间比对）。
 *
 * <p><b>为什么需要这条守卫</b>：本仓已经发生过一次「摘门」——{@code wms_event_outbox}
 * 派发器被整段移除、文档没跟上、且没有任何东西报警。这里的两处改动都<b>不会</b>编译失败、
 * 也不会让既有功能报错，却会把端点悄悄变成匿名可写：
 * <ul>
 *   <li>把拦截器从 {@code WmsErpSharedTokenWebConfig} 摘掉（或删掉 {@code @Component}）；</li>
 *   <li>把 `/api/wms/erp/**` 从 {@code SaTokenConfig} 白名单里删掉
 *       （纯 M2M 调用方在 order=0/1 就被 401，令牌门永远够不着）。</li>
 * </ul>
 *
 * <p><b>断言构成</b>：1-3 是行为断言（对 {@code POST /api/wms/erp/sale-order}，匿名 = 不带
 * {@code Authorization}）；4-5 是静态断言（不起服务）。四条失败路径各由不同断言兜底：
 * 拦截器逻辑被改坏 → 1/2/3 红；WebConfig 不再挂它 → 静态⑤红；组件扫描扫不到它 → 静态⑤红；
 * 白名单被删（任一 order） → 静态④红。
 *
 * <p><b>harness 选择（为什么是 standalone MockMvc，而非 @SpringBootTest）</b>：
 * <ul>
 *   <li>本类所在模块 core-base 已有 spring-boot-starter-test / Mockito / spring-test，
 *       且既有 {@code TenantScopeGuardTest} 走的就是「不依赖 Web 上下文」的轻量范式；</li>
 *   <li>{@code ErpIntegrationController} 在 wms 模块（core-base 不能反向依赖），且其构造依赖
 *       4 个业务 Service；起真上下文要连库/Redis，属本仓默认被 {@code @Tag("integration")}
 *       排除的范畴。故行为断言用 {@code standaloneSetup} 挂一个映射到同路径的桩控制器，
 *       再挂<b>真实</b>的 {@code WmsErpSharedTokenInterceptor}——走的是真实 MVC 分派链
 *       （HandlerExecutionChain → preHandle → 真实 401 响应体），只把宿主换成桩；</li>
 *   <li>白名单与装配无法用 standalone MockMvc 表达（Spring 6.1 的 MockMvc builder 会丢弃
 *       excludePathPatterns），故这两处改为对<b>真实配置类</b>调用 {@code addInterceptors()}
 *       后反射读取注册结果——仍然是在跑真代码，且不需要起服务。</li>
 * </ul>
 *
 * <p>类名由 {@code WmsErpSharedTokenInterceptor} 类注释引用，勿改。
 */
class WmsErpSharedTokenGuardTest {

    /** 被守卫的写端点（真实映射见 ErpIntegrationController#receiveSaleOrder）。 */
    private static final String GUARDED_PATH = "/api/wms/erp/sale-order";

    /** SaTokenConfig 两处白名单里的路径模式。 */
    private static final String WHITELIST_PATTERN = "/api/wms/erp/**";

    /** 桩控制器命中后回写的标记；出现它 = 请求真的穿过了令牌门。 */
    private static final String STUB_MARKER = "stub-reached-business-layer";

    // ────────────────────────── 行为断言 1-3 ──────────────────────────

    @Test
    @DisplayName("行为①：匿名且不带 X-WMS-ERP-Token → 必须 401")
    void anonymousWithoutTokenIsUnauthorized() throws Exception {
        // 断言「401 且没到业务层」：status 证明门拒了，marker 缺席证明不是被别的东西放行后又被拒
        mockMvcWithRealGuard()
                .perform(post(GUARDED_PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(not(containsString(STUB_MARKER))));
    }

    @Test
    @DisplayName("行为②：匿名且令牌错误 → 必须 401")
    void anonymousWithWrongTokenIsUnauthorized() throws Exception {
        mockMvcWithRealGuard()
                .perform(post(GUARDED_PATH)
                        .header(WmsErpSharedTokenInterceptor.HEADER_NAME, "definitely-not-the-shared-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(not(containsString(STUB_MARKER))));
    }

    @Test
    @DisplayName("行为③：匿名但令牌正确 → 放行进业务层（非 401）")
    void anonymousWithCorrectTokenReachesBusinessLayer() throws Exception {
        // 桩控制器返回固定串，能读到该串即证明请求穿过了令牌门、进入了业务层
        mockMvcWithRealGuard()
                .perform(post(GUARDED_PATH)
                        .header(WmsErpSharedTokenInterceptor.HEADER_NAME,
                                WmsErpSharedTokenInterceptor.DEV_DEFAULT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(STUB_MARKER)));
    }

    // ────────────────────────── 静态断言 4 ──────────────────────────

    @Test
    @DisplayName("静态④：SaTokenConfig 两处白名单仍放行 /api/wms/erp/**（任一 order 被删即红）")
    void saTokenWhitelistStillOpensReachabilityOnBothLayers() {
        SaTokenConfig config = new SaTokenConfig(mock(StpInterfaceImpl.class),
                new TenantHeaderInterceptor(), new PrincipalDomainInterceptor());
        InterceptorRegistry registry = new InterceptorRegistry();
        config.addInterceptors(registry);

        List<MappedInterceptor> registered = mappedInterceptorsOf(registry);

        assertTrue(excludesPath(registered, SecurityInterceptor.class),
                "SaTokenConfig order=0（SecurityInterceptor）的白名单里没有 " + WHITELIST_PATTERN
                        + " —— 纯 M2M 调用方会在 order=0 就被 401，共享令牌门根本够不着。");
        assertTrue(excludesPath(registered, SaInterceptor.class),
                "SaTokenConfig order=1（SaInterceptor）的白名单里没有 " + WHITELIST_PATTERN
                        + " —— 登录校验会先于令牌门拒绝无会话的 ERP 调用。");
    }

    // ────────────────────────── 静态断言 5 ──────────────────────────

    @Test
    @DisplayName("静态⑤：拦截器仍可被组件扫描注册为 bean，且类型是 HandlerInterceptor")
    void interceptorIsStillScannedAsComponent() {
        Set<String> candidates = scanComponents("cn.aiedge.base.security");

        assertTrue(candidates.contains(WmsErpSharedTokenInterceptor.class.getName()),
                "组件扫描在 cn.aiedge.base.security 下找不到 WmsErpSharedTokenInterceptor"
                        + "（@Component 被摘掉？摘掉即等于把 /api/wms/erp/** 变成匿名可写）。");
        assertTrue(candidates.contains(WmsErpSharedTokenWebConfig.class.getName()),
                "组件扫描找不到 WmsErpSharedTokenWebConfig（@Configuration 被摘掉？）。");
        assertTrue(HandlerInterceptor.class.isAssignableFrom(WmsErpSharedTokenInterceptor.class),
                "WmsErpSharedTokenInterceptor 必须实现 HandlerInterceptor，否则装配不上。");
    }

    @Test
    @DisplayName("静态⑤：容器内可按类型取到该 bean（存在性 + 类名/类型断言）")
    void interceptorIsResolvableAsBeanInContainer() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(WmsErpSharedTokenInterceptor.class, WmsErpSharedTokenWebConfig.class);
            context.refresh();

            WmsErpSharedTokenInterceptor bean = context.getBean(WmsErpSharedTokenInterceptor.class);
            assertNotNull(bean, "容器里没有 WmsErpSharedTokenInterceptor 这个 bean");
            assertEquals(WmsErpSharedTokenInterceptor.class, bean.getClass());
            assertNotNull(context.getBean(WmsErpSharedTokenWebConfig.class),
                    "WmsErpSharedTokenWebConfig 无法装配 —— 说明令牌门没被挂上");
        }
    }

    @Test
    @DisplayName("静态⑤：WmsErpSharedTokenWebConfig 仍把拦截器挂到 /api/wms/erp/**，order=3")
    void webConfigStillRegistersInterceptorOnGuardedPath() {
        WmsErpSharedTokenInterceptor interceptor = new WmsErpSharedTokenInterceptor(
                new MockEnvironment(), WmsErpSharedTokenInterceptor.DEV_DEFAULT_TOKEN);
        WmsErpSharedTokenWebConfig webConfig = new WmsErpSharedTokenWebConfig(interceptor);

        InterceptorRegistry registry = new InterceptorRegistry();
        webConfig.addInterceptors(registry);

        List<MappedInterceptor> registered = mappedInterceptorsOf(registry);
        assertEquals(1, registered.size(),
                "WmsErpSharedTokenWebConfig 应当只注册一个拦截器（只为 /api/wms/erp/** 服务）");

        MappedInterceptor only = registered.get(0);
        assertSame(interceptor, only.getInterceptor());
        assertNotNull(only.getIncludePathPatterns(), "拦截器没有挂任何路径 —— 等于没挂门");
        assertTrue(List.of(only.getIncludePathPatterns()).contains(WHITELIST_PATTERN),
                "拦截器挂的路径不含 " + WHITELIST_PATTERN + "，实际为 "
                        + List.of(only.getIncludePathPatterns()));

        // order 未被 MappedInterceptor 暴露，只能回读注册项的私有字段；本仓 0/1/2 已被
        // SecurityInterceptor / Sa-Token / 租户头占用，令牌门取 3。
        List<InterceptorRegistration> raw = rawRegistrationsOf(registry);
        assertEquals(1, raw.size());
        assertEquals(3, ((Integer) ReflectionTestUtils.getField(raw.get(0), "order")).intValue(),
                "令牌门的 order 必须是 3（0/1/2 已被占用，改号会与既有门错序）");
    }

    // ────────────────────────── 内部实现 ──────────────────────────

    /**
     * 真实令牌门 + 桩控制器的 standalone MockMvc。
     *
     * <p>用 {@link MockEnvironment}（无 prod profile）+ 显式令牌：非生产分支，不触发
     * 「prod 缺配置拒绝启动」，也不需要真的注入环境变量。</p>
     */
    private static MockMvc mockMvcWithRealGuard() {
        WmsErpSharedTokenInterceptor interceptor = new WmsErpSharedTokenInterceptor(
                new MockEnvironment(), WmsErpSharedTokenInterceptor.DEV_DEFAULT_TOKEN);
        return MockMvcBuilders.standaloneSetup(new StubErpEndpoint())
                .addInterceptors(interceptor)
                .build();
    }

    /**
     * 把配置类真实注册出来的拦截器取出来。
     *
     * <p>{@code InterceptorRegistry#getInterceptors()} 是 protected（Spring 6.1 未公开），
     * 且它返回的元素对设置了路径模式的注册项是 {@link MappedInterceptor}（其公开方法可读
     * include/exclude 模式与委托拦截器），未设模式的注册项则是裸拦截器，这里只收前者。</p>
     */
    private static List<MappedInterceptor> mappedInterceptorsOf(InterceptorRegistry registry) {
        Object raw = ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        assertNotNull(raw, "反射调用 InterceptorRegistry#getInterceptors() 失败");
        return ((List<?>) raw).stream()
                .filter(MappedInterceptor.class::isInstance)
                .map(MappedInterceptor.class::cast)
                .collect(Collectors.toList());
    }

    /** 读注册项原始列表（用于取 MappedInterceptor 不暴露的 order）。 */
    @SuppressWarnings("unchecked")
    private static List<InterceptorRegistration> rawRegistrationsOf(InterceptorRegistry registry) {
        Object raw = ReflectionTestUtils.getField(registry, "registrations");
        assertNotNull(raw, "读取 InterceptorRegistry.registrations 字段失败（Spring 版本变化？）");
        return (List<InterceptorRegistration>) raw;
    }

    /** 是否存在某个委托类型的注册项，其白名单（excludePathPatterns）包含被守卫路径。 */
    private static boolean excludesPath(List<MappedInterceptor> registered, Class<?> interceptorType) {
        for (MappedInterceptor mapped : registered) {
            if (!interceptorType.isInstance(mapped.getInterceptor())) {
                continue;
            }
            String[] exclude = mapped.getExcludePathPatterns();
            if (exclude != null && List.of(exclude).contains(WHITELIST_PATTERN)) {
                return true;
            }
        }
        return false;
    }

    /** 扫描某包下被 {@code @Component}（含元注解，如 {@code @Configuration}）标注的类名。 */
    private static Set<String> scanComponents(String basePackage) {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        return scanner.findCandidateComponents(basePackage).stream()
                .map(BeanDefinition::getBeanClassName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * 桩控制器：只负责暴露被守卫的路径。
     *
     * <p>真实 {@code ErpIntegrationController} 在 wms 模块、且依赖 4 个业务 Service；
     * core-base 不能反向依赖 wms，故这里只复制其路径。行为断言关心的是「请求能不能穿过令牌门
     * 抵达业务层」，不是业务层做了什么。</p>
     */
    @RestController
    static class StubErpEndpoint {

        @PostMapping(GUARDED_PATH)
        public String receiveSaleOrder() {
            return "stub-reached-business-layer";
        }
    }
}
