package cn.aiedge.integration.mapping.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 映射转换引擎（纯 Java，无 Spring / 无数据库依赖）。
 *
 * <p>支持的 {@code transformType}：</p>
 * <table border="1">
 *   <caption>转换类型与 transformConfig 约定</caption>
 *   <tr><th>transformType</th><th>transformConfig</th><th>行为</th></tr>
 *   <tr><td>direct</td><td>-</td><td>原值（保留空值语义）</td></tr>
 *   <tr><td>default</td><td>{@code {value:"1"}}</td><td><b>总是</b>返回配置的固定值</td></tr>
 *   <tr><td>enum</td><td>{@code {mapping:{"现金":0}}} 或 {@code {valueMapCode:"settlement_type"}}</td>
 *       <td>按映射/字典把显示值翻成落库值；未命中时<b>保留原值并记 WARN</b></td></tr>
 *   <tr><td>lookup</td><td>{@code {mapping:{...}}} 或 {@code {valueMapCode:"..."}}</td>
 *       <td>与 enum 同族（字典查表），预留「按源值找本地主键」的语义</td></tr>
 *   <tr><td>to_str</td><td>{@code {trim:true}}</td><td>转字符串，可选去空白；空串 → null</td></tr>
 *   <tr><td>to_int</td><td>-</td><td>转整数（拒绝 NaN/无穷）</td></tr>
 *   <tr><td>to_float</td><td>{@code {scale:2}}</td><td>转小数并按 scale 四舍五入</td></tr>
 *   <tr><td>to_date</td><td>{@code {format:"yyyy-MM-dd"}}</td><td>
 *       字符串按 format（缺省 {@code yyyy-MM-dd}）解析；同时容忍 {@code yyyy/MM/dd}、
 *       {@code yyyyMMdd}、{@code yyyy-MM-dd HH:mm:ss} 这几种源系统常见形态</td></tr>
 *   <tr><td>to_bool</td><td>-</td><td>1/0、true/false、是/否、y/n、on/off、启用/停用</td></tr>
 * </table>
 *
 * <p><b>转换失败的语义</b>：返回 {@code null} 并把原因写进 {@code issues}（预览用），
 * <b>绝不抛异常</b> —— 一条脏数据不该让整批预览/整次同步中断；
 * 但失败必须**可见**（WARN），不能静默吞掉变成「字段就是空的」。</p>
 *
 * <p><b>兼容旧数据</b>：老映射只有 {@code transform_rule}（裸 JSON）与 {@code default_value}。
 * {@link #effectiveConfig} 在 {@code transform_config} 为空时回退解析旧字段，
 * 「配置了新结构就忽略旧字段，没有新结构就用旧字段」——不丢历史配置。</p>
 */
public class TransformEngine {

    /** 合法的转换类型 */
    public static final Set<String> SUPPORTED_TYPES = Set.of(
            "direct", "enum", "default", "to_str", "to_int", "to_float", "to_date", "to_bool", "lookup");

    /** 值字典解析器：{@code mapCode -> (源值 -> 本地值)}；查不到返回 null */
    @FunctionalInterface
    public interface ValueMapLookup {
        Map<String, Object> lookup(String mapCode);
    }

    private static final String LEVEL_ERROR = "ERROR";
    private static final String LEVEL_WARN = "WARN";

    /** 常见源日期格式（在前，命中即用；format 指定的排第一） */
    private static final List<String> FALLBACK_DATE_PATTERNS = List.of(
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss", "yyyy/MM/dd", "yyyyMMdd", "yyyy/MM/dd HH:mm:ss");

    /** 布尔真值表（源系统常见写法） */
    private static final Set<String> TRUE_WORDS = Set.of(
            "1", "true", "y", "yes", "on", "t", "是", "启用", "有效");

    private static final Set<String> FALSE_WORDS = Set.of(
            "0", "false", "n", "no", "off", "f", "否", "停用", "无效");

    /**
     * 转换结果：{@code value} 为落库值，{@code issue} 为一条问题（无问题为 null）。
     *
     * <p>把「值」和「问题」放在同一个对象里返回，而不是让调用方去猜日志：预览需要逐字段展示
     * 「这一列为什么是空的」，只有值没有原因时前端只能显示空白。</p>
     */
    public record Outcome(Object value, Map<String, Object> issue) {

        static Outcome ok(Object value) {
            return new Outcome(value, null);
        }

        static Outcome failed(Object value, String level, String message) {
            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("level", level);
            issue.put("message", message);
            return new Outcome(value, issue);
        }

        public boolean hasIssue() {
            return issue != null;
        }

        public boolean isError() {
            return issue != null && LEVEL_ERROR.equals(issue.get("level"));
        }
    }

    /**
     * 执行一次转换。
     *
     * @param rawValue      源值
     * @param transformType 转换类型（空/未知 ⇒ 按 direct 处理）
     * @param config        结构化配置（可为 null）
     * @param defaultValue  旧字段「默认值」，仅在 {@code config.value} 缺失时兜底
     * @param valueMaps     值字典解析器（可为 null）
     */
    public Outcome transform(Object rawValue,
                             String transformType,
                             Map<String, Object> config,
                             String defaultValue,
                             ValueMapLookup valueMaps) {
        String type = normalizeType(transformType);
        Map<String, Object> cfg = config == null ? Map.of() : config;

        // 空值：只有 default 型会产出值，其余一律「没有值」（不落库，由目标表默认值兜底）
        if (isEmpty(rawValue)) {
            if ("default".equals(type)) {
                return Outcome.ok(firstNonNull(cfg.get("value"), defaultValue));
            }
            return Outcome.ok(null);
        }

        return switch (type) {
            case "default" -> Outcome.ok(firstNonNull(cfg.get("value"), defaultValue));
            case "enum", "lookup" -> translateEnum(String.valueOf(rawValue).trim(), cfg, valueMaps);
            case "to_str" -> toStringValue(rawValue, cfg);
            case "to_int" -> toInt(rawValue);
            case "to_float" -> toFloat(rawValue, cfg);
            case "to_date" -> toDate(rawValue, cfg);
            case "to_bool" -> toBool(rawValue);
            case "direct" -> Outcome.ok(rawValue);
            default -> Outcome.failed(rawValue, LEVEL_WARN, "未知的转换类型「" + transformType + "」，已按直传处理");
        };
    }

    // ══════════════════════════ 旧配置兼容 ══════════════════════════

    /**
     * 取「生效的 transformConfig」：新结构优先；新结构为空时由**旧字段**合成。
     *
     * <p>旧字段的几种历史形态都要能读：</p>
     * <ul>
     *   <li>{@code transform_rule} 是 JSON 对象，如 {@code {"现金":0,"挂账":1}} ⇒ 视作 {@code mapping}；</li>
     *   <li>{@code transform_rule} 本身带 {@code mapping}/{@code format}/{@code scale} 等键 ⇒ 直接用；</li>
     *   <li>{@code transform_type=default} + {@code default_value} ⇒ {@code {value: default_value}}。</li>
     * </ul>
     *
     * @param transformConfig 新结构（jsonb）
     * @param transformRule   旧结构（JSON 字符串）
     * @param transformType   转换类型
     * @param defaultValue    旧默认值
     */
    public static Map<String, Object> effectiveConfig(Map<String, Object> transformConfig,
                                                      String transformRule,
                                                      String transformType,
                                                      String defaultValue) {
        if (transformConfig != null && !transformConfig.isEmpty()) {
            return transformConfig;
        }
        Map<String, Object> cfg = new LinkedHashMap<>();
        String type = normalizeType(transformType);
        if ("default".equals(type) && !isBlank(defaultValue)) {
            cfg.put("value", defaultValue);
        }
        if (!isBlank(transformRule)) {
            Map<String, Object> parsed = parseJsonObject(transformRule);
            if (parsed != null && !parsed.isEmpty()) {
                boolean hasKnownKey = parsed.keySet().stream().anyMatch(
                        k -> k.equals("mapping") || k.equals("valueMapCode") || k.equals("format")
                                || k.equals("scale") || k.equals("value") || k.equals("trim"));
                if (hasKnownKey) {
                    parsed.forEach(cfg::putIfAbsent);
                } else {
                    // 裸映射表：{"现金":0}
                    cfg.putIfAbsent("mapping", parsed);
                }
            }
        }
        return cfg;
    }

    /** 极简 JSON 对象解析（避免为了兼容旧字段在引擎里引入 Jackson 依赖） */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseJsonObject(String json) {
        if (isBlank(json)) {
            return null;
        }
        String text = json.trim();
        if (!text.startsWith("{")) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper();
            return mapper.readValue(text, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    // ══════════════════════════ 各类型实现 ══════════════════════════

    /**
     * 值字典 / 内联映射查表。
     *
     * <p>优先级（用户口径）：<b>先字典、后 transformConfig.mapping、最后原值</b>。
     * 字典能命中就绝不被内联 mapping 覆盖 —— 字典是可复用的一份事实，内联映射是历史遗留。
     * 都命中不了时**保留原值**并记 WARN：直接置 null 会把「枚举没配全」变成「字段神秘消失」。</p>
     */
    @SuppressWarnings("unchecked")
    private Outcome translateEnum(String key, Map<String, Object> cfg, ValueMapLookup valueMaps) {
        Map<String, Object> inline = null;
        Object mappingNode = cfg.get("mapping");
        if (mappingNode instanceof Map<?, ?> map) {
            inline = (Map<String, Object>) map;
        } else if (mappingNode instanceof String text) {
            inline = parseJsonObject(text);
        }

        String mapCode = cfg.get("valueMapCode") == null ? null : String.valueOf(cfg.get("valueMapCode"));
        if (!isBlank(mapCode) && valueMaps != null) {
            Map<String, Object> dict = valueMaps.lookup(mapCode);
            if (dict != null) {
                if (dict.containsKey(key)) {
                    return Outcome.ok(dict.get(key));
                }
                // 字典未命中时继续试内联映射（历史配置常常两边都有）
            }
        }
        if (inline != null && !inline.isEmpty() && inline.containsKey(key)) {
            return Outcome.ok(inline.get(key));
        }
        String hint = isBlank(mapCode) ? "" : "（值字典 " + mapCode + " 未命中）";
        return Outcome.failed(key, LEVEL_WARN, "枚举值「" + key + "」没有对应的本地值" + hint + "，已按原值传递");
    }

    private Outcome toStringValue(Object raw, Map<String, Object> cfg) {
        String text = String.valueOf(raw);
        if (Boolean.TRUE.equals(asBoolean(cfg.get("trim")))) {
            text = text.trim();
        }
        return Outcome.ok(text.isEmpty() ? null : text);
    }

    private Outcome toInt(Object raw) {
        String text = String.valueOf(raw).trim().replace(",", "");
        try {
            return Outcome.ok(new java.math.BigInteger(stripDecimalSuffix(text)).intValueExact());
        } catch (ArithmeticException | NumberFormatException e) {
            // 落在 int 之外仍可尝试 long → 抛错时降级为 ERROR（脏数据必须可见）
            try {
                return Outcome.ok(Long.parseLong(stripDecimalSuffix(text)));
            } catch (NumberFormatException ignored) {
                return Outcome.failed(null, LEVEL_ERROR, "无法转换为整数：" + abbreviate(text));
            }
        }
    }

    private Outcome toFloat(Object raw, Map<String, Object> cfg) {
        String text = String.valueOf(raw).trim().replace(",", "");
        BigDecimal value;
        try {
            value = new BigDecimal(text);
        } catch (NumberFormatException e) {
            return Outcome.failed(null, LEVEL_ERROR, "无法转换为小数：" + abbreviate(text));
        }
        Integer scale = asInteger(cfg.get("scale"));
        if (scale != null) {
            value = value.setScale(scale, RoundingMode.HALF_UP);
        }
        return Outcome.ok(value.doubleValue());
    }

    private Outcome toDate(Object raw, Map<String, Object> cfg) {
        if (raw instanceof LocalDate localDate) {
            return Outcome.ok(localDate);
        }
        if (raw instanceof LocalDateTime localDateTime) {
            return Outcome.ok(localDateTime.toLocalDate());
        }
        if (raw instanceof java.util.Date date) {
            return Outcome.ok(new java.sql.Date(date.getTime()).toLocalDate());
        }
        if (raw instanceof Number number) {
            // 毫秒时间戳
            return Outcome.ok(new java.sql.Date(number.longValue()).toLocalDate());
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return Outcome.ok(null);
        }
        // format 指定的格式优先，其次才是源系统常见形态（yyyyMMdd / yyyy/MM/dd / 带时间）
        String fmt = cfg.get("format") == null ? null : String.valueOf(cfg.get("format"));
        List<String> patterns = new ArrayList<>();
        if (!isBlank(fmt)) {
            patterns.add(fmt);
        }
        patterns.addAll(FALLBACK_DATE_PATTERNS);
        patterns.add("yyyy-MM-dd");

        for (String pattern : patterns) {
            try {
                if (pattern.contains("H") || pattern.contains("h")) {
                    LocalDateTime parsed = LocalDateTime.parse(text, DateTimeFormatter.ofPattern(pattern));
                    return Outcome.ok(parsed.toLocalDate());
                }
                return Outcome.ok(LocalDate.parse(text, DateTimeFormatter.ofPattern(pattern)));
            } catch (DateTimeParseException | IllegalArgumentException ignored) {
                // 换下一个格式
            }
        }
        return Outcome.failed(null, LEVEL_ERROR, "无法转换为日期：" + abbreviate(text)
                + (isBlank(fmt) ? "" : "（期望格式 " + fmt + "）"));
    }

    private Outcome toBool(Object raw) {
        if (raw instanceof Boolean bool) {
            return Outcome.ok(bool);
        }
        if (raw instanceof Number number) {
            return Outcome.ok(number.doubleValue() != 0d);
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (TRUE_WORDS.contains(text)) {
            return Outcome.ok(true);
        }
        if (FALSE_WORDS.contains(text)) {
            return Outcome.ok(false);
        }
        return Outcome.failed(null, LEVEL_ERROR, "无法转换为布尔值：" + abbreviate(text));
    }

    // ══════════════════════════ 工具 ══════════════════════════

    /** 归一化类型：未知/空 ⇒ direct */
    public static String normalizeType(String transformType) {
        if (isBlank(transformType)) {
            return "direct";
        }
        String type = transformType.trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_TYPES.contains(type) ? type : "direct";
    }

    /** 是否为合法（可发布）的转换类型 */
    public static boolean isSupportedType(String transformType) {
        return !isBlank(transformType) && SUPPORTED_TYPES.contains(transformType.trim().toLowerCase(Locale.ROOT));
    }

    /** 从值字典里按源值取本地值；未命中返回 null（供调用方区分「没有字典」与「字典没有这一项」） */
    public static Object pickFromMap(Map<String, Object> map, Object key) {
        if (map == null || key == null) {
            return null;
        }
        String text = String.valueOf(key);
        if (map.containsKey(text)) {
            return map.get(text);
        }
        // 源值常带空白或大小写差异（"现金 " / "Cash"）
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String candidate = entry.getKey() == null ? "" : entry.getKey().trim();
            if (candidate.equalsIgnoreCase(text.trim())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 提示当前字典里可用的键（给 validate/预览的报错更可操作） */
    public static List<String> keysOf(Map<String, Object> map, int limit) {
        List<String> keys = new ArrayList<>();
        if (map == null) {
            return keys;
        }
        for (String key : map.keySet()) {
            keys.add(key);
            if (keys.size() >= limit) {
                break;
            }
        }
        return keys;
    }

    /** 空值判定：null / 空白字符串 / 空集合 */
    public static boolean isEmpty(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof CharSequence cs) {
            return cs.toString().isBlank();
        }
        if (value instanceof Collection<?> coll) {
            return coll.isEmpty();
        }
        return false;
    }

    private static String stripDecimalSuffix(String text) {
        // "12.0" 这种源值很常见，直接截掉小数部分（仅当小数部分全 0）
        int dot = text.indexOf('.');
        if (dot > 0 && text.substring(dot + 1).chars().allMatch(c -> c == '0')) {
            return text.substring(0, dot);
        }
        return text;
    }

    private static Object firstNonNull(Object first, String second) {
        if (first != null) {
            return first;
        }
        return isBlank(second) ? null : second;
    }

    private static Boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return TRUE_WORDS.contains(text) ? Boolean.TRUE : (FALSE_WORDS.contains(text) ? Boolean.FALSE : null);
    }

    private static Integer asInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static String abbreviate(String text) {
        return text.length() > 40 ? text.substring(0, 40) + "…" : text;
    }
}
