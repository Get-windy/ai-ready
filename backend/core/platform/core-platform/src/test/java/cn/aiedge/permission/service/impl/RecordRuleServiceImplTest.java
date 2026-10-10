package cn.aiedge.permission.service.impl;

import cn.aiedge.permission.dto.PermissionContext;
import cn.aiedge.permission.entity.RecordRule;
import cn.aiedge.permission.mapper.RecordRuleMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 记录级数据权限装配单元测试（{@link RecordRuleServiceImpl#buildDomainFilter} /
 * {@link RecordRuleServiceImpl#checkRecordAccess}）。
 *
 * <p>核心是 2026-09-27 修正的<b>组合语义（对齐 Odoo {@code ir.rule._compute_domain}）</b>：
 * 全局规则取交集 AND（永远收窄、不可被放宽），组/用户规则取并集 OR。修正前把 global 也丢进
 * 全 OR，后果是「配了一条限制性全局规则反而让更多人能看」——静默且极难排查。
 * 本组用例即钉死这一语义：把 AND 改回 OR，{@code globalAndSemantics} 会从 false 变 true 而失败。</p>
 *
 * <p>同时覆盖：操作的 perm_* 位过滤（write 规则不会泄漏到 read）、规则按 id 去重、domain 去重、
 * 无规则时不注入过滤（返回 null）、逐记录评估缺 recordData 时 fail-closed。</p>
 */
@ExtendWith(MockitoExtension.class)
class RecordRuleServiceImplTest {

    @Mock
    private RecordRuleMapper ruleMapper;

    @InjectMocks
    private RecordRuleServiceImpl service;

    private static RecordRule rule(Long id, boolean global, String domain, int permRead, int permWrite) {
        RecordRule r = new RecordRule();
        r.setId(id);
        r.setModelName("crm_customer");
        r.setGlobal(global);
        r.setDomain(domain);
        r.setPermRead(permRead);
        r.setPermWrite(permWrite);
        r.setActive(true);
        return r;
    }

    private static PermissionContext ctx(String operation) {
        PermissionContext c = new PermissionContext();
        c.setModelName("crm_customer");
        c.setOperation(operation);
        return c;
    }

    // ══════════════ domain 表达式装配 ══════════════

    @Test
    @DisplayName("无适用规则：返回 null（不注入过滤，不限制）")
    void noRulesReturnsNull() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of());
        assertNull(service.buildDomainFilter("crm_customer", ctx("read")));
    }

    @Test
    @DisplayName("多条全局规则：取交集 AND —— [\"&\", d1, d2]")
    void multipleGlobalRulesAreIntersected() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"dept_id\",\"=\",5]", 1, 0),
                rule(2L, true, "[\"region\",\"=\",\"east\"]", 1, 0)));
        assertEquals("[\"&\", [\"dept_id\",\"=\",5], [\"region\",\"=\",\"east\"]]",
                service.buildDomainFilter("crm_customer", ctx("read")));
    }

    @Test
    @DisplayName("多条组/用户规则：取并集 OR —— [\"|\", s1, s2]")
    void multipleScopedRulesAreUnioned() {
        PermissionContext c = ctx("read");
        c.setUserId(9L);
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of());
        when(ruleMapper.selectByModelAndUser("crm_customer", 9L)).thenReturn(List.of(
                rule(1L, false, "[\"owner_id\",\"=\",9]", 1, 0),
                rule(2L, false, "[\"team_id\",\"=\",3]", 1, 0)));
        assertEquals("[\"|\", [\"owner_id\",\"=\",9], [\"team_id\",\"=\",3]]",
                service.buildDomainFilter("crm_customer", c));
    }

    @Test
    @DisplayName("全局 + 组规则：AND(全局交集, OR(组并集))")
    void globalAndScopedAreCombinedAsAnd() {
        PermissionContext c = ctx("read");
        c.setUserId(9L);
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"tenant_id\",\"=\",1]", 1, 0)));
        when(ruleMapper.selectByModelAndUser("crm_customer", 9L)).thenReturn(List.of(
                rule(2L, false, "[\"owner_id\",\"=\",9]", 1, 0)));
        assertEquals("[\"&\", [\"tenant_id\",\"=\",1], [\"owner_id\",\"=\",9]]",
                service.buildDomainFilter("crm_customer", c));
    }

    @Test
    @DisplayName("操作位过滤：仅有 write 位的规则不参与 read 装配")
    void writeOnlyRuleNotAppliedToRead() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"dept_id\",\"=\",5]", 0, 1)));
        assertNull(service.buildDomainFilter("crm_customer", ctx("read")));
    }

    @Test
    @DisplayName("操作位过滤：write 操作命中 write 位规则")
    void writeRuleAppliedToWrite() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"dept_id\",\"=\",5]", 0, 1)));
        assertEquals("[\"dept_id\",\"=\",5]",
                service.buildDomainFilter("crm_customer", ctx("write")));
    }

    @Test
    @DisplayName("同一规则被全局与用户来源重复命中：按 id 去重，不重复拼接")
    void duplicateRulesDedupedById() {
        RecordRule r = rule(1L, true, "[\"dept_id\",\"=\",5]", 1, 0);
        PermissionContext c = ctx("read");
        c.setUserId(9L);
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(r));
        when(ruleMapper.selectByModelAndUser("crm_customer", 9L)).thenReturn(List.of(r));
        assertEquals("[\"dept_id\",\"=\",5]", service.buildDomainFilter("crm_customer", c));
    }

    @Test
    @DisplayName("domain 去重：内容相同的规则只保留一份")
    void duplicateDomainsDeduped() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"dept_id\",\"=\",5]", 1, 0),
                rule(2L, true, "[\"dept_id\",\"=\",5]", 1, 0)));
        assertEquals("[\"dept_id\",\"=\",5]", service.buildDomainFilter("crm_customer", ctx("read")));
    }

    // ══════════════ 逐记录访问判定 ══════════════

    @Test
    @DisplayName("多条全局规则必须全部满足（AND）：一条不满足即拒绝")
    void globalRulesAllMustMatch() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0),
                rule(2L, true, "[\"name\",\"=\",\"b\"]", 1, 0)));
        PermissionContext c = ctx("read");
        c.setRecordData(Map.of("name", "a"));

        // 若把全局规则改成 OR，这里会变 true —— 即“配了限制反而更多人能看”的回归
        assertFalse(service.checkRecordAccess("crm_customer", 100L, "read", c));
    }

    @Test
    @DisplayName("全局规则全满足 + 组规则任一满足：放行")
    void globalPassAndAnyScopedPass() {
        PermissionContext c = ctx("read");
        c.setUserId(9L);
        c.setRecordData(Map.of("name", "a"));
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        when(ruleMapper.selectByModelAndUser("crm_customer", 9L)).thenReturn(List.of(
                rule(2L, false, "[\"name\",\"=\",\"x\"]", 1, 0),
                rule(3L, false, "[\"name\",\"=\",\"a\"]", 1, 0)));

        assertTrue(service.checkRecordAccess("crm_customer", 100L, "read", c));
    }

    @Test
    @DisplayName("全局通过但组规则全不满足：拒绝（组并集构成限制）")
    void globalPassButScopedAllFail() {
        PermissionContext c = ctx("read");
        c.setUserId(9L);
        c.setRecordData(Map.of("name", "a"));
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        when(ruleMapper.selectByModelAndUser("crm_customer", 9L)).thenReturn(List.of(
                rule(2L, false, "[\"name\",\"=\",\"x\"]", 1, 0)));

        assertFalse(service.checkRecordAccess("crm_customer", 100L, "read", c));
    }

    @Test
    @DisplayName("无任何规则：默认放行")
    void noRulesAllows() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of());
        assertTrue(service.checkRecordAccess("crm_customer", 100L, "read", ctx("read")));
    }

    @Test
    @DisplayName("有 domain 但拿不到记录数据：fail-closed 拒绝")
    void missingRecordDataFailsClosed() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        PermissionContext c = ctx("read"); // recordData == null
        assertFalse(service.checkRecordAccess("crm_customer", 100L, "read", c));
    }

    @Test
    @DisplayName("filterRecords：逐条复评，拒绝时不返回任何 id")
    void filterRecordsFiltersOutWhenDenied() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        PermissionContext c = ctx("read");
        c.setRecordData(Map.of("name", "z"));

        assertTrue(service.filterRecords("crm_customer", List.of(1L, 2L, 3L), "read", c).isEmpty());
    }

    @Test
    @DisplayName("filterRecords：允许时保留全部 id")
    void filterRecordsKeepsWhenAllowed() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        PermissionContext c = ctx("read");
        c.setRecordData(Map.of("name", "a"));

        assertEquals(List.of(1L, 2L, 3L),
                service.filterRecords("crm_customer", List.of(1L, 2L, 3L), "read", c));
    }

    @Test
    @DisplayName("缺 operation：按只读处理，read 位规则仍生效")
    void blankOperationTreatedAsRead() {
        when(ruleMapper.selectGlobalRules("crm_customer")).thenReturn(List.of(
                rule(1L, true, "[\"name\",\"=\",\"a\"]", 1, 0)));
        PermissionContext c = new PermissionContext();
        c.setModelName("crm_customer");
        c.setRecordData(Map.of("name", "a"));
        assertTrue(service.checkRecordAccess("crm_customer", 1L, null, c));
    }
}
