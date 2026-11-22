package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.engine.FormatEngine;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.entity.SetPrintConfig;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.DocumentPrintService;
import cn.aiedge.erp.printing.service.PrintConfigService;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.spi.PrintDataProviderRegistry;
import cn.aiedge.erp.printing.support.PrintBehaviorApplier;
import cn.aiedge.erp.printing.support.PrintSummaryApplier;
import cn.aiedge.erp.printing.support.PrintTemplateOptions;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import cn.aiedge.erp.printing.support.TemplateRouting;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单据打印实现：装配器取数 → 解析模板 → 渲染 HTML。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentPrintServiceImpl implements DocumentPrintService {

    /** 模板只有发布态才对打印可见；草稿是设计器里的半成品 */
    private static final String STATUS_PUBLISHED = "PUBLISHED";

    /** 多联合并时从引擎产出的整页 HTML 里取 head 前缀与 body 内容 */
    private static final Pattern HTML_DOC = Pattern.compile(
            "^(.*?<body[^>]*>)(.*)</body>\\s*</html>\\s*$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** 「默认 > 最近更新」：库查询已排过一次，这里再排一次，避免调用方换实现后语义漂移 */
    private static final Comparator<SysPrintTemplate> TEMPLATE_PRIORITY =
            Comparator.comparing((SysPrintTemplate template) -> Boolean.TRUE.equals(template.getIsDefault()))
                    .reversed()
                    .thenComparing(SysPrintTemplate::getUpdatedAt,
                            Comparator.nullsLast(Comparator.reverseOrder()));

    private final PrintDataProviderRegistry providerRegistry;
    private final SysPrintTemplateMapper templateMapper;
    private final PrintConfigService printConfigService;
    private final FormatEngine formatEngine;
    private final ObjectMapper objectMapper;
    private final PrintTemplateSeedService templateSeedService;

    @Override
    public Set<String> supportedPageCodes() {
        return providerRegistry.pageCodes();
    }

    @Override
    public boolean supports(String pageCode) {
        return providerRegistry.supports(pageCode);
    }

    @Override
    public List<SysPrintTemplate> listPublished(String pageCode, String scene) {
        String resolvedScene = PrintTemplateScene.normalizeScene(scene);
        List<SysPrintTemplate> published = queryPublished(pageCode, resolvedScene);

        // 系统对每个业务单据/标签场景都有预置模板：租户第一次打印某页面时按需落库，
        // 不要求用户先去「初始化模板」。seed 幂等，只补缺失，不覆盖租户自建/改过的模板。
        // 这里按页面补种（该页面的 DOC 与标签场景一起），不把标签场景挡在空态。
        if (published.isEmpty()) {
            try {
                templateSeedService.seed(PrintTenantSupport.currentTenantId(), false, pageCode);
                published = queryPublished(pageCode, resolvedScene);
            } catch (Exception e) {
                // 补种失败不能把打印整体弄挂：继续按空模板返回，由调用方给出可读提示
                log.warn("按需初始化页面模板失败: pageCode={}, scene={}", pageCode, resolvedScene, e);
            }
        }
        return published;
    }

    private List<SysPrintTemplate> queryPublished(String pageCode, String scene) {
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, PrintTenantSupport.currentTenantId())
                .eq(SysPrintTemplate::getPageCode, pageCode)
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getStatus, STATUS_PUBLISHED)
                .orderByDesc(SysPrintTemplate::getIsDefault)
                .orderByDesc(SysPrintTemplate::getUpdatedAt);
        return templateMapper.selectList(wrapper);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> pageFields(String pageCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pageCode", pageCode);
        boolean supported = providerRegistry.supports(pageCode);
        body.put("supported", supported);

        Map<String, Object> sample = supported ? providerRegistry.require(pageCode).sample() : null;
        body.put("sampled", sample != null);

        List<Map<String, Object>> fields = new ArrayList<>();
        List<Map<String, Object>> itemFields = new ArrayList<>();
        if (sample != null) {
            for (Map.Entry<String, Object> entry : sample.entrySet()) {
                if (entry.getValue() instanceof List) {
                    // 明细行：列清单取自第一行，模板里用 items 循环引用
                    Object first = ((List<?>) entry.getValue()).stream().findFirst().orElse(null);
                    if (first instanceof Map) {
                        itemFields = describeFields((Map<String, Object>) first);
                    }
                    continue;
                }
                fields.add(describeField(entry.getKey(), entry.getValue()));
            }
        }
        body.put("fields", fields);
        body.put("itemFields", itemFields);
        return body;
    }

    /** 只输出字段名与类型，不带值——采样可能取到别的租户的单据 */
    private List<Map<String, Object>> describeFields(Map<String, Object> values) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            list.add(describeField(entry.getKey(), entry.getValue()));
        }
        return list;
    }

    private Map<String, Object> describeField(String name, Object value) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("field", name);
        field.put("type", valueType(value));
        return field;
    }

    private String valueType(Object value) {
        if (value instanceof Number) {
            return "number";
        }
        if (value instanceof Boolean) {
            return "boolean";
        }
        if (value instanceof List) {
            return "list";
        }
        if (value instanceof Map) {
            return "object";
        }
        return "string";
    }

    @Override
    public String previewHtml(String pageCode, Long documentId, String templateJson) {
        if (documentId == null) {
            throw BusinessException.badRequest("缺少单据主键，无法预览");
        }
        if (templateJson == null || templateJson.isBlank()) {
            throw BusinessException.badRequest("模板内容为空，无法预览");
        }
        PrintDataProvider provider = providerRegistry.require(pageCode);
        Map<String, Object> data = provider.load(documentId);
        if (data == null || data.isEmpty()) {
            throw BusinessException.notFound("单据不存在或没有可预览内容：" + pageCode + " #" + documentId);
        }
        // 与真实打印同一套数据处理：模板里的汇总/打印行为设置要在预览里也生效
        Long tenantId = PrintTenantSupport.currentTenantId();
        SetPrintConfig config = printConfigService.getOrCreate(tenantId, PrintTenantSupport.currentUserId());
        PrintTemplateOptions options = PrintTemplateOptions.parse(templateJson, objectMapper);
        applySummary(data, options, config);
        PrintBehaviorApplier.apply(data, config);
        return formatEngine.renderToHtml(templateJson, toJson(data));
    }

    @Override
    public DocumentPrintResult render(String pageCode, Long documentId, Long templateId) {
        if (documentId == null) {
            throw BusinessException.badRequest("缺少单据主键，无法打印");
        }
        PrintDataProvider provider = providerRegistry.require(pageCode);

        Map<String, Object> data = provider.load(documentId);
        if (data == null || data.isEmpty()) {
            throw BusinessException.notFound("单据不存在或没有可打印内容：" + pageCode + " #" + documentId);
        }

        Long tenantId = PrintTenantSupport.currentTenantId();
        SetPrintConfig config = printConfigService.getOrCreate(tenantId, PrintTenantSupport.currentUserId());

        // 条件路由必须用装配后的真实数据求值；指定 templateId 时跳过路由（调用方说了算）
        List<SysPrintTemplate> published = listPublished(pageCode);
        ResolvedTemplate resolved = resolveTemplate(published, templateId, pageCode, data);
        SysPrintTemplate template = resolved.template;
        PrintTemplateOptions options = resolved.options;

        // 先汇总再套打印设置：设置里的定长小数与批次效期文本要作用在汇总后的行上
        applySummary(data, options, config);
        PrintBehaviorApplier.apply(data, config);

        List<PrintTemplateOptions.CopySpec> copies = options.getCopies();
        String html = copies.isEmpty()
                ? formatEngine.renderToHtml(template.getTemplateJson(), toJson(data))
                : renderCopies(template, copies, data);

        DocumentPrintResult result = new DocumentPrintResult();
        result.setHtml(html);
        result.setTemplateId(template.getTemplateId());
        result.setTemplateName(template.getTemplateName());
        result.setPaperSize(template.getPaperSize());
        result.setPaperWidth(template.getPaperWidth());
        result.setPaperHeight(template.getPaperHeight());
        result.setDefaultTemplateId(defaultTemplateId(published));
        result.setDocumentNo(provider.documentNo(documentId));
        if (!copies.isEmpty()) {
            result.setCopies(copies.stream()
                    .map(PrintTemplateOptions.CopySpec::displayName)
                    .toList());
        }
        return result;
    }

    /**
     * 汇总明细：模板的 {@code summarize.mode} 优先于打印设置里的两个开关。
     *
     * <p>汇总结果同时写入 {@code summaryItems} 并替换 {@code items}：
     * 老模板继续用 {@code items} 也能看到汇总行，新模板想同时呈现原始/汇总可引用
     * {@code summaryItems}。没有汇总需求时不动 {@code items}，保持既有打印结果。</p>
     */
    private void applySummary(Map<String, Object> data, PrintTemplateOptions options, SetPrintConfig config) {
        PrintSummaryApplier.Mode mode = resolveSummaryMode(options, config);
        if (mode == PrintSummaryApplier.Mode.NONE) {
            return;
        }
        Object raw = data.get("items");
        if (!(raw instanceof List<?> list)) {
            log.warn("模板要求汇总打印（{}），但打印数据里没有 items 列表，已跳过", mode);
            return;
        }
        List<Map<String, Object>> items = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> row)) {
                log.warn("打印明细里存在非对象行，已跳过汇总");
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) row;
            items.add(typed);
        }

        List<Map<String, Object>> summarized = PrintSummaryApplier.summarize(items, mode);
        data.put("summaryItems", summarized);
        data.put("items", summarized);
    }

    private PrintSummaryApplier.Mode resolveSummaryMode(PrintTemplateOptions options, SetPrintConfig config) {
        String templateMode = options.getSummarizeMode();
        // 模板显式写了 mode（含 NONE）就以模板为准，不能再被租户开关覆盖
        if (templateMode != null) {
            return PrintSummaryApplier.parseMode(templateMode);
        }
        return PrintBehaviorApplier.summaryMode(config);
    }

    /**
     * 多联渲染：每联使用同一模板，仅注入 {@code copyName}/{@code copyLabel}；
     * 联间用 {@code page-break-after: always} 分页，最后一联不加。
     */
    private String renderCopies(SysPrintTemplate template,
                                List<PrintTemplateOptions.CopySpec> copies,
                                Map<String, Object> data) {
        List<String> documents = new ArrayList<>(copies.size());
        for (int index = 0; index < copies.size(); index++) {
            PrintTemplateOptions.CopySpec copy = copies.get(index);
            Map<String, Object> copyData = new LinkedHashMap<>(data);

            String label = copy.getLabel() != null ? copy.getLabel() : copy.getName();
            String name = copy.getName() != null ? copy.getName() : label;
            if (name == null || name.isBlank()) {
                name = "第" + (index + 1) + "联";
            }
            if (label == null || label.isBlank()) {
                label = name;
            }
            copyData.put("copyName", name);
            copyData.put("copyLabel", label);

            documents.add(formatEngine.renderToHtml(template.getTemplateJson(), toJson(copyData)));
        }
        return combineDocuments(documents);
    }

    /**
     * 把多份整页 HTML 合并成一份：保留首份的 head/body 标签，其余只取 body 内容。
     * 引擎每次都会输出完整文档，直接首尾相接会得到嵌套 html，浏览器行为不可靠。
     */
    private String combineDocuments(List<String> documents) {
        if (documents.size() == 1) {
            return documents.get(0);
        }

        List<String> bodies = new ArrayList<>(documents.size());
        String prefix = null;
        for (String document : documents) {
            Matcher matcher = HTML_DOC.matcher(document);
            if (!matcher.matches()) {
                log.warn("多联打印：渲染结果不是完整 HTML 文档，退化为按顺序拼接");
                return String.join("<div style=\"page-break-after:always;\"></div>", documents);
            }
            if (prefix == null) {
                prefix = matcher.group(1);
            }
            bodies.add(matcher.group(2));
        }

        StringBuilder html = new StringBuilder(prefix);
        for (int index = 0; index < bodies.size(); index++) {
            html.append("<div class=\"print-copy\" style=\"");
            if (index < bodies.size() - 1) {
                html.append("page-break-after:always;");
            }
            html.append("\">").append(bodies.get(index)).append("</div>");
        }
        html.append("</body></html>");
        return html.toString();
    }

    /**
     * 挑模板：
     * ① 调用方指定了 id → 必须命中该页面已发布的模板（防止拿 A 页面的模板打 B 页面的单据）
     * ② 没指定 → 先看条件路由命中（显式命中优先于无条件模板），都未命中才用无条件模板
     * ③ 没有任何可用模板 → 业务异常
     */
    private ResolvedTemplate resolveTemplate(List<SysPrintTemplate> published, Long templateId,
                                             String pageCode, Map<String, Object> data) {
        if (published.isEmpty()) {
            throw BusinessException.badRequest("页面「" + pageCode + "」还没有已发布的打印模板，"
                    + "请先在「打印模板」中创建并发布（草稿状态不参与打印）");
        }
        if (templateId != null) {
            for (SysPrintTemplate candidate : published) {
                if (templateId.equals(candidate.getTemplateId())) {
                    return resolved(candidate);
                }
            }
            throw BusinessException.badRequest("模板 " + templateId + " 不属于页面「" + pageCode
                    + "」或尚未发布");
        }

        List<ResolvedTemplate> routingHits = new ArrayList<>();
        List<ResolvedTemplate> unconditional = new ArrayList<>();
        for (SysPrintTemplate candidate : published) {
            ResolvedTemplate resolved = resolved(candidate);
            if (!resolved.options.isRoutingConfigured()) {
                // 没有 routing 视为无条件命中，但优先级低于显式命中
                unconditional.add(resolved);
                continue;
            }
            boolean matched;
            try {
                matched = TemplateRouting.matches(resolved.options.getRoutingRule(), data);
            } catch (Exception e) {
                log.warn("模板 {}（{}）路由求值异常，按不命中处理：{}",
                        candidate.getTemplateId(), candidate.getTemplateName(), e.getMessage());
                matched = false;
            }
            if (matched) {
                routingHits.add(resolved);
            }
        }

        if (!routingHits.isEmpty()) {
            routingHits.sort(Comparator.comparing((ResolvedTemplate entry) -> entry.template,
                    TEMPLATE_PRIORITY));
            return routingHits.get(0);
        }
        if (!unconditional.isEmpty()) {
            // listPublished 已按「默认 > 最近更新」排序，保持第一条即可
            return unconditional.get(0);
        }
        throw BusinessException.badRequest("页面「" + pageCode + "」的条件模板都不匹配当前单据，"
                + "请检查模板 routing 条件或补充一个无条件模板");
    }

    private ResolvedTemplate resolved(SysPrintTemplate template) {
        return new ResolvedTemplate(template,
                PrintTemplateOptions.parse(template.getTemplateJson(), objectMapper));
    }

    /** 模板 + 已解析的顶层选项，避免同一次渲染里重复解析 JSON */
    private static final class ResolvedTemplate {

        private final SysPrintTemplate template;
        private final PrintTemplateOptions options;

        private ResolvedTemplate(SysPrintTemplate template, PrintTemplateOptions options) {
            this.template = template;
            this.options = options;
        }
    }

    private Long defaultTemplateId(List<SysPrintTemplate> published) {
        for (SysPrintTemplate template : published) {
            if (Boolean.TRUE.equals(template.getIsDefault())) {
                return template.getTemplateId();
            }
        }
        return published.isEmpty() ? null : published.get(0).getTemplateId();
    }

    private String toJson(Map<String, Object> data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (Exception e) {
            log.error("打印数据序列化失败: {}", e.getMessage(), e);
            throw BusinessException.internalError("打印数据序列化失败：" + e.getMessage());
        }
    }
}
