package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.dto.MappingDtos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发布前校验规则单测（纯 Java）。
 *
 * <p>校验是「发布」的唯一门槛：有 ERROR 就拒绝发布。这里的每条用例都对应一种
 * 「上线后必然产生错误数据」的配法，必须拦住。</p>
 */
class MappingRulesTest {

    private static final Set<String> DICTS = Set.of("settlement_type");

    @Test
    @DisplayName("干净的映射（直传 + 固定值 + 字典枚举）没有任何 issue")
    void cleanRowsHaveNoIssues() {
        List<MappingDtos.MappingRowVO> rows = List.of(
                row("HEADER", "bill_no", "billNo", "direct", null, null, true, null),
                row("HEADER", "", "partyType", "default", Map.of("value", "1"), null, true, null),
                row("HEADER", "settlement_type", "settlementType", "enum",
                        Map.of("valueMapCode", "settlement_type"), "settlement_type", false, null),
                row("DETAIL", "gcode", "productCode", "direct", null, null, true, null));

        List<MappingDtos.MappingIssue> issues = MappingRules.validate(rows, DICTS);
        assertTrue(issues.stream().noneMatch(i -> "ERROR".equals(i.getLevel())),
                "不该有 ERROR：" + issues);
        assertFalse(MappingRules.hasError(issues));
    }

    @Test
    @DisplayName("空单据类型没有任何行 ⇒ ERROR（否则发布出一套空映射）")
    void emptyRowsIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(List.of(), DICTS);
        assertTrue(MappingRules.hasError(issues));
    }

    @Test
    @DisplayName("目标字段为空 ⇒ ERROR")
    void blankTargetFieldIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "bill_no", " ", "direct", null, null, true, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.get(0).getMessage().contains("目标字段"));
    }

    @Test
    @DisplayName("非 default 类型缺源字段 ⇒ ERROR（固定值必须用 default 表达）")
    void missingSourceFieldIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "", "billNo", "direct", null, null, true, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.get(0).getMessage().contains("源字段"));
    }

    @Test
    @DisplayName("转换类型不在支持清单 ⇒ ERROR")
    void unsupportedTransformIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "bill_no", "billNo", "formula", null, null, true, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.get(0).getMessage().contains("不支持的转换类型"));
    }

    @Test
    @DisplayName("引用了不存在的值字典 ⇒ ERROR（发布后枚举全部未命中）")
    void unknownValueMapIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "settlement_type", "settlementType", "enum",
                        Map.of("valueMapCode", "not_exists", "mapping", Map.of("现金", 0)),
                        "not_exists", false, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.stream().anyMatch(i -> i.getMessage().contains("not_exists")));
    }

    @Test
    @DisplayName("枚举既无字典也无内联 mapping ⇒ ERROR")
    void enumWithoutAnyMappingIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "settlement_type", "settlementType", "enum",
                        Map.of(), null, false, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.get(0).getMessage().contains("内联 mapping"));
    }

    @Test
    @DisplayName("default 型没有固定值 ⇒ ERROR")
    void defaultWithoutValueIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "", "partyType", "default", Map.of(), null, true, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.get(0).getMessage().contains("固定值"));
    }

    @Test
    @DisplayName("同作用域下目标字段重复 ⇒ ERROR（后者会覆盖前者）")
    void duplicateTargetFieldIsError() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(List.of(
                row("HEADER", "a", "billNo", "direct", null, null, true, null),
                row("HEADER", "b", "billNo", "direct", null, null, true, null)), DICTS);
        assertTrue(MappingRules.hasError(issues));
        assertTrue(issues.stream().anyMatch(i -> i.getMessage().contains("重复") && i.getRowIndex() == 1));
    }

    @Test
    @DisplayName("表头与明细可以有同名目标字段（作用域不同，不算重复）")
    void sameTargetAcrossScopesIsAllowed() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(List.of(
                row("HEADER", "remark", "remark", "direct", null, null, false, null),
                row("DETAIL", "remark", "remark", "direct", null, null, false, null)), DICTS);
        assertFalse(MappingRules.hasError(issues));
    }

    @Test
    @DisplayName("日期格式非法 / scale 越界 ⇒ ERROR")
    void badTransformConfigIsError() {
        // ⚠️ 「yyyy-MM-dd HH」其实能被 DateTimeFormatter 接受（保留字段 H 表示输出小时），
        //    所以非法样例改用真正非法的写法：未闭合的引号。
        List<MappingDtos.MappingIssue> badFormat = MappingRules.validate(List.of(
                row("HEADER", "bill_date", "billDate", "to_date",
                        Map.of("format", "yyyy-MM-'dd"), null, false, null)), DICTS);
        assertTrue(MappingRules.hasError(badFormat));
        assertTrue(badFormat.stream().anyMatch(i -> i.getMessage().contains("日期格式")));

        List<MappingDtos.MappingIssue> badScale = MappingRules.validate(List.of(
                row("HEADER", "amount", "amount", "to_float", Map.of("scale", 99), null, false, null)), DICTS);
        assertTrue(MappingRules.hasError(badScale));
        assertTrue(badScale.stream().anyMatch(i -> i.getMessage().contains("scale")));
    }

    @Test
    @DisplayName("必填直传字段给 WARN 提醒（不阻止发布）")
    void requiredDirectIsWarn() {
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                List.of(row("HEADER", "bill_no", "billNo", "direct", null, null, true, null)), DICTS);
        assertFalse(MappingRules.hasError(issues));
        assertTrue(issues.stream().anyMatch(i -> "WARN".equals(i.getLevel()) && i.getMessage().contains("必填")));
    }

    @Test
    @DisplayName("作用域取值非法 ⇒ ERROR；空作用域按 HEADER 处理")
    void illegalScopeIsError() {
        assertTrue(MappingRules.hasError(MappingRules.validate(
                List.of(row("LINES", "bill_no", "billNo", "direct", null, null, true, null)), DICTS)));

        MappingDtos.MappingRowVO blankScope = row(null, "bill_no", "billNo", "direct", null, null, true, null);
        assertEquals("HEADER", MappingRules.scopeOf(blankScope));
    }

    // ────────────────────────── 构造辅助 ──────────────────────────

    private static MappingDtos.MappingRowVO row(String scope, String sourceField, String targetField,
                                                String transformType, Map<String, Object> config,
                                                String valueMapCode, Boolean required, Integer sortOrder) {
        MappingDtos.MappingRowVO vo = new MappingDtos.MappingRowVO();
        vo.setScope(scope);
        vo.setSourceField(sourceField);
        vo.setTargetField(targetField);
        vo.setTransformType(transformType);
        vo.setTransformConfig(config == null ? new LinkedHashMap<>() : config);
        vo.setValueMapCode(valueMapCode);
        vo.setRequired(required);
        vo.setSortOrder(sortOrder);
        vo.setBillType("601");
        return vo;
    }
}
