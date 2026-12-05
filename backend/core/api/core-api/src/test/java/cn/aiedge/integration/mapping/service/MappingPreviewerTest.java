package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.dto.MappingDtos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预览单测（纯 Java）。
 *
 * <p>锁住 ① 表头/明细作用域分流、② 三条 issue 口径（必填缺失 ERROR、类型转换失败 ERROR、
 * 值字典未命中 WARN）、③ 明细数组键名兼容（details / items）。</p>
 */
class MappingPreviewerTest {

    private final TransformEngine engine = new TransformEngine();

    private final TransformEngine.ValueMapLookup dicts = code -> {
        if (!"settlement_type".equals(code)) {
            return null;
        }
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("现金", 0);
        items.put("挂账", 1);
        return items;
    };

    private final MappingPreviewer previewer = new MappingPreviewer(engine, dicts);

    @Test
    @DisplayName("表头用 HEADER 行映射，明细逐条用 DETAIL 行映射")
    void previewSplitsHeaderAndDetails() {
        List<MappingPreviewer.MappingRule> header = List.of(
                MappingPreviewer.MappingRule.of("bill_no", "billNo", "direct", null, null, null, true),
                MappingPreviewer.MappingRule.of(null, "partyType", "default", Map.of("value", "1"), null, "1", true));
        List<MappingPreviewer.MappingRule> detail = List.of(
                MappingPreviewer.MappingRule.of("gcode", "productCode", "direct", null, null, null, true),
                MappingPreviewer.MappingRule.of("qty", "quantity", "to_float",
                        Map.of("scale", 2), null, null, null));

        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("bill_no", "SO-001");
        sample.put("details", List.of(
                Map.of("gcode", "P1", "qty", "2.345"),
                Map.of("gcode", "P2", "qty", 3)));

        MappingDtos.PreviewResult result = previewer.preview(header, detail, sample);

        assertEquals("SO-001", result.getHeader().get("billNo"));
        assertEquals("1", result.getHeader().get("partyType"));
        assertEquals(2, result.getDetails().size());
        assertEquals("P1", result.getDetails().get(0).get("productCode"));
        assertEquals(2.35, result.getDetails().get(0).get("quantity"));
        assertEquals(3.0, result.getDetails().get(1).get("quantity"));
        assertTrue(result.getIssues().isEmpty(), "干净的样例不该产生问题：" + result.getIssues());
    }

    @Test
    @DisplayName("明细数组也认 sample.items（源系统两种键名都有）")
    void previewAcceptsItemsKey() {
        List<MappingPreviewer.MappingRule> detail = List.of(
                MappingPreviewer.MappingRule.of("gcode", "productCode", "direct", null, null, null, false));
        Map<String, Object> sample = Map.of("items", List.of(Map.of("gcode", "P9")));
        MappingDtos.PreviewResult result = previewer.preview(List.of(), detail, sample);
        assertEquals(1, result.getDetails().size());
        assertEquals("P9", result.getDetails().get(0).get("productCode"));
    }

    @Test
    @DisplayName("必填缺失 ⇒ ERROR（字段不落值时也要报出来）")
    void requiredMissingIsError() {
        List<MappingPreviewer.MappingRule> header = List.of(
                MappingPreviewer.MappingRule.of("bill_no", "billNo", "direct", null, null, null, true));
        MappingDtos.PreviewResult result = previewer.preview(header, List.of(), Map.of());

        assertFalse(result.getHeader().containsKey("billNo"));
        assertEquals(1, result.getIssues().size());
        MappingDtos.MappingIssue issue = result.getIssues().get(0);
        assertEquals("ERROR", issue.getLevel());
        assertEquals("billNo", issue.getField());
        assertTrue(issue.getMessage().contains("必填"));
    }

    @Test
    @DisplayName("类型转换失败 ⇒ ERROR，值不产出")
    void conversionFailureIsError() {
        List<MappingPreviewer.MappingRule> header = List.of(
                MappingPreviewer.MappingRule.of("amount", "amount", "to_float", Map.of("scale", 2), null, null, false));
        MappingDtos.PreviewResult result = previewer.preview(header, List.of(), Map.of("amount", "不是数字"));

        assertFalse(result.getHeader().containsKey("amount"));
        assertEquals(1, result.getIssues().size());
        assertEquals("ERROR", result.getIssues().get(0).getLevel());
    }

    @Test
    @DisplayName("值字典未命中 ⇒ WARN，且保留原值")
    void valueMapMissIsWarning() {
        List<MappingPreviewer.MappingRule> header = List.of(
                MappingPreviewer.MappingRule.of("settlement_type", "settlementType", "enum",
                        Map.of("valueMapCode", "settlement_type"), null, null, false));
        MappingDtos.PreviewResult result = previewer.preview(header, List.of(),
                Map.of("settlement_type", "支票"));

        assertEquals("支票", result.getHeader().get("settlementType"));
        assertEquals("WARN", result.getIssues().get(0).getLevel());
        assertTrue(result.getIssues().get(0).getMessage().contains("settlement_type"));
    }

    @Test
    @DisplayName("配了明细映射但样例没有数组 ⇒ WARN，不抛异常")
    void missingDetailArrayIsWarning() {
        List<MappingPreviewer.MappingRule> detail = List.of(
                MappingPreviewer.MappingRule.of("gcode", "productCode", "direct", null, null, null, false));
        MappingDtos.PreviewResult result = previewer.preview(List.of(), detail, Map.of("bill_no", "SO-1"));

        assertTrue(result.getDetails().isEmpty());
        assertEquals(1, result.getIssues().size());
        assertEquals("WARN", result.getIssues().get(0).getLevel());
    }

    @Test
    @DisplayName("明细行的问题下标指向明细序号，便于前端定位")
    void detailIssueCarriesRowIndex() {
        List<MappingPreviewer.MappingRule> detail = List.of(
                MappingPreviewer.MappingRule.of("qty", "quantity", "to_int", null, null, null, false));
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(Map.of("qty", "1"));
        rows.add(Map.of("qty", "坏值"));
        Map<String, Object> sample = Map.of("details", rows);

        MappingDtos.PreviewResult result = previewer.preview(List.of(), detail, sample);
        assertEquals(2, result.getDetails().size());
        assertEquals(1, result.getIssues().size());
        assertEquals(1, result.getIssues().get(0).getRowIndex());
    }

    @Test
    @DisplayName("旧配置（只有 transform_rule）经 MappingRule.of 合成后仍能预览")
    void legacyRuleStillWorksInPreview() {
        MappingPreviewer.MappingRule rule = MappingPreviewer.MappingRule.of(
                "settlement_type", "settlementType", "enum", null, "{\"现金\":0,\"挂账\":1}", null, false);
        MappingDtos.PreviewResult result = previewer.preview(
                List.of(rule), List.of(), Map.of("settlement_type", "挂账"));
        assertEquals(1, result.getHeader().get("settlementType"));
        assertTrue(result.getIssues().isEmpty());
    }
}
