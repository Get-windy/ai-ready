package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.dto.MappingDtos;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 映射行的**静态校验**（不碰数据库，纯函数）。
 *
 * <p>拆出来是为了两类理由：</p>
 * <ol>
 *   <li><b>可测</b>：发布前的校验规则（必填、字段非空、转换类型合法、枚举已配置、字典存在）
 *       是这次改造的核心契约，必须能在无 Spring / 无数据库的环境里逐条断言；</li>
 *   <li><b>可复用</b>：{@code validate} 接口与 {@code publish} 前的门槛用同一份规则，
 *       避免「接口说通过、发布却被拒」的两套口径。</li>
 * </ol>
 *
 * <p>级别口径：<b>ERROR 阻止发布</b>；WARN 只提示（例如未配字典的枚举、同单据类型下
 * 目标字段重复）。用户口径是「配错映射会让所有租户的导入一起出错」，所以凡是
 * 「发布后必然产生错误数据」的都定 ERROR。</p>
 */
public final class MappingRules {

    private MappingRules() {
    }

    /**
     * 对一批映射行做静态校验。
     *
     * @param rows          映射行（DTO 形态，已含 transformConfig / valueMapCode）
     * @param valueMapCodes 当前可见的字典编码集合（用于判断引用的字典是否存在）
     * @return 问题列表（可能是空表）
     */
    public static List<MappingDtos.MappingIssue> validate(List<MappingDtos.MappingRowVO> rows,
                                                          java.util.Set<String> valueMapCodes) {
        List<MappingDtos.MappingIssue> issues = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            issues.add(MappingDtos.MappingIssue.error(-1, null, "该单据类型没有任何映射行，无法发布"));
            return issues;
        }
        for (int i = 0; i < rows.size(); i++) {
            MappingDtos.MappingRowVO row = rows.get(i);
            issues.addAll(validateRow(i, row, valueMapCodes));
        }
        // 同一单据类型 + 同一作用域下，目标字段重复 ⇒ 后写的会覆盖先写的，属于配置错误
        java.util.Map<String, Integer> seen = new java.util.LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            MappingDtos.MappingRowVO row = rows.get(i);
            if (Transformer.isBlank(row.getTargetField())) {
                continue;
            }
            String key = scopeOf(row) + "|" + row.getTargetField().trim();
            Integer previous = seen.putIfAbsent(key, i);
            if (previous != null) {
                issues.add(MappingDtos.MappingIssue.error(i, row.getTargetField(),
                        "目标字段「" + row.getTargetField() + "」与第 " + (previous + 1) + " 行重复（同一作用域内）"));
            }
        }
        return issues;
    }

    /** 单行校验 */
    public static List<MappingDtos.MappingIssue> validateRow(int index,
                                                             MappingDtos.MappingRowVO row,
                                                             java.util.Set<String> valueMapCodes) {
        List<MappingDtos.MappingIssue> issues = new ArrayList<>();
        if (row == null) {
            issues.add(MappingDtos.MappingIssue.error(index, null, "空行"));
            return issues;
        }
        String type = Transformer.normalizeType(row.getTransformType());
        Map<String, Object> cfg = row.getTransformConfig() == null ? Map.of() : row.getTransformConfig();

        if (Transformer.isBlank(row.getTargetField())) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getSourceField(), "目标字段不能为空"));
        }
        // 源字段：除 default（固定值）外都必须有源字段，否则这条映射永远产不出值
        if (!"default".equals(type) && Transformer.isBlank(row.getSourceField())) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                    "转换类型「" + type + "」必须填源字段（固定值请用 default）"));
        }
        if (!TransformEngine.isSupportedType(row.getTransformType())) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                    "不支持的转换类型：" + row.getTransformType()
                            + "，可用：" + String.join("/", TransformEngine.SUPPORTED_TYPES)));
        }
        // 作用域取值限定
        String scope = scopeOf(row);
        if (!"HEADER".equals(scope) && !"DETAIL".equals(scope)) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                    "作用域必须是 HEADER 或 DETAIL，实际：" + row.getScope()));
        }
        // 值字典存在性
        String mapCode = mapCodeOf(row, cfg);
        if (mapCode != null && valueMapCodes != null && !mapCode.isBlank() && !valueMapCodes.contains(mapCode)) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                    "引用的值字典「" + mapCode + "」不存在"));
        }
        // 枚举/查找必须配得上映射：既没有字典也没有内联 mapping ⇒ 转换必然全部未命中
        if (("enum".equals(type) || "lookup".equals(type))) {
            Object mapping = cfg.get("mapping");
            boolean hasInline = mapping instanceof Map<?, ?> m && !m.isEmpty();
            boolean hasDict = mapCode != null && !mapCode.isBlank();
            if (!hasInline && !hasDict) {
                issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                        "转换类型「" + type + "」既要配值字典（valueMapCode），也要有内联 mapping，当前两者都为空"));
            }
        }
        // 固定值型必须有值
        if ("default".equals(type) && cfg.get("value") == null && Transformer.isBlank(row.getDefaultValue())) {
            issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                    "转换类型 default 必须配固定值（transformConfig.value 或 defaultValue）"));
        }
        // 日期格式：给了就必须能被 DateTimeFormatter 解析
        if ("to_date".equals(type) && cfg.get("format") != null) {
            String fmt = String.valueOf(cfg.get("format"));
            try {
                java.time.format.DateTimeFormatter.ofPattern(fmt);
            } catch (IllegalArgumentException e) {
                issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(), "日期格式非法：" + fmt));
            }
        }
        // 小数位：必须是 0~10 的整数
        if ("to_float".equals(type) && cfg.get("scale") != null) {
            String scaleText = String.valueOf(cfg.get("scale"));
            try {
                int scale = Integer.parseInt(scaleText);
                if (scale < 0 || scale > 10) {
                    issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                            "小数位（scale）必须在 0~10 之间，实际：" + scale));
                }
            } catch (NumberFormatException e) {
                issues.add(MappingDtos.MappingIssue.error(index, row.getTargetField(),
                        "小数位（scale）必须是整数，实际：" + scaleText));
            }
        }
        // 必填提示（WARN）：必填列若既无源字段也无固定值，运行时必然缺值 —— 上面已按 ERROR 拦，
        // 这里只对「必填 + default 之外但可能全空」给出提示，便于人工复核
        if (Boolean.TRUE.equals(row.getRequired()) && "direct".equals(type)
                && Transformer.isBlank(row.getDefaultValue())) {
            issues.add(MappingDtos.MappingIssue.warn(index, row.getTargetField(),
                    "必填字段配置为直传，源值缺失时会触发「必填缺失」告警，请确认源侧一定能给出该字段"));
        }
        return issues;
    }

    /** 作用域归一化（空 ⇒ HEADER，与迁移里的默认值一致） */
    public static String scopeOf(MappingDtos.MappingRowVO row) {
        String scope = row.getScope();
        if (scope == null || scope.isBlank()) {
            return "HEADER";
        }
        return scope.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** 取该行生效的字典编码：优先 transformConfig.valueMapCode，其次列上的 valueMapCode */
    public static String mapCodeOf(MappingDtos.MappingRowVO row, Map<String, Object> cfg) {
        Object fromCfg = cfg == null ? null : cfg.get("valueMapCode");
        if (fromCfg != null && !String.valueOf(fromCfg).isBlank()) {
            return String.valueOf(fromCfg);
        }
        return row.getValueMapCode() == null || row.getValueMapCode().isBlank() ? null : row.getValueMapCode();
    }

    /** 是否含 ERROR（发布门槛） */
    public static boolean hasError(List<MappingDtos.MappingIssue> issues) {
        return issues != null && issues.stream().anyMatch(i -> "ERROR".equals(i.getLevel()));
    }

    /** 供引擎/服务共用的小工具（避免各处各写一份 isBlank） */
    static final class Transformer {
        private Transformer() {
        }

        static boolean isBlank(String text) {
            return text == null || text.isBlank();
        }

        static String normalizeType(String type) {
            return TransformEngine.normalizeType(type);
        }
    }
}
