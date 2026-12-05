package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.dto.MappingDtos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 映射**预览**（纯 Java，不碰数据库）。
 *
 * <p>口径（用户要求「先用样例数据看映射结果」）：</p>
 * <ul>
 *   <li>{@code scope=HEADER} 的行按 {@code sample} 顶层的键取值；</li>
 *   <li>{@code scope=DETAIL} 的行作用在 {@code sample.details}（或 {@code sample.items}）数组的
 *       每条元素上，逐条产出 {@code details[i]}；</li>
 *   <li>返回 {@code issues}：<b>必填缺失</b>（ERROR）、<b>类型转换失败</b>（ERROR）、
 *       <b>值字典未命中</b>（WARN）。</li>
 * </ul>
 *
 * <p><b>为什么预览不抛异常</b>：预览面向「配映射的人」，一条脏数据就 500 会让人无法判断
 * 到底哪一列错了。所以逐格转换、逐格收集问题，最后一次性返回。</p>
 */
public class MappingPreviewer {

    private final TransformEngine engine;

    /** 值字典解析器（预览时按 mapCode 取 items） */
    private final TransformEngine.ValueMapLookup valueMaps;

    public MappingPreviewer(TransformEngine engine, TransformEngine.ValueMapLookup valueMaps) {
        this.engine = engine == null ? new TransformEngine() : engine;
        this.valueMaps = valueMaps;
    }

    /**
     * 执行预览。
     *
     * @param headerRows 该单据类型的 HEADER 行（可为空）
     * @param detailRows 该单据类型的 DETAIL 行（可为空）
     * @param sample     样例数据
     */
    public MappingDtos.PreviewResult preview(List<MappingRule> headerRows,
                                             List<MappingRule> detailRows,
                                             Map<String, Object> sample) {
        Map<String, Object> source = sample == null ? Map.of() : sample;
        MappingDtos.PreviewResult result = new MappingDtos.PreviewResult();

        // ── 表头 ──
        if (headerRows != null && !headerRows.isEmpty()) {
            result.setHeader(applyRules(headerRows, source, 0, result.getIssues()));
        }
        // ── 明细 ──
        List<Map<String, Object>> items = extractDetails(source);
        if (detailRows != null && !detailRows.isEmpty()) {
            if (items.isEmpty()) {
                result.getIssues().add(MappingDtos.MappingIssue.warn(-1, "details",
                        "配了明细映射，但样例数据里没有 details/items 数组，明细结果为空"));
            } else {
                for (int i = 0; i < items.size(); i++) {
                    Map<String, Object> rowSource = items.get(i);
                    if (rowSource == null) {
                        rowSource = Map.of();
                    }
                    result.getDetails().add(applyRules(detailRows, rowSource, i, result.getIssues()));
                }
            }
        }
        return result;
    }

    /**
     * 把一组规则作用到一条源记录上。
     *
     * @param rules    规则
     * @param source   源记录
     * @param rowIndex 明细下标（表头用 0；用于问题定位）
     * @param issues   问题收集器
     */
    public Map<String, Object> applyRules(List<MappingRule> rules,
                                          Map<String, Object> source,
                                          int rowIndex,
                                          List<MappingDtos.MappingIssue> issues) {
        Map<String, Object> output = new LinkedHashMap<>();
        for (MappingRule rule : rules) {
            String target = rule.targetField();
            if (target == null || target.isBlank()) {
                continue;
            }
            Object raw = TransformEngine.isEmpty(rule.sourceField()) ? null : source.get(rule.sourceField());
            Map<String, Object> cfg = rule.config() == null ? Map.of() : rule.config();
            String type = TransformEngine.normalizeType(rule.transformType());

            TransformEngine.Outcome outcome = engine.transform(raw, type, cfg, rule.defaultValue(), valueMaps);
            if (outcome.hasIssue()) {
                String level = String.valueOf(outcome.issue().get("level"));
                String message = String.valueOf(outcome.issue().get("message"));
                issues.add(new MappingDtos.MappingIssue(rowIndex, target, level, message));
            }

            Object value = outcome.value();
            boolean absent = TransformEngine.isEmpty(value) && !"default".equals(type);
            if (absent) {
                // 必填缺失：这一点必须让配置者看到（否则上线后整批单据都缺这个字段）
                if (Boolean.TRUE.equals(rule.required())) {
                    issues.add(MappingDtos.MappingIssue.error(rowIndex, target,
                            "必填字段没有取到值（源字段：" + (rule.sourceField() == null || rule.sourceField().isBlank()
                                    ? "无（固定值型未配值）" : rule.sourceField()) + "）"));
                }
                continue;
            }
            if (value != null) {
                output.put(target, value);
            }
        }
        return output;
    }

    /** 明细数组：约定 {@code sample.details} 优先，其次 {@code sample.items} */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> extractDetails(Map<String, Object> sample) {
        if (sample == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String key : List.of("details", "items")) {
            Object node = sample.get(key);
            if (node instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> map) {
                        rows.add((Map<String, Object>) map);
                    } else {
                        rows.add(new LinkedHashMap<>());
                    }
                }
                return rows;
            }
        }
        return rows;
    }

    /**
     * 预览用的「一条规则」：把实体/DTO 归一化成引擎需要的形状，
     * 顺带完成旧字段（transform_rule / default_value）的兼容合成。
     */
    public record MappingRule(String sourceField,
                              String targetField,
                              String transformType,
                              Map<String, Object> config,
                              String defaultValue,
                              Boolean required) {

        public static MappingRule of(String sourceField, String targetField, String transformType,
                                     Map<String, Object> transformConfig, String transformRule,
                                     String defaultValue, Boolean required) {
            return new MappingRule(
                    sourceField,
                    targetField,
                    transformType,
                    TransformEngine.effectiveConfig(transformConfig, transformRule, transformType, defaultValue),
                    defaultValue,
                    required);
        }
    }
}
