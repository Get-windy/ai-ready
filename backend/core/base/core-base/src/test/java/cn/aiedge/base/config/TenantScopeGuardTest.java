package cn.aiedge.base.config;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * 「平台超管未选定租户」判定的单测（2026-10-02）。
 *
 * <p>这个判定是 {@code AiReadyTenantLineInnerInterceptor#processInsert} 表级写入守卫的**唯一依据**：
 * 超管未选定活动租户时，{@code getCurrentTenantIdValue()} 会回退到它的会话租户（admin 是 tenant 1），
 * 若不拦，业务数据会**静默写进平台租户**。所以这里把四种组合钉住。</p>
 *
 * <p>用 {@code mockStatic(StpUtil)} + 伪 {@code SaSession}：不依赖 Web 上下文，
 * 也不需要真的登录（与 {@code SysRoleServiceTest} 里 mockStatic(StpUtil) 的用法一致）。</p>
 */
class TenantScopeGuardTest {

    /** 造一个「已登录 + 超管标记」的会话，返回静态 mock 供调用方关闭 */
    private static MockedStatic<StpUtil> loggedInSession(Object exemptFlag, Object activeTenantId) {
        SaSession session = mock(SaSession.class);
        when(session.get("tenantScopeExempt")).thenReturn(exemptFlag);
        when(session.get("activeTenantId")).thenReturn(activeTenantId);
        MockedStatic<StpUtil> mocked = mockStatic(StpUtil.class);
        mocked.when(StpUtil::isLogin).thenReturn(true);
        mocked.when(StpUtil::getSession).thenReturn(session);
        return mocked;
    }

    @Test
    @DisplayName("未登录：不算「超管未选定租户」（登录链路/调度线程不能被守卫拦住）")
    void notLoggedInIsNotGuarded() {
        try (MockedStatic<StpUtil> mocked = mockStatic(StpUtil.class)) {
            mocked.when(StpUtil::isLogin).thenReturn(false);
            assertFalse(MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant());
        }
    }

    @Test
    @DisplayName("已登录但不是超管：不算（普通用户本来就只有会话租户）")
    void normalUserIsNotGuarded() {
        try (MockedStatic<StpUtil> mocked = loggedInSession(Boolean.FALSE, null)) {
            assertFalse(MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant());
        }
    }

    @Test
    @DisplayName("超管 + 未选活动租户 + 无临时租户 ⇒ 命中守卫（这才是要拦的那种写入）")
    void platformAdminWithoutSelectionIsGuarded() {
        try (MockedStatic<StpUtil> mocked = loggedInSession(Boolean.TRUE, null)) {
            assertTrue(MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant());
        }
    }

    @Test
    @DisplayName("超管 + 已选定活动租户 ⇒ 不拦（那是明确的跨租户操作意图）")
    void platformAdminWithSelectionIsNotGuarded() {
        try (MockedStatic<StpUtil> mocked = loggedInSession(Boolean.TRUE, 2104228493089542145L)) {
            assertFalse(MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant());
        }
    }

    @Test
    @DisplayName("超管 + 设了临时租户（租户开通/审批回调等流程）⇒ 不拦")
    void platformAdminWithTempTenantIsNotGuarded() {
        try (MockedStatic<StpUtil> mocked = loggedInSession(Boolean.TRUE, null)) {
            MyBatisPlusConfig.setTempTenantId(1L);
            try {
                assertFalse(MyBatisPlusConfig.isPlatformAdminWithoutSelectedTenant());
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }
}
