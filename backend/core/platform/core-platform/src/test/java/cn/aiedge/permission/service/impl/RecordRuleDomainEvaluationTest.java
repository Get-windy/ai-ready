package cn.aiedge.permission.service.impl;

import cn.aiedge.permission.dto.PermissionContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 记录规则 domain 表达式求值单元测试（{@link RecordRuleServiceImpl#evaluateDomain}）。
 *
 * <p>纯逻辑、无 Mock：domain 是 Odoo 风格的 JSON 数组（前缀运算符 {@code & | !} 与
 * {@code [字段, 比较符, 值]} 三元组），逐记录判定「这条规则是否满足」。
 * 比较符语义（= != &gt; &gt;= like ilike in not in is null）任一写错都是越权/漏过滤的隐患。</p>
 */
class RecordRuleDomainEvaluationTest {

    /** evaluateDomain 不依赖 mapper。 */
    private final RecordRuleServiceImpl service = new RecordRuleServiceImpl(null);

    private static PermissionContext ctx(Map<String, Object> record) {
        PermissionContext c = new PermissionContext();
        c.setRecordData(record);
        return c;
    }

    private static Map<String, Object> record(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    @DisplayName("空 domain：视为不限制，恒 true")
    void blankDomainIsTrue() {
        assertTrue(service.evaluateDomain(null, ctx(Map.of())));
        assertTrue(service.evaluateDomain("", ctx(Map.of())));
        assertTrue(service.evaluateDomain("[]", ctx(Map.of())));
    }

    @Test
    @DisplayName("等值/不等：= 与 !=")
    void equalityOperators() {
        Map<String, Object> r = record("name", "abc");
        assertTrue(service.evaluateDomain("[\"name\",\"=\",\"abc\"]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"name\",\"=\",\"xyz\"]", ctx(r)));
        assertTrue(service.evaluateDomain("[\"name\",\"!=\",\"xyz\"]", ctx(r)));
    }

    @Test
    @DisplayName("数值比较：> >= < <=")
    void numericComparators() {
        Map<String, Object> r = record("age", 18);
        assertTrue(service.evaluateDomain("[\"age\",\">=\",18]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"age\",\">\",18]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"age\",\"<\",18]", ctx(r)));
        assertTrue(service.evaluateDomain("[\"age\",\"<=\",18]", ctx(r)));
    }

    @Test
    @DisplayName("模糊匹配：like 区分大小写、ilike 不区分")
    void likeOperators() {
        Map<String, Object> r = record("name", "AbCd");
        assertTrue(service.evaluateDomain("[\"name\",\"like\",\"bC\"]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"name\",\"like\",\"bc\"]", ctx(r)));
        assertTrue(service.evaluateDomain("[\"name\",\"ilike\",\"bc\"]", ctx(r)));
    }

    @Test
    @DisplayName("集合成员：in / not in")
    void inOperators() {
        Map<String, Object> r = record("status", "A");
        assertTrue(service.evaluateDomain("[\"status\",\"in\",[\"A\",\"B\"]]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"status\",\"not in\",[\"A\",\"B\"]]", ctx(r)));
        assertTrue(service.evaluateDomain("[\"status\",\"not in\",[\"C\",\"D\"]]", ctx(r)));
    }

    @Test
    @DisplayName("空值判定：is null / is not null")
    void nullOperators() {
        Map<String, Object> r = record("name", null);
        assertTrue(service.evaluateDomain("[\"name\",\"is null\",null]", ctx(r)));
        assertFalse(service.evaluateDomain("[\"name\",\"is not null\",null]", ctx(r)));

        Map<String, Object> r2 = record("name", "x");
        assertFalse(service.evaluateDomain("[\"name\",\"is null\",null]", ctx(r2)));
        assertTrue(service.evaluateDomain("[\"name\",\"is not null\",null]", ctx(r2)));
    }

    @Test
    @DisplayName("嵌套 OR：任一子条件成立即 true")
    void nestedOr() {
        String domain = "[\"|\",[\"name\",\"=\",\"a\"],[\"name\",\"=\",\"b\"]]";
        assertTrue(service.evaluateDomain(domain, ctx(record("name", "b"))));
        assertFalse(service.evaluateDomain(domain, ctx(record("name", "c"))));
    }

    @Test
    @DisplayName("嵌套 AND：全部子条件成立才 true")
    void nestedAnd() {
        String domain = "[\"&\",[\"name\",\"=\",\"a\"],[\"age\",\">\",10]]";
        assertTrue(service.evaluateDomain(domain, ctx(record("name", "a", "age", 20))));
        assertFalse(service.evaluateDomain(domain, ctx(record("name", "a", "age", 5))));
    }

    @Test
    @DisplayName("嵌套取反：! 反转子条件")
    void nestedNot() {
        String domain = "[\"!\",[\"name\",\"=\",\"a\"]]";
        assertFalse(service.evaluateDomain(domain, ctx(record("name", "a"))));
        assertTrue(service.evaluateDomain(domain, ctx(record("name", "b"))));
    }

    @Test
    @DisplayName("记录数据缺失：fail-closed，判为不满足")
    void missingRecordDataFailsClosed() {
        PermissionContext c = new PermissionContext(); // recordData == null
        assertFalse(service.evaluateDomain("[\"name\",\"=\",\"a\"]", c));
    }

    @Test
    @DisplayName("非法 domain 串：解析失败判为不满足")
    void invalidDomainFailsClosed() {
        assertFalse(service.evaluateDomain("not-a-json", ctx(Map.of())));
    }

    @Test
    @DisplayName("未知比较符：判为不满足（不静默放行）")
    void unknownOperatorFailsClosed() {
        assertFalse(service.evaluateDomain("[\"name\",\"~=\",\"a\"]", ctx(record("name", "a"))));
    }
}
