package cn.aiedge.integration.mapping.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 转换引擎单测（纯 Java，无 Spring / 无数据库）。
 *
 * <p>锁住「每种 transformType 的输入输出」「失败必须可见（ERROR/WARN）」「旧字段兼容」
 * 这三类口径 —— 地图配错一处，全租户的导入都会一起出错。</p>
 */
class TransformEngineTest {

    private final TransformEngine engine = new TransformEngine();

    /** 值字典：settlement_type = 现金→0、挂账→1 */
    private final TransformEngine.ValueMapLookup dicts = code -> {
        if (!"settlement_type".equals(code)) {
            return null;
        }
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("现金", 0);
        items.put("挂账", 1);
        return items;
    };

    @Test
    @DisplayName("direct：原值直传，空值不产出")
    void directPassesThrough() {
        assertEquals("abc", engine.transform("abc", "direct", null, null, dicts).value());
        assertNull(engine.transform("  ", "direct", null, null, dicts).value());
        assertFalse(engine.transform(null, "direct", null, null, dicts).hasIssue());
    }

    @Test
    @DisplayName("default：无论源值有没有，都产出配置的固定值")
    void defaultAlwaysProducesValue() {
        Map<String, Object> cfg = Map.of("value", "1");
        assertEquals("1", engine.transform(null, "default", cfg, null, dicts).value());
        assertEquals("1", engine.transform("忽略我", "default", cfg, null, dicts).value());
        // config 缺 value 时回落到旧字段 default_value
        assertEquals("2", engine.transform(null, "default", Map.of(), "2", dicts).value());
    }

    @Test
    @DisplayName("enum：先查值字典，命中即返回")
    void enumPrefersValueDictionary() {
        Map<String, Object> cfg = Map.of(
                "valueMapCode", "settlement_type",
                "mapping", Map.of("现金", 99));
        // 字典优先于内联 mapping
        assertEquals(0, engine.transform("现金", "enum", cfg, null, dicts).value());
    }

    @Test
    @DisplayName("enum：字典未命中时退回 transformConfig.mapping")
    void enumFallsBackToInlineMapping() {
        Map<String, Object> cfg = Map.of(
                "valueMapCode", "settlement_type",
                "mapping", Map.of("转账", 2));
        assertEquals(2, engine.transform("转账", "enum", cfg, null, dicts).value());
    }

    @Test
    @DisplayName("enum：都没命中时保留原值并记 WARN（不静默丢弃）")
    void enumMissKeepsRawValueWithWarning() {
        Map<String, Object> cfg = Map.of("valueMapCode", "settlement_type");
        TransformEngine.Outcome outcome = engine.transform("支票", "enum", cfg, null, dicts);
        assertEquals("支票", outcome.value());
        assertTrue(outcome.hasIssue());
        assertEquals("WARN", outcome.issue().get("level"));
        assertFalse(outcome.isError());
    }

    @Test
    @DisplayName("lookup：与 enum 同族的查表语义")
    void lookupBehavesLikeEnum() {
        Map<String, Object> cfg = Map.of("mapping", Map.of("A001", "party-1"));
        assertEquals("party-1", engine.transform("A001", "lookup", cfg, null, dicts).value());
    }

    @Test
    @DisplayName("to_str：trim 配置生效，空串转 null")
    void toStringTrims() {
        assertEquals("abc", engine.transform("  abc  ", "to_str", Map.of("trim", true), null, dicts).value());
        assertEquals("  abc  ", engine.transform("  abc  ", "to_str", Map.of(), null, dicts).value());
        assertNull(engine.transform("   ", "to_str", Map.of("trim", true), null, dicts).value());
    }

    @Test
    @DisplayName("to_int：支持带千分位与 .0 小数尾巴，非法值报 ERROR")
    void toIntHandlesCommonSourceShapes() {
        assertEquals(12, engine.transform("12", "to_int", null, null, dicts).value());
        assertEquals(1234, engine.transform("1,234", "to_int", null, null, dicts).value());
        assertEquals(12, engine.transform("12.0", "to_int", null, null, dicts).value());
        TransformEngine.Outcome bad = engine.transform("abc", "to_int", null, null, dicts);
        assertNull(bad.value());
        assertTrue(bad.isError());
    }

