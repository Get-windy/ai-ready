package cn.aiedge.erp.printing.support;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 模板条件路由（纯函数）。
 *
 * <p>模板 {@code templateJson} 顶层的 {@code routing} 形如：</p>
 * <pre>
 * "routing": {
 *   "match": "all",
 *   "conditions": [
 *     { "field": "customerId", "op": "eq", "value": 1 },
 *     { "field": "customer.level", "op": "gte", "value": "A" }
 *   ]
 * }
 * </pre>
 *
 * <p>约定：字段取不到值 → 该条件不命中；比较值类型对不上、op 不认识、结构不合法
 * → 记录 warn 后按不命中处理，绝不把异常抛给打印接口。</p>
 */
@Slf4j
public final class TemplateRouting {

    /** 合法操作符 */
    private static final Set<String> OPS = Set.of(
            "eq", "neq", "gt", "gte", "lt", "lte", "in", "contains");

    private TemplateRouting() {
    }

    /** 解析后的路由规则；conditions 至少一条 */
    public static final class Rule {

        private final boolean matchAll;
        private final List<Condition> conditions;

        private Rule(boolean matchAll, List<Condition> conditions) {
            this.matchAll = matchAll;
            this.conditions = conditions;
        }

        public boolean isMatchAll() {
            return matchAll;
        }
    }

    private static final class Condition {

        private final String field;
        private final String op;
        private final Object value;

        private Condition(String field, String op, Object value) {
            this.field = field;
            this.op = op;
            this.value = value;
        }
    }

    /**
     * 解析 routing 配置。
     *
     * @param raw {@code templateJson} 里的 {@code routing} 节点
     * @return 解析结果；配置不存在或非法时返回 null（调用方需用 routing 是否存在来区分
     *         「无条件模板」与「非法条件模板」）
     */
    public static Rule parse(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            log.warn("打印模板 routing 不是对象，按不命中处理");
            return null;
        }

        String match = map.get("match") == null ? "all" : String.valueOf(map.get("match")).trim();
        boolean matchAll;
        if ("all".equalsIgnoreCase(match)) {
            matchAll = true;
        } else if ("any".equalsIgnoreCase(match)) {
            matchAll = false;
        } else {
            log.warn("打印模板 routing.match 非法：{}，按不命中处理", match);
            return null;
        }

        Object conditionsRaw = map.get("conditions");
        if (!(conditionsRaw instanceof List<?> list) || list.isEmpty()) {
            log.warn("打印模板 routing.conditions 为空或不是数组，按不命中处理");
            return null;
        }

