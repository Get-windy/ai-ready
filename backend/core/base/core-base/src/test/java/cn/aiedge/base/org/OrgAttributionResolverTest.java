package cn.aiedge.base.org;

import cn.aiedge.base.org.mapper.UserDefaultOrgMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 单据组织归属解析（B7-2）单测 —— 钉死**写路径取值口径**。
 *
 * <p>红线（设计书 §10.5 第 1、4 点）：单据落库的 {@code org_id} **取自单据头**，
 * 而不是「当前按哪个组织筛选」的上下文。这个类的解析顺序若被写反（先看上下文再看待存值），
 * 就会在用户筛选了 A 组织时，把本应记在 B 组织的单据偷偷改到 A —— 本测试即为此防线。</p>
 *
 * <p>纯 Mockito：{@code UserDefaultOrgMapper} 是 mock，不起 Spring、不连库。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("单据组织归属解析（B7-2 写路径）")
class OrgAttributionResolverTest {

    private static final long CONTEXT_ORG = 9L;
    private static final long HEAD_ORG = 5L;
    private static final long USER = 7L;
    private static final long DEFAULT_ORG = 3L;

    @Mock
    private UserDefaultOrgMapper userDefaultOrgMapper;

    @InjectMocks
    private OrgAttributionResolver resolver;

    @AfterEach
    void tearDown() {
        OrgContextHolder.clear();
    }

    @Test
    @DisplayName("单据头显式选的组织优先：即便上下文指向别的组织，也原样落单据头值")
    void headOrgWinsOverContext() {
        OrgContextHolder.set(CONTEXT_ORG);

        Long result = resolver.resolveBillOrg(HEAD_ORG, USER);

        // 若实现改坏成「先读上下文」，这里会变成 9
        assertEquals(HEAD_ORG, result, "单据头的 org_id 被组织上下文覆盖了");
        // 单据头已指定 ⇒ 不应再去查用户默认组织
        verifyNoInteractions(userDefaultOrgMapper);
    }

    @Test
    @DisplayName("单据头未选 ⇒ 回退到用户默认组织（sys_user_org.is_default=1）")
    void fallsBackToUserDefaultOrg() {
        OrgContextHolder.set(CONTEXT_ORG);
        when(userDefaultOrgMapper.selectDefaultOrgId(USER)).thenReturn(DEFAULT_ORG);

        Long result = resolver.resolveBillOrg(null, USER);

        assertEquals(DEFAULT_ORG, result, "应回退到用户默认组织");
    }

    @Test
    @DisplayName("单据头未选且用户没有默认组织 ⇒ 留 null，不拿上下文凑数")
    void noHeadNoDefaultLeavesNull() {
        OrgContextHolder.set(CONTEXT_ORG);
        when(userDefaultOrgMapper.selectDefaultOrgId(USER)).thenReturn(null);

        Long result = resolver.resolveBillOrg(null, USER);

        // 若实现改坏成「回退上下文」，这里会变成 9
        assertNull(result, "无确定性归属时应留空，绝不能拿组织上下文兜底");
    }

    @Test
    @DisplayName("单据头未选且无用户 id ⇒ null，且不查库")
    void noHeadNoUserReturnsNull() {
        OrgContextHolder.set(CONTEXT_ORG);

        Long result = resolver.resolveBillOrg(null, null);

        assertNull(result);
        verifyNoInteractions(userDefaultOrgMapper);
    }
}
