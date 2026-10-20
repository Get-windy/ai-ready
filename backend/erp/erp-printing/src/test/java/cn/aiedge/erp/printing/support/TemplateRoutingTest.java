package cn.aiedge.erp.printing.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 条件模板路由：各操作符、点号路径、缺失字段与非法表达式的边界。
 */
@DisplayName("模板条件路由")
class TemplateRoutingTest {

    private static Map<String, Object> data(Object... pairs) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            data.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return data;
    }

    private static Map<String, Object> condition(String field, String op, Object value) {
        Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", field);
        condition.put("op", op);
        condition.put("value", value);
        return condition;
    }

    @SafeVarargs
    private static Map<String, Object> routing(String match, Map<String, Object>... conditions) {
        Map<String, Object> routing = new LinkedHashMap<>();
        routing.put("match", match);
        routing.put("conditions", List.of(conditions));
        return routing;
    }

    private static boolean matches(Map<String, Object> routing, Map<String, Object> data) {
        return TemplateRouting.matches(TemplateRouting.parse(routing), data);
    }

    @Test
    @DisplayName("eq：数值跨类型比较，1 与 1.0 视为相等")
    void eqComparesNumbersAcrossTypes() {
        assertTrue(matches(routing("all", condition("customerId", "eq", 1)),
                data("customerId", 1.0)));
        assertTrue(matches(routing("all", condition("customerId", "eq", 1)),
                data("customerId", new BigDecimal("1.00"))));
        assertTrue(matches(routing("all", condition("customerId", "eq", "1")),
                data("customerId", 1)));
        assertFalse(matches(routing("all", condition("customerId", "eq", 2)),
                data("customerId", 1)));
    }

    @Test
    @DisplayName("neq：字段存在且不相等才命中")
    void neq() {
        assertTrue(matches(routing("all", condition("status", "neq", "DRAFT")),
                data("status", "AUDITED")));
        assertFalse(matches(routing("all", condition("status", "neq", "DRAFT")),
                data("status", "DRAFT")));
    }

    @Test
    @DisplayName("gt/gte/lt/lte：数值按数值比，日期串按 ISO 字典序比")
    void comparisonOperators() {
        Map<String, Object> amount = data("billAmount", 100);
        assertTrue(matches(routing("all", condition("billAmount", "gt", 99)), amount));
        assertTrue(matches(routing("all", condition("billAmount", "gte", 100)), amount));
        assertTrue(matches(routing("all", condition("billAmount", "lt", 101)), amount));
        assertTrue(matches(routing("all", condition("billAmount", "lte", 100)), amount));
        assertFalse(matches(routing("all", condition("billAmount", "gt", 100)), amount));

        Map<String, Object> date = data("orderDate", "2026-06-01");
        assertTrue(matches(routing("all", condition("orderDate", "gte", "2026-01-01")), date));
        assertFalse(matches(routing("all", condition("orderDate", "lt", "2026-01-01")), date));
    }

    @Test
    @DisplayName("比较值为空或不可比时，四个大小操作符都不命中（lt 不能误判为真）")
    void incomparableNeverHits() {
        Map<String, Object> data = data("orderDate", "2026-06-01");
        assertFalse(matches(routing("all", condition("orderDate", "lt", null)), data));
        assertFalse(matches(routing("all", condition("orderDate", "gt", "")), data));
    }

    @Test
    @DisplayName("in：值为数组，数值跨类型也能命中")
    void in() {
        Map<String, Object> data = data("customerId", 2);
        assertTrue(matches(routing("all", condition("customerId", "in", List.of(1, 2, 3))), data));
        assertFalse(matches(routing("all", condition("customerId", "in", List.of(4, 5))), data));
        // 非数组的 in 是非法表达式：不抛异常、按不命中
        assertFalse(matches(routing("all", condition("customerId", "in", 2)), data));
    }

    @Test
    @DisplayName("contains：字符串子串与集合元素")
    void contains() {
        assertTrue(matches(routing("all", condition("remark", "contains", "加急")),
                data("remark", "客户要求加急发货")));
        assertFalse(matches(routing("all", condition("remark", "contains", "退货")),
                data("remark", "客户要求加急发货")));
        assertTrue(matches(routing("all", condition("tags", "contains", "VIP")),
                data("tags", List.of("VIP", "批发"))));
    }

    @Test
    @DisplayName("点号路径：支持嵌套 Map，缺失任一段都不命中")
    void nestedPath() {
        Map<String, Object> data = data("customer", Map.of("level", "A", "id", 9));
        assertTrue(matches(routing("all", condition("customer.level", "eq", "A")), data));
        assertFalse(matches(routing("all", condition("customer.missing", "eq", "A")), data));
        assertFalse(matches(routing("all", condition("customer.level", "neq", "A")), data("customer", Map.of())));
    }

    @Test
    @DisplayName("缺失字段一律不命中，neq 也不例外")
    void missingFieldNeverHits() {
        Map<String, Object> data = data("orderNo", "SO-1");
        assertFalse(matches(routing("all", condition("customerId", "eq", 1)), data));
        assertFalse(matches(routing("all", condition("customerId", "neq", 1)), data));
        assertFalse(matches(routing("all", condition("customerId", "lt", 1)), data));
    }

    @Test
    @DisplayName("match=all 需全部命中；match=any 任一命中")
    void matchModes() {
        Map<String, Object> data = data("customerId", 1, "status", "AUDITED");
        Map<String, Object> both = routing("all",
                condition("customerId", "eq", 1),
                condition("status", "eq", "AUDITED"));
        Map<String, Object> partial = routing("all",
                condition("customerId", "eq", 1),
                condition("status", "eq", "DRAFT"));
        Map<String, Object> any = routing("any",
                condition("customerId", "eq", 2),
                condition("status", "eq", "AUDITED"));

        assertTrue(matches(both, data));
        assertFalse(matches(partial, data));
        assertTrue(matches(any, data));
    }

    @Test
    @DisplayName("非法表达式：op 不认识 / 条件不是对象 / conditions 为空都按不命中，不抛异常")
    void invalidExpressionsDoNotThrow() {
        Map<String, Object> data = data("customerId", 1);

        assertNull(TemplateRouting.parse(routing("all", condition("customerId", "like", 1))));
        assertFalse(TemplateRouting.matches(
                TemplateRouting.parse(routing("all", condition("customerId", "like", 1))), data));

        Map<String, Object> brokenCondition = new LinkedHashMap<>();
        brokenCondition.put("conditions", List.of("not-a-map"));
        assertNull(TemplateRouting.parse(brokenCondition));

        assertNull(TemplateRouting.parse(Map.of("conditions", List.of())));
        assertNull(TemplateRouting.parse("not-a-map"));
        assertNotNull(TemplateRouting.parse(routing("any", condition("customerId", "eq", 1))));
    }
}
