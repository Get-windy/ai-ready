package cn.aiedge.integration.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.mapper.SyncDataSourceConfigMapper;
import cn.aiedge.integration.service.SyncEngineLauncher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * 「清空同步数据」的两条硬约束（2026-10-15 用户裁定：租户可以清自己的同步数据）：
 *
 * <ol>
 *   <li><b>租户只能清自己那一份</b> —— 引擎只认请求体里的 {@code tenant_ids}、不知道调用者是谁，
 *       前端"永远带当前租户"挡不住改包的请求；一个租户传别人的租户号就能抹掉对方全部业务数据
 *       （不可逆）。所以收敛必须在服务端：非平台超管**忽略传入值、强制会话租户**，
 *       传了别人的直接拒。</li>
 *   <li><b>发给引擎的键名必须是下划线</b> —— 引擎（Python）读 {@code dry_run} /
 *       {@code tenant_ids} / {@code bill_types}，而前端发的是驼峰。原实现原样透传 ⇒
 *       {@code tenant_ids} 永远为空 ⇒ 引擎按「租户必填」直接 400（用户实报的 403 修完后
 *       紧接着就会撞上这个）。</li>
 * </ol>
 *
 * <p>用**本地 HttpServer 当假引擎**：只有真的把请求发出去、再看引擎收到什么，
 * 才能同时钉死"租户被收敛"和"键名被翻译"这两件在代码里看不见的事。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SyncPurgeTenantGuardTest {

    private static final long SESSION_TENANT = 2104228493089542145L;
    private static final long OTHER_TENANT = 1900000000000000001L;

    @Mock
    private SyncDataSourceConfigMapper configMapper;
    @Mock
    private SyncEngineLauncher engineLauncher;

    private HttpServer fakeEngine;
    private final List<Map<String, Object>> received = new ArrayList<>();
    private final ObjectMapper mapper = new ObjectMapper();

    private SyncConfigServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        fakeEngine = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fakeEngine.createContext("/api/sync/purge", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(mapper.readValue(body, Map.class));
            byte[] resp = "{\"success\":true,\"dryRun\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        fakeEngine.start();

        // 引擎按需启停：清库前会 ensureRunning，本测试默认引擎可用（不可用那条路另一个用例覆盖）
        when(engineLauncher.ensureRunning()).thenReturn(true);

        // 新增的审计/漂移/用户 Mapper 与清库路径无关，测试里传 null 即可
        service = new SyncConfigServiceImpl(configMapper, engineLauncher, null, null, null);
        ReflectionTestUtils.setField(service, "syncEngineApiUrl",
                "http://127.0.0.1:" + fakeEngine.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        fakeEngine.stop(0);
    }

    /** 以「某租户 + 是否平台超管」的身份跑一段代码 */
    private <T> T as(long tenantId, boolean exempt, Supplier<T> body) {
        try (MockedStatic<MyBatisPlusConfig> mocked = mockStatic(MyBatisPlusConfig.class)) {
            mocked.when(MyBatisPlusConfig::getCurrentTenantIdValue).thenReturn(tenantId);
            mocked.when(MyBatisPlusConfig::isTenantScopeExempt).thenReturn(exempt);
            return body.get();
        }
    }

    @Test
    @DisplayName("非平台超管不传租户号：强制收敛到会话租户（前端漏传也不越界）")
    void tenantIsForcedToSessionTenant() {
        as(SESSION_TENANT, false, () -> service.purgeSyncData(Map.of()));

        assertEquals(1, received.size(), "请求应已发给引擎");
        assertEquals(List.of(SESSION_TENANT), received.get(0).get("tenant_ids"));
        assertEquals(Boolean.TRUE, received.get(0).get("dry_run"), "默认必须是预览，不能默认真删");
    }

    @Test
    @DisplayName("非平台超管传别人的租户号：直接拒，且请求根本没发出去")
    void foreignTenantIsRejectedBeforeCallingEngine() {
        as(SESSION_TENANT, false, () -> {
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.purgeSyncData(Map.of("tenantIds", List.of(OTHER_TENANT))));
            assertTrue(ex.getMessage().contains("只能清空本租户"), ex.getMessage());
            return null;
        });
        assertEquals(0, received.size(), "越权请求不该到达引擎");
    }

    @Test
    @DisplayName("前端的驼峰键被翻译成引擎要的下划线键（否则 tenant_ids 为空、引擎 400）")
    void camelCaseKeysAreTranslatedForEngine() {
        as(SESSION_TENANT, false, () -> service.purgeSyncData(Map.of(
                "scope", "all",
                "dryRun", false,
                "confirm", "PURGE",
                "tenantIds", List.of(String.valueOf(SESSION_TENANT)))));

        Map<String, Object> got = received.get(0);
        assertEquals(List.of(SESSION_TENANT), got.get("tenant_ids"), "租户号必须落到下划线键上");
        assertEquals(Boolean.FALSE, got.get("dry_run"), "dryRun=false 必须翻译成 dry_run=false，否则永远只预览不执行");
        assertEquals("all", got.get("scope"));
        assertEquals("PURGE", got.get("confirm"));
        assertNull(got.get("tenantIds"), "不该把驼峰键原样转发给引擎");
        assertNull(got.get("dryRun"));
    }

    @Test
    @DisplayName("租户号按字符串解析（雪花号经 JSON number 会被 JS 截断）")
    void tenantIdParsedAsString() {
        as(SESSION_TENANT, false, () -> service.purgeSyncData(Map.of(
                "tenantIds", List.of(String.valueOf(SESSION_TENANT)))));

        assertEquals(List.of(SESSION_TENANT), received.get(0).get("tenant_ids"));
    }

    @Test
    @DisplayName("平台超管：可指定任意租户；但不指定就要报错，绝不「清全部」")
    void platformAdminMayTargetAnyTenantButMustSpecify() {
        as(1L, true, () -> service.purgeSyncData(Map.of("tenantIds", List.of(OTHER_TENANT))));
        assertEquals(List.of(OTHER_TENANT), received.get(0).get("tenant_ids"));

        as(1L, true, () -> assertThrows(BusinessException.class, () -> service.purgeSyncData(Map.of())));
    }

    @Test
    @DisplayName("租户号格式不对：报错而不是当成 0 去清")
    void malformedTenantIdIsRejected() {
        as(SESSION_TENANT, false, () -> assertThrows(BusinessException.class,
                () -> service.purgeSyncData(Map.of("tenantIds", List.of("not-a-number")))));
        assertEquals(0, received.size());
    }

    @Test
    @DisplayName("引擎不在：如实返回不可用（并已尝试热启动），不假装成功")
    void unavailableEngineFailsLoudly() {
        when(engineLauncher.ensureRunning()).thenReturn(false);

        Map<String, Object> res = as(SESSION_TENANT, false,
                () -> service.purgeSyncData(Map.of("scope", "all")));

        assertEquals(Boolean.FALSE, res.get("success"));
        assertTrue(String.valueOf(res.get("message")).contains("不可用"), res.toString());
        assertEquals(0, received.size());
    }

    @Test
    @DisplayName("越权检查先于引擎启动：引擎不在时也不能借「反正也清不了」绕过租户校验")
    void tenantGuardRunsBeforeEngineStart() {
        when(engineLauncher.ensureRunning()).thenReturn(false);

        as(SESSION_TENANT, false, () -> assertThrows(BusinessException.class,
                () -> service.purgeSyncData(Map.of("tenantIds", List.of(OTHER_TENANT)))));
        assertEquals(0, received.size());
    }
}