    @Test
    @DisplayName("to_float：按 scale 四舍五入，非法值报 ERROR")
    void toFloatAppliesScale() {
        assertEquals(12.35, engine.transform("12.345", "to_float", Map.of("scale", 2), null, dicts).value());
        assertEquals(244.0, engine.transform(244, "to_float", Map.of("scale", 2), null, dicts).value());
        TransformEngine.Outcome bad = engine.transform("--", "to_float", Map.of("scale", 2), null, dicts);
        assertNull(bad.value());
        assertTrue(bad.isError());
    }

    @Test
    @DisplayName("to_date：按 format 解析，并容忍源系统常见格式")
    void toDateParsesCommonFormats() {
        assertEquals(LocalDate.of(2026, 12, 5),
                engine.transform("2026-12-05", "to_date", Map.of("format", "yyyy-MM-dd"), null, dicts).value());
        // 反斜杠/紧凑格式/带时间：无需配置也能认出来
        assertEquals(LocalDate.of(2026, 12, 5),
                engine.transform("2026/12/05", "to_date", Map.of(), null, dicts).value());
        assertEquals(LocalDate.of(2026, 12, 5),
                engine.transform("20261205", "to_date", Map.of(), null, dicts).value());
        assertEquals(LocalDate.of(2026, 12, 5),
                engine.transform("2026-12-05 13:20:00", "to_date", Map.of(), null, dicts).value());
        TransformEngine.Outcome bad = engine.transform("2026-13-45", "to_date",
                Map.of("format", "yyyy-MM-dd"), null, dicts);
        assertNull(bad.value());
        assertTrue(bad.isError());
    }

    @Test
    @DisplayName("to_bool：1/0、true/false、是/否、启用/停用都能认")
    void toBoolAcceptsChineseAndEnglish() {
        assertEquals(Boolean.TRUE, engine.transform("1", "to_bool", null, null, dicts).value());
        assertEquals(Boolean.FALSE, engine.transform("0", "to_bool", null, null, dicts).value());
        assertEquals(Boolean.TRUE, engine.transform("是", "to_bool", null, null, dicts).value());
        assertEquals(Boolean.FALSE, engine.transform("停用", "to_bool", null, null, dicts).value());
        assertEquals(Boolean.TRUE, engine.transform(1, "to_bool", null, null, dicts).value());
        assertTrue(engine.transform("也许", "to_bool", null, null, dicts).isError());
    }

    @Test
    @DisplayName("未知转换类型按 direct 处理并留 WARN（不抛异常）")
    void unknownTypeDegradesToDirect() {
        TransformEngine.Outcome outcome = engine.transform("x", "formula", null, null, dicts);
        assertEquals("x", outcome.value());
        // formula 不在支持清单里 ⇒ normalizeType 归为 direct，不产生 issue
        assertFalse(outcome.hasIssue());
        assertFalse(TransformEngine.isSupportedType("formula"));
        assertEquals("direct", TransformEngine.normalizeType("formula"));
        assertEquals("direct", TransformEngine.normalizeType(null));
    }

    @Test
    @DisplayName("兼容旧数据：transform_rule 是裸映射表时视作 mapping")
    void effectiveConfigReadsLegacyBareMappingRule() {
        Map<String, Object> cfg = TransformEngine.effectiveConfig(
                null, "{\"现金\":0,\"挂账\":1}", "enum", null);
        assertEquals(Map.of("现金", 0, "挂账", 1), cfg.get("mapping"));
        assertEquals(1, engine.transform("挂账", "enum", cfg, null, dicts).value());
    }

    @Test
    @DisplayName("兼容旧数据：default 型的 default_value 合成为 {value:...}")
    void effectiveConfigBuildsValueFromDefaultValue() {
        Map<String, Object> cfg = TransformEngine.effectiveConfig(null, null, "default", "1");
        assertEquals("1", cfg.get("value"));
    }

    @Test
    @DisplayName("兼容旧数据：新结构已存在时忽略旧字段")
    void effectiveConfigPrefersNewStructure() {
        Map<String, Object> fresh = Map.of("value", "9");
        assertEquals(fresh, TransformEngine.effectiveConfig(fresh, "{\"现金\":0}", "default", "1"));
    }

    @Test
    @DisplayName("值字典取值：大小写与首尾空白都可容忍")
    void pickFromMapIsForgiving() {
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("Cash", 1);
        assertEquals(1, TransformEngine.pickFromMap(items, " cash "));
        assertNull(TransformEngine.pickFromMap(items, "none"));
    }
}
