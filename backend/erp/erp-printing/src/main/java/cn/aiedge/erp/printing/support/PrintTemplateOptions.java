package cn.aiedge.erp.printing.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模板 JSON 顶层的打印选项：条件路由、多联、汇总。
 *
 * <p>这些选项与渲染引擎无关（引擎只认 components/sections），所以只在服务层解析一次，
 * 不污染 {@code FormatEngine}。解析失败一律降级为空选项并记录 warn —— 模板是用户可编辑的
 * 数据，坏模板不能把打印接口打成 500。</p>
 */
@Slf4j
public final class PrintTemplateOptions {

    private static final Set<String> SUMMARY_MODES = Set.of("NONE", "PRODUCT_ATTR", "BATCH_EXPIRY");

    private static final PrintTemplateOptions EMPTY = new PrintTemplateOptions(
            false, null, Collections.emptyList(), null);

    /** routing 是否显式出现在模板里（区分「无条件模板」与「非法条件模板」） */
    private final boolean routingConfigured;

    /** 解析后的路由；配置非法时为 null */
    private final TemplateRouting.Rule routingRule;

    /** 多联定义；空表示单联 */
    private final List<CopySpec> copies;

    /** 汇总模式；null 表示模板未指定（回落到打印设置） */
    private final String summarizeMode;

    private PrintTemplateOptions(boolean routingConfigured, TemplateRouting.Rule routingRule,
                                 List<CopySpec> copies, String summarizeMode) {
        this.routingConfigured = routingConfigured;
        this.routingRule = routingRule;
        this.copies = copies;
        this.summarizeMode = summarizeMode;
    }

    /** 一联的展示名：模板用 {{copyName}} / {{copyLabel}} 引用 */
    public static final class CopySpec {

        private final String name;
        private final String label;

        public CopySpec(String name, String label) {
            this.name = trimToNull(name);
            this.label = trimToNull(label);
        }

        public String getName() {
            return name;
        }

        public String getLabel() {
            return label;
        }

        /** 联次展示名：优先 label，其次 name；都没有时返回空串 */
        public String displayName() {
            if (label != null) {
                return label;
            }
            return name == null ? "" : name;
        }
    }

    public static PrintTemplateOptions empty() {
        return EMPTY;
    }

    /**
     * 解析模板 JSON。任何异常都降级为空选项（不抛给调用方）。
     */
    public static PrintTemplateOptions parse(String templateJson, ObjectMapper mapper) {
        if (templateJson == null || templateJson.isBlank() || mapper == null) {
            return EMPTY;
        }
        try {
            Map<String, Object> root = mapper.readValue(templateJson,
                    new TypeReference<Map<String, Object>>() {
                    });

            Object routingRaw = root.get("routing");
            boolean routingConfigured = routingRaw != null;
            TemplateRouting.Rule routingRule = routingConfigured ? TemplateRouting.parse(routingRaw) : null;

            List<CopySpec> copies = parseCopies(root.get("copies"));
            String summarizeMode = parseSummarizeMode(root.get("summarize"));
            return new PrintTemplateOptions(routingConfigured, routingRule, copies, summarizeMode);
        } catch (Exception e) {
            log.warn("解析打印模板顶层选项失败，按无路由/单联/不汇总处理：{}", e.getMessage());
            return EMPTY;
        }
    }

    private static List<CopySpec> parseCopies(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return Collections.emptyList();
        }
        List<CopySpec> copies = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> map)) {
                log.warn("打印模板 copies 存在非对象项，已跳过");
                continue;
            }
            Object name = map.get("name");
            Object label = map.get("label");
            CopySpec spec = new CopySpec(
                    name == null ? null : String.valueOf(name),
                    label == null ? null : String.valueOf(label));
            if (spec.getName() == null && spec.getLabel() == null) {
                log.warn("打印模板 copies 有一联既没有 name 也没有 label，已跳过");
                continue;
            }
            copies.add(spec);
        }
        return copies;
    }

    private static String parseSummarizeMode(Object raw) {
        String mode = null;
        if (raw instanceof Map<?, ?> map) {
            Object value = map.get("mode");
            mode = value == null ? null : String.valueOf(value).trim().toUpperCase();
        } else if (raw instanceof String text) {
            mode = text.trim().toUpperCase();
        }
        if (mode == null || mode.isEmpty()) {
            return null;
        }
        if (!SUMMARY_MODES.contains(mode)) {
            log.warn("打印模板 summarize.mode 非法：{}，已忽略并回落到打印设置", mode);
            return null;
        }
        return mode;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public boolean isRoutingConfigured() {
        return routingConfigured;
    }

    public TemplateRouting.Rule getRoutingRule() {
        return routingRule;
    }

    public List<CopySpec> getCopies() {
        return copies;
    }

    public String getSummarizeMode() {
        return summarizeMode;
    }
}