        List<Condition> conditions = new ArrayList<>(list.size());
        for (Object element : list) {
            Condition condition = parseCondition(element);
            if (condition == null) {
                // 一条非法条件无法可靠求值，整条规则按不命中处理，避免半套条件误命中
                return null;
            }
            conditions.add(condition);
        }
        return new Rule(matchAll, conditions);
    }

    private static Condition parseCondition(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            log.warn("打印模板 routing 条件不是对象，按不命中处理");
            return null;
        }
        Object fieldRaw = map.get("field");
        String field = fieldRaw == null ? "" : String.valueOf(fieldRaw).trim();
        if (field.isEmpty()) {
            log.warn("打印模板 routing 条件缺少 field，按不命中处理");
            return null;
        }
        Object opRaw = map.get("op");
        String op = opRaw == null ? "" : String.valueOf(opRaw).trim().toLowerCase();
        if (!OPS.contains(op)) {
            log.warn("打印模板 routing 条件 op 非法：field={}, op={}", field, opRaw);
            return null;
        }
        return new Condition(field, op, map.get("value"));
    }

    /**
     * 求值一条已解析的规则。
     *
     * @param rule 已解析规则，null 时返回 false
     * @param data 打印数据（装配后的单据头 + items）
     */
    public static boolean matches(Rule rule, Map<String, Object> data) {
        if (rule == null || data == null) {
            return false;
        }
        for (Condition condition : rule.conditions) {
            boolean hit;
            try {
                hit = evaluate(condition, data);
            } catch (Exception e) {
                log.warn("打印模板 routing 条件求值失败：field={}, op={}, {}",
                        condition.field, condition.op, e.getMessage());
                hit = false;
            }
            if (rule.matchAll && !hit) {
                return false;
            }
            if (!rule.matchAll && hit) {
                return true;
            }
        }
        // all：全部通过；any：没有任何一条命中
        return rule.matchAll;
    }

    private static boolean evaluate(Condition condition, Map<String, Object> data) {
        Object actual = readPath(data, condition.field);
        if (actual == MISSING) {
            // 缺失字段一律不命中（neq 也不例外，避免「没配这个字段」被当成通过）
            return false;
        }

        switch (condition.op) {
            case "eq":
                return equalsValue(actual, condition.value);
            case "neq":
                return !equalsValue(actual, condition.value);
            case "gt":
                return compareHit(actual, condition.value, result -> result > 0);
            case "gte":
                return compareHit(actual, condition.value, result -> result >= 0);
            case "lt":
                return compareHit(actual, condition.value, result -> result < 0);
            case "lte":
                return compareHit(actual, condition.value, result -> result <= 0);
            case "in":
                return inValue(actual, condition.value);
            case "contains":
                return containsValue(actual, condition.value);
            default:
                return false;
        }
    }

    /** 缺失标记，区别于值为 null */
    private static final Object MISSING = new Object();

    /**
     * 按点号路径取值（{@code customer.level}）。
     * 只支持 Map 键与 List 下标；中途缺失返回 {@link #MISSING}。
     */
    private static Object readPath(Map<String, Object> data, String path) {
        Object current = data;
        for (String segment : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(segment)) {
                    return MISSING;
                }
                current = map.get(segment);
            } else if (current instanceof List<?> list) {
                int index;
                try {
                    index = Integer.parseInt(segment);
                } catch (NumberFormatException e) {
                    return MISSING;
                }
                if (index < 0 || index >= list.size()) {
                    return MISSING;
                }
                current = list.get(index);
            } else {
                return MISSING;
            }
        }
        return current == null ? MISSING : current;
    }

    private static boolean equalsValue(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return false;
        }
        BigDecimal left = number(actual);
        BigDecimal right = number(expected);
        if (left != null && right != null) {
            return left.compareTo(right) == 0;
        }
        Boolean leftBool = bool(actual);
        Boolean rightBool = bool(expected);
        if (leftBool != null && rightBool != null) {
            return leftBool.equals(rightBool);
        }
        return Objects.equals(String.valueOf(actual), String.valueOf(expected));
    }

    /** 比较结果不可用（空值/空串/不可比）时四个大小操作符一律不命中 */
    private static boolean compareHit(Object actual, Object expected,
                                      java.util.function.IntPredicate predicate) {
        Integer result = compare(actual, expected);
        return result != null && predicate.test(result);
    }

    /**
     * 比较大小：两边都是数值按数值比；否则按字符串比（ISO 日期串天然可比）。
     * 任一边为空 / 空串 / 不可比时返回 null。
     */
    private static Integer compare(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return null;
        }
        BigDecimal left = number(actual);
        BigDecimal right = number(expected);
        if (left != null && right != null) {
            return left.compareTo(right);
        }
        String a = String.valueOf(actual);
        String b = String.valueOf(expected);
        if (a.isEmpty() || b.isEmpty()) {
            return null;
        }
        return a.compareTo(b);
    }

    private static boolean inValue(Object actual, Object expected) {
        if (expected instanceof Collection<?> collection) {
            for (Object candidate : collection) {
                if (equalsValue(actual, candidate)) {
                    return true;
                }
            }
            return false;
        }
        if (expected instanceof Object[] array) {
            for (Object candidate : array) {
                if (equalsValue(actual, candidate)) {
                    return true;
                }
            }
            return false;
        }
        log.warn("打印模板 routing op=in 的 value 不是数组，按不命中处理");
        return false;
    }

    private static boolean containsValue(Object actual, Object expected) {
        if (actual instanceof String text) {
            return expected != null && text.contains(String.valueOf(expected));
        }
        if (actual instanceof Collection<?> collection) {
            for (Object element : collection) {
                if (equalsValue(element, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (actual instanceof Map<?, ?> map) {
            return expected != null && map.containsKey(String.valueOf(expected));
        }
        if (actual instanceof Object[] array) {
            for (Object element : array) {
                if (equalsValue(element, expected)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private static BigDecimal number(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (value instanceof String text) {
            String normalized = text.trim().replace(",", "");
            if (normalized.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(normalized);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Boolean bool(Object value) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text.trim())) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text.trim())) {
                return Boolean.FALSE;
            }
        }
        return null;
    }
}
