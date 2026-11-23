package cn.aiedge.erp.printing.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/**
 * 格式化引擎实现
 *
 * 负责将模板 JSON + 数据 JSON 渲染为 HTML。
 * 支持：
 * 1. 字段值格式化（含自定义函数）
 * 2. 条码/二维码编码为 PNG 内嵌（见 {@link BarcodeImageRenderer}）
 * 3. 多组件布局输出
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FormatEngineImpl implements FormatEngine {

    private final ExpressionEvaluator expressionEvaluator;
    private final ObjectMapper objectMapper;

    @Override
    public String format(Object value, Map<String, Object> formatConfig) {
        if (formatConfig == null || formatConfig.isEmpty()) {
            return String.valueOf(value);
        }

        String type = (String) formatConfig.getOrDefault("type", "none");

        switch (type) {
            case "expression":
                return formatByExpression(value, formatConfig);
            case "date":
                return formatDate(value, formatConfig);
            case "number":
                return formatNumber(value, formatConfig);
            case "enum":
                return formatEnum(value, formatConfig);
            case "rmbUpper":
                return rmbUpper(value);
            default:
                return String.valueOf(value);
        }
    }

    private String formatByExpression(Object value, Map<String, Object> config) {
        return formatByExpression(value, config, null);
    }

    /** 函数列带整行上下文：表达式可以引用 {@code row['quantity']} 等跨列字段 */
    private String formatByExpression(Object value, Map<String, Object> config, Map<String, Object> row) {
        String expression = (String) config.get("expression");
        if (expression == null || expression.trim().isEmpty()) {
            return String.valueOf(value);
        }
        Object result = row == null
                ? expressionEvaluator.evaluate(expression, value)
                : expressionEvaluator.evaluate(expression, value, Map.of("row", row));
        return result != null ? result.toString() : "";
    }

    /**
     * 日期格式化。
     *
     * 实体里的日期字段有 {@code LocalDate} 也有 {@code LocalDateTime}，序列化后分别是
     * {@code 2026-09-02} 与 {@code 2026-09-03T00:00:00} —— 后者直接打在单据上会带个 {@code T}，
     * 所以两种都要能解析；都不是就原样返回（不制造空值）。
     */
    private String formatDate(Object value, Map<String, Object> config) {
        if (value == null) return "";
        // 简单的日期格式化，更复杂的由 expression 模式处理
        String pattern = (String) config.getOrDefault("pattern", "yyyy-MM-dd");
        String raw = value.toString();
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern(pattern);
        try {
            return java.time.LocalDateTime.parse(raw).format(fmt);
        } catch (Exception ignore) {
            // 落到 LocalDate
        }
        try {
            return java.time.LocalDate.parse(raw).format(fmt);
        } catch (Exception ignore) {
            return raw;
        }
    }

    private String formatNumber(Object value, Map<String, Object> config) {
        if (value == null) return "0";
        try {
            double num = Double.parseDouble(value.toString());
            int decimals = (int) config.getOrDefault("decimals", 2);
            boolean thousands = (boolean) config.getOrDefault("thousands", true);
            String fmt = "%." + decimals + "f";
            String result = String.format(fmt, num);
            if (thousands) {
                String[] parts = result.split("\\.");
                StringBuilder intPart = new StringBuilder(parts[0]);
                int len = intPart.length();
                for (int i = len - 3; i > 0; i -= 3) {
                    intPart.insert(i, ",");
                }
                result = intPart.toString() + (parts.length > 1 ? "." + parts[1] : "");
            }
            return result;
        } catch (Exception e) {
            return value.toString();
        }
    }

    private String formatEnum(Object value, Map<String, Object> config) {
        if (value == null) return "";
        @SuppressWarnings("unchecked")
        Map<String, String> mapping = (Map<String, String>) config.get("mapping");
        if (mapping != null && mapping.containsKey(value.toString())) {
            return mapping.get(value.toString());
        }
        return value.toString();
    }

    @Override
    public FormulaValidationResult validateExpression(String expression, Object sampleValue) {
        return expressionEvaluator.validate(expression, sampleValue);
    }

    @Override
    public String renderToHtml(String templateJson, String dataJson) {
        try {
            Map<String, Object> template = objectMapper.readValue(templateJson,
                    new TypeReference<Map<String, Object>>() {});
            Map<String, Object> data = objectMapper.readValue(dataJson,
                    new TypeReference<Map<String, Object>>() {});

            // 水印/公章是整页级装饰，价格隐藏只作用于明细单元格 —— 两条渲染路径都要带
            String overlays = buildOverlays(template);
            PriceMask priceMask = PriceMask.of(template);

            // v1：绝对坐标（freeLayout=true，或模板里只有 components）→ 旧渲染路径
            // v2：分区流式（模板里有 sections）→ 新渲染路径
            if (Boolean.TRUE.equals(template.get("freeLayout")) || !template.containsKey("sections")) {
                // 多标签排版：模板声明 labelsPerRow>1 且数据一次给了 rows 时，一张纸排多个标签
                List<Map<String, Object>> labelRows = labelSheetRows(template, data);
                if (labelRows != null) {
                    return doRenderLabelSheet(template, labelRows, priceMask);
                }
                return doRender(template, data, overlays, priceMask);
            }
            return doRenderSections(template, data, overlays, priceMask);
        } catch (Exception e) {
            log.error("渲染模板 HTML 失败", e);
            return "<html><body><p>渲染错误: " + e.getMessage() + "</p></body></html>";
        }
    }

    @SuppressWarnings("unchecked")
    private String doRender(Map<String, Object> template, Map<String, Object> data,
                            String overlays, PriceMask priceMask) {
        // 纸型与边距要在拼样式之前取到：@page 需要纸型
        String paperSize = (String) template.getOrDefault("paperSize", "A4");
        Number paperWidth = (Number) template.get("paperWidth");
        Number paperHeight = (Number) template.get("paperHeight");

        Number marginTop = (Number) template.getOrDefault("marginTop", 10);
        Number marginBottom = (Number) template.getOrDefault("marginBottom", 10);
        Number marginLeft = (Number) template.getOrDefault("marginLeft", 10);
        Number marginRight = (Number) template.getOrDefault("marginRight", 10);

        // 套打偏移（mm）：整体平移内容，用于校准针式打印机走纸与定位偏差
        double offsetX = numOf(template.get("offsetX"), 0);
        double offsetY = numOf(template.get("offsetY"), 0);

        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html><head>");
        html.append("<meta charset=\"utf-8\">");
        html.append("<style>");
        // 不声明 @page 时浏览器按默认 A4 + 默认页边距排版，套打位置会随驱动漂移
        html.append("@page { size: ").append(pageCssSize(paperSize, paperWidth, paperHeight))
                .append("; margin: 0; }");
        html.append("* { margin: 0; padding: 0; box-sizing: border-box; }");
        html.append("body { font-family: 'SimSun', 'Microsoft YaHei', sans-serif; ");
        html.append("  font-size: 12px; color: #333; ");
        html.append("  -webkit-print-color-adjust: exact; print-color-adjust: exact; }");
        html.append("table { border-collapse: collapse; width: 100%; }");
        html.append("td, th { border: 1px solid #ccc; padding: 4px 6px; text-align: left; }");
        // 明细超过一页时：表头在每页顶部重印、单行不被拦腰截断
        html.append("thead { display: table-header-group; }");
        html.append("tr { page-break-inside: avoid; }");
        html.append(".barcode-placeholder { display: inline-block; border: 1px dashed #999; ");
        html.append("  padding: 10px 20px; background: #f5f5f5; text-align: center; ");
        html.append("  font-size: 11px; color: #666; }");
        html.append(".qrcode-placeholder { display: inline-block; border: 1px dashed #999; ");
        html.append("  padding: 15px; background: #f5f5f5; text-align: center; }");
        html.append("</style></head><body>");

        if ("CUSTOM".equals(paperSize) && paperWidth != null && paperHeight != null) {
            html.append("<div style=\"width:").append(paperWidth).append("mm;");
            html.append("height:").append(paperHeight).append("mm;");
        } else {
            html.append("<div style=\"width:190mm;min-height:277mm;");
        }
        html.append("padding:").append(marginTop).append("mm ")
                .append(marginRight).append("mm ")
                .append(marginBottom).append("mm ")
                .append(marginLeft).append("mm;");
        html.append("position:relative;");
        if (offsetX != 0 || offsetY != 0) {
            html.append("left:").append(fmt(offsetX)).append("mm;");
            html.append("top:").append(fmt(offsetY)).append("mm;");
        }
        // 辅助背景图（套打底图），与分区模板同一口径
        String freeBgImage = safeBackgroundUrl(str(template.get("backgroundImage"), ""));
        if (!freeBgImage.isBlank()) {
            double bgOpacity = Math.max(0.05, Math.min(numOf(template.get("backgroundOpacity"), 0.25), 1));
            double overlay = 1 - bgOpacity;
            html.append("background-image:linear-gradient(rgba(255,255,255,").append(fmt(overlay))
                    .append("),rgba(255,255,255,").append(fmt(overlay)).append(")),url('")
                    .append(freeBgImage).append("');")
                    .append("background-size:100% 100%,contain;background-position:center;")
                    .append("background-repeat:no-repeat;");
        }
        html.append("\">");

        // 渲染组件
        List<Map<String, Object>> components = (List<Map<String, Object>>) template.getOrDefault("components", new ArrayList<>());
        for (Map<String, Object> comp : components) {
            html.append(renderComponent(comp, data, priceMask));
        }

        // 水印/公章叠在内容之上；容器本身 position:relative，绝对定位以整张纸为基准
        html.append(overlays);
        html.append("</div></body></html>");
        return html.toString();
    }

    /**
     * 多标签排版的启用条件：模板 `labelsPerRow > 1`，且数据一次给了 `rows`（或 `items`）数组。
     * 不满足时返回 null，单标签逐张打印的路径完全不变。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> labelSheetRows(Map<String, Object> template, Map<String, Object> data) {
        if (intOf(template.get("labelsPerRow"), 1) <= 1) {
            return null;
        }
        Object raw = data.containsKey("rows") ? data.get("rows") : data.get("items");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map) {
                rows.add((Map<String, Object>) item);
            }
        }
        return rows.isEmpty() ? null : rows;
    }

    /**
     * 一张纸排多个标签（标签纸/不干胶：每行 N 个，自动换行与分页）。
     *
     * <p>每个标签是一个 `position:relative` 的单元格，模板里的组件仍是相对标签的 mm 绝对坐标，
     * 直接复用 {@link #renderComponent}；标签之间用 `labelGapX/Y` 控制间距。
     * 每页能放 `每行数 × 可放行数`，超出自动分页。</p>
     */
    @SuppressWarnings("unchecked")
    private String doRenderLabelSheet(Map<String, Object> template,
                                      List<Map<String, Object>> rows,
                                      PriceMask priceMask) {
        String paperSize = str(template.get("paperSize"), "CUSTOM");
        double[] paper = paperMm(paperSize);
        double pageW = numOf(template.get("paperWidth"), numOf(template.get("pageWidth"), paper[0]));
        double pageH = numOf(template.get("paperHeight"), numOf(template.get("pageHeight"), paper[1]));

        Map<String, Object> margin = (Map<String, Object>) template.get("margin");
        double mt = margin != null ? numOf(margin.get("top"), 0) : numOf(template.get("marginTop"), 0);
        double mr = margin != null ? numOf(margin.get("right"), 0) : numOf(template.get("marginRight"), 0);
        double mb = margin != null ? numOf(margin.get("bottom"), 0) : numOf(template.get("marginBottom"), 0);
        double ml = margin != null ? numOf(margin.get("left"), 0) : numOf(template.get("marginLeft"), 0);

        int perRow = Math.max(1, intOf(template.get("labelsPerRow"), 1));
        double gapX = Math.max(0, numOf(template.get("labelGapX"), 2));
        double gapY = Math.max(0, numOf(template.get("labelGapY"), 2));
        double usableW = Math.max(1, pageW - ml - mr);
        double usableH = Math.max(1, pageH - mt - mb);

        double labelW = numOf(template.get("labelWidth"), 0);
        if (labelW <= 0) {
            labelW = Math.max(1, (usableW - gapX * (perRow - 1)) / perRow);
        }
        double labelH = numOf(template.get("labelHeight"), 0);
        if (labelH <= 0) {
            labelH = usableH;
        }
        int perCol = Math.max(1, (int) Math.floor((usableH + gapY) / Math.max(1, labelH + gapY)));
        int perPage = perRow * perCol;
        int totalPages = (rows.size() + perPage - 1) / perPage;

        List<Map<String, Object>> components = (List<Map<String, Object>>)
                template.getOrDefault("components", new ArrayList<>());

        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>");
        html.append("@page{size:").append(pageCssSize(paperSize, pageW, pageH)).append(";margin:0;}");
        html.append("*{margin:0;padding:0;box-sizing:border-box;}");
        html.append("body{font-family:'SimSun','Microsoft YaHei',sans-serif;font-size:12px;color:#000;background:#fff;");
        html.append("-webkit-print-color-adjust:exact;print-color-adjust:exact;}");
        html.append(".print-page{background:#fff;}");
        html.append(".label-grid{font-size:0;line-height:0;}");
        html.append(".label-cell{display:inline-block;vertical-align:top;position:relative;")
                .append("overflow:hidden;line-height:normal;font-size:12px;}");
        html.append("</style></head><body>");

        for (int p = 0; p < totalPages; p++) {
            html.append("<div class=\"print-page\" style=\"width:").append(fmt(pageW)).append("mm;");
            html.append("height:").append(fmt(pageH)).append("mm;");
            html.append("padding:").append(fmt(mt)).append("mm ").append(fmt(mr)).append("mm ")
                    .append(fmt(mb)).append("mm ").append(fmt(ml)).append("mm;");
            html.append("position:relative;overflow:hidden;");
            if (p < totalPages - 1) {
                html.append("page-break-after:always;");
            }
            html.append("\"><div class=\"label-grid\">");

            int start = p * perPage;
            int end = Math.min(start + perPage, rows.size());
            for (int i = start; i < end; i++) {
                html.append("<div class=\"label-cell\" style=\"width:").append(fmt(labelW)).append("mm;");
                html.append("height:").append(fmt(labelH)).append("mm;");
                html.append("margin:0 ").append(fmt(gapX)).append("mm ").append(fmt(gapY)).append("mm 0;\">");
                for (Map<String, Object> comp : components) {
                    html.append(renderComponent(comp, rows.get(i), priceMask));
                }
                html.append("</div>");
            }
            html.append("</div></div>");
        }
        html.append("</body></html>");
        return html.toString();
    }

    @SuppressWarnings("unchecked")
    private String renderComponent(Map<String, Object> comp, Map<String, Object> data, PriceMask priceMask) {
        String type = (String) comp.getOrDefault("type", "label");
        Number x = (Number) comp.getOrDefault("x", 0);
        Number y = (Number) comp.getOrDefault("y", 0);
        Number w = (Number) comp.getOrDefault("w", 100);
        Number h = (Number) comp.getOrDefault("h", 20);
        String field = (String) comp.get("field");
        Map<String, Object> style = new HashMap<>();
        Object rawStyle = comp.get("style");
        if (rawStyle instanceof Map) {
            style.putAll((Map<String, Object>) rawStyle);
        }
        // 设计器把字号/粗细/对齐写在组件顶层（便于画布直接渲染）；引擎按 style 白名单读取，
        // 这里补一层兜底，否则用户在设计器里改了字号/居中，打印出来仍是默认。
        for (String key : List.of("fontSize", "fontWeight", "fontFamily", "color",
                "backgroundColor", "textAlign", "border", "padding", "fontStyle", "lineHeight")) {
            if (comp.get(key) != null && !style.containsKey(key)) {
                style.put(key, comp.get(key));
            }
        }
        // 自动换行：默认换行；显式 wrapText=false 时才单行截断
        Object wrapText = comp.get("wrapText");
        if (wrapText != null && ("label".equals(type) || "field".equals(type))
                && !style.containsKey("whiteSpace")) {
            style.put("whiteSpace", Boolean.TRUE.equals(wrapText) ? "normal" : "nowrap");
        }
        Map<String, Object> formatConfig = (Map<String, Object>) comp.get("formatConfig");

        String inlineStyle = buildStyle(style, x, y, w, h);

        switch (type) {
            case "label":
                return renderLabel(comp, inlineStyle);
            case "field":
                return renderField(comp, field, data, formatConfig, inlineStyle);
            case "table":
                return renderTable(comp, data, inlineStyle, priceMask);
            case "barcode":
                return renderBarcode(comp, field, data, inlineStyle);
            case "qrcode":
                return renderQrcode(comp, field, data, inlineStyle);
            case "image":
                return renderImage(comp, inlineStyle);
            case "line":
                return "<hr style=\"" + inlineStyle + "border:0;border-top:1px solid #333;\">";
            default:
                return "<div style=\"" + inlineStyle + "\">未知组件</div>";
        }
    }

    private String renderLabel(Map<String, Object> comp, String style) {
        String text = (String) comp.getOrDefault("content", "");
        return "<div style=\"" + style + "\">" + escapeHtml(text) + "</div>";
    }

    private String renderField(Map<String, Object> comp, String field,
                                Map<String, Object> data, Map<String, Object> formatConfig,
                                String style) {
        Object rawValue = null;
        if (field != null && data.containsKey(field)) {
            rawValue = data.get(field);
        }

        String displayValue;
        if (formatConfig != null && !formatConfig.isEmpty()) {
            displayValue = format(rawValue, formatConfig);
        } else {
            displayValue = rawValue != null ? rawValue.toString() : "";
        }

        // 自由布局的字段可选「显示名称」：只改变打印出来的名称，绑定字段 field 不变。
        // 分区模板的 label 由 renderFieldGrid 处理；这里补自由布局，保持两套模板口径一致。
        Object labelObj = comp.get("label");
        String label = labelObj == null ? "" : labelObj.toString().trim();
        String prefix = "";
        if (!label.isEmpty()) {
            String labelText = label.endsWith("：") || label.endsWith(":") ? label : label + "：";
            prefix = escapeHtml(labelText);
        }

        return "<div style=\"" + style + "\">" + prefix + escapeHtml(displayValue) + "</div>";
    }

    @SuppressWarnings("unchecked")
    private String renderTable(Map<String, Object> comp, Map<String, Object> data, String style,
                               PriceMask priceMask) {
        String field = (String) comp.get("field");
        List<Map<String, Object>> columns = (List<Map<String, Object>>) comp.getOrDefault("columns", new ArrayList<>());

        if (columns.isEmpty()) {
            return "<div style=\"" + style + "\">表格（未配置列）</div>";
        }

        boolean border = !Boolean.FALSE.equals(comp.get("border"));
        String cellStyle = border ? "border:1px solid #333;padding:2px 4px;" : "padding:2px 4px;";

        StringBuilder table = new StringBuilder();
        table.append("<table style=\"").append(style)
                .append("border-collapse:collapse;table-layout:fixed;\">");
        table.append("<colgroup>");
        for (Map<String, Object> col : columns) {
            String colWidth = str(col.get("width"), "");
            if (colWidth.isEmpty() || "auto".equalsIgnoreCase(colWidth)) {
                table.append("<col>");
            } else {
                table.append("<col style=\"width:").append(escapeHtml(colWidth)).append("\">");
            }
        }
        table.append("</colgroup>");
        table.append("<thead><tr>");
        for (Map<String, Object> col : columns) {
            String header = str(col.get("header"), "");
            table.append("<th style=\"").append(cellStyle)
                    .append("font-weight:bold;text-align:").append(freeTableAlign(col)).append(";\">")
                    .append(escapeHtml(header)).append("</th>");
        }
        table.append("</tr></thead><tbody>");

        // 从数据中获取表格行
        List<Map<String, Object>> rows = new ArrayList<>();
        if (field != null && data.get(field) instanceof List) {
            rows = (List<Map<String, Object>>) data.get(field);
        }

        for (Map<String, Object> row : rows) {
            table.append("<tr>");
            for (Map<String, Object> col : columns) {
                String colField = (String) col.get("field");
                Object cellValue = colField != null ? row.get(colField) : "";
                String display = cellValue != null ? cellValue.toString() : "";
                // 价格隐藏只替换明细单元格，列定义/合计逻辑不动（合计仍按原值算）
                if (priceMask.matches(colField, str(col.get("header"), ""))) {
                    display = priceMask.replacement();
                }
                table.append("<td style=\"").append(cellStyle)
                        .append("text-align:").append(freeTableAlign(col)).append(";\">")
                        .append(escapeHtml(display)).append("</td>");
            }
            table.append("</tr>");
        }

        table.append("</tbody></table>");
        return table.toString();
    }

    /** 条码：默认 CODE128，模板可用 barcodeFormat 指定（CODE39/EAN13/ITF/UPCA/CODE93…）。 */
    private String renderBarcode(Map<String, Object> comp, String field,
                                 Map<String, Object> data, String style) {
        String value = field != null && data.containsKey(field) ? String.valueOf(data.get(field)) : "";
        String image = BarcodeImageRenderer.toDataUri(value, str(comp.get("barcodeFormat"), "CODE128"), 360, 96);
        if (image == null) {
            return renderCodePlaceholder("barcode-placeholder", "[条码]", value, style, 16);
        }
        return "<div style=\"" + style + "\">"
                + "<img src=\"" + image + "\" style=\"width:100%;height:100%;object-fit:contain;\">"
                + "</div>";
    }

    /** 二维码：内容较长（如整单 JSON）时由组件自身宽高控制显示大小。 */
    private String renderQrcode(Map<String, Object> comp, String field,
                                Map<String, Object> data, String style) {
        String value = field != null && data.containsKey(field) ? String.valueOf(data.get(field)) : "";
        String image = BarcodeImageRenderer.toDataUri(value, "QR_CODE", 240, 240);
        if (image == null) {
            return renderCodePlaceholder("qrcode-placeholder", "[二维码]", value, style, 10);
        }
        return "<div style=\"" + style + "\">"
                + "<img src=\"" + image + "\" style=\"width:100%;height:100%;object-fit:contain;\">"
                + "</div>";
    }

    /** 编码失败（值为空或不符合该码制校验规则）时退化为占位符，保证整页单据仍可打印。 */
    private String renderCodePlaceholder(String cssClass, String label, String value,
                                         String style, int fontSizePx) {
        return "<div class=\"" + cssClass + "\" style=\"" + style + "\">"
                + "<div>" + label + "</div>"
                + "<div style=\"font-size:" + fontSizePx + "px;letter-spacing:2px;\">"
                + escapeHtml(value) + "</div>"
                + "</div>";
    }

    /** @page size 值：CUSTOM 用模板给的毫米尺寸，其余用标准纸型名。 */
    private String pageCssSize(String paperSize, Number paperWidth, Number paperHeight) {
        if ("CUSTOM".equals(paperSize) && paperWidth != null && paperHeight != null) {
            return fmt(paperWidth.doubleValue()) + "mm " + fmt(paperHeight.doubleValue()) + "mm";
        }
        return paperSize == null || paperSize.isEmpty() ? "A4" : paperSize.replace("\"", "");
    }

    private String renderImage(Map<String, Object> comp, String style) {
        String src = (String) comp.getOrDefault("src", "");
        if (src.isEmpty()) {
            return "<div style=\"" + style + "background:#eee;text-align:center;line-height:40px;\">图片</div>";
        }
        return "<img src=\"" + escapeHtml(src) + "\" style=\"" + style + "\">";
    }

    private String buildStyle(Map<String, Object> style, Number x, Number y, Number w, Number h) {
        StringBuilder sb = new StringBuilder();
        sb.append("position:absolute;");
        sb.append("left:").append(x).append("mm;");
        sb.append("top:").append(y).append("mm;");
        // 外部导入的模板常见 w=0 / h=0（ql361 迁移出来的明细表就是 w=0,h=0）。
        // 旧逻辑直接输出 width:0mm，整块内容被「合法地」隐藏 —— 表现为「明细表没了」。
        // 这里把非正尺寸当作「自动」：宽度铺满到容器右边界，高度由内容决定。
        if (w != null && w.doubleValue() > 0) {
            sb.append("width:").append(w).append("mm;");
        } else {
            sb.append("right:0;");
        }
        if (h != null && h.doubleValue() > 0) {
            sb.append("min-height:").append(h).append("mm;");
        }

        if (style != null) {
            appendStyleProp(sb, style, "fontSize", "font-size", "px");
            appendStyleProp(sb, style, "fontWeight", "font-weight");
            appendStyleProp(sb, style, "fontFamily", "font-family");
            appendStyleProp(sb, style, "color", "color");
            appendStyleProp(sb, style, "backgroundColor", "background-color");
            appendStyleProp(sb, style, "textAlign", "text-align");
            appendStyleProp(sb, style, "border", "border");
            appendStyleProp(sb, style, "padding", "padding");
            appendStyleProp(sb, style, "fontStyle", "font-style");
            appendStyleProp(sb, style, "textDecoration", "text-decoration");
            appendStyleProp(sb, style, "whiteSpace", "white-space");
            appendStyleProp(sb, style, "wordBreak", "word-break");
        }

        return sb.toString();
    }

    private void appendStyleProp(StringBuilder sb, Map<String, Object> style, String key, String cssKey) {
        appendStyleProp(sb, style, key, cssKey, null);
    }

    private void appendStyleProp(StringBuilder sb, Map<String, Object> style, String key, String cssKey, String unit) {
        if (style.containsKey(key)) {
            Object val = style.get(key);
            if (val != null) {
                sb.append(cssKey).append(":").append(val);
                if (unit != null && !(val instanceof String && ((String) val).endsWith(unit))) {
                    sb.append(unit);
                }
                sb.append(";");
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // v2 分区流式渲染
    //
    // 与 v1（绝对坐标）的分工：
    //   v1 freeLayout=true  → 套打/固定版面，x/y/w/h 全部由模板给死
    //   v2 sections         → 分区流式，坐标由引擎按 12 栅格 + 分页算出来
    //
    // 为什么坚持 table + inline style：
    //   最终走浏览器打印 / wkhtmltopdf 这类老 WebKit，Flexbox、Grid、
    //   CSS 变量一律不可靠；table 的 <thead> 每页重印是原生行为，最稳。
    // ══════════════════════════════════════════════════════════════════════

    /** 中文大写数字 / 节权 / 子权（金额大写与序号无关，纯 4 位一组） */
    private static final String[] RMB_DIGITS = {"零", "壹", "贰", "叁", "肆", "伍", "陆", "柒", "捌", "玖"};
    private static final String[] RMB_SUB = {"", "拾", "佰", "仟"};
    private static final String[] RMB_SEC = {"", "万", "亿", "万亿"};

    /**
     * 分区渲染入口。
     *
     * 页结构（每页一个 .print-page 块，固定纸高 + overflow:hidden，页间 page-break-after）：
     *   pageHeader(每页) → docHeader(仅首页) → items(本页明细 + 末页合计) → summary(仅末页) → pageFooter(每页)
     */
    @SuppressWarnings("unchecked")
    private String doRenderSections(Map<String, Object> template, Map<String, Object> data,
                                    String overlays, PriceMask priceMask) {
        Map<String, Object> sections = (Map<String, Object>) template.getOrDefault("sections", new HashMap<>());

        // ── 纸张与页边距 ──
        String paperSize = str(template.get("paperSize"), "A4");
        double[] paper = paperMm(paperSize);
        double pageW = numOf(template.get("pageWidth"), paper[0]);
        double pageH = numOf(template.get("pageHeight"), paper[1]);
        Map<String, Object> margin = (Map<String, Object>) template.get("margin");
        double mt = margin != null ? numOf(margin.get("top"), 10) : numOf(template.get("marginTop"), 10);
        double mr = margin != null ? numOf(margin.get("right"), 10) : numOf(template.get("marginRight"), 10);
        double mb = margin != null ? numOf(margin.get("bottom"), 10) : numOf(template.get("marginBottom"), 10);
        double ml = margin != null ? numOf(margin.get("left"), 10) : numOf(template.get("marginLeft"), 10);

        // 针式套打：整体毫米级偏移（与 v1 绝对坐标路径同一口径）
        double offsetX = numOf(template.get("offsetX"), 0);
        double offsetY = numOf(template.get("offsetY"), 0);
        // 连续纸 / 小票：不按纸高切页，明细全部落在一页（高度随内容）
        boolean noPaging = Boolean.TRUE.equals(template.get("noPaging"));

        Map<String, Object> headerCfg = (Map<String, Object>) sections.get("pageHeader");
        Map<String, Object> docCfg = (Map<String, Object>) sections.get("docHeader");
        Map<String, Object> itemsCfg = (Map<String, Object>) sections.get("items");
        Map<String, Object> summaryCfg = (Map<String, Object>) sections.get("summary");
        Map<String, Object> footerCfg = (Map<String, Object>) sections.get("pageFooter");

        // ── 明细数据 ──
        List<Map<String, Object>> allRows = new ArrayList<>();
        if (itemsCfg != null) {
            String itemsField = str(itemsCfg.get("field"), "items");
            Object raw = data.get(itemsField);
            if (raw instanceof List) {
                for (Object o : (List<Object>) raw) {
                    if (o instanceof Map) {
                        allRows.add((Map<String, Object>) o);
                    }
                }
            }
        }
        boolean emptyWhenNoData = itemsCfg == null || !Boolean.FALSE.equals(itemsCfg.get("emptyWhenNoData"));
        boolean renderTable = itemsCfg != null && !itemsCfg.isEmpty()
                && (!allRows.isEmpty() || !emptyWhenNoData);

        // ── 每页行数：>0 用模板给的（套打），=0 按纸高自动估算 ──
        int rowsPerPage = itemsCfg != null ? intOf(itemsCfg.get("rowsPerPage"), 0) : 0;
        if (rowsPerPage <= 0) {
            double usable = pageH - mt - mb;
            double rowH = itemsCfg != null ? numOf(itemsCfg.get("rowHeight"), 8) : 8;
            double occupied = flowHeight(headerCfg) + gridHeight(docCfg) + flowHeight(footerCfg)
                    + gridHeight(summaryCfg) + 8 /* 表头 */;
            int auto = (int) Math.floor((usable - occupied) / Math.max(4, rowH));
            rowsPerPage = Math.max(1, Math.min(auto, 200));
        }
        boolean fillBlank = itemsCfg != null && Boolean.TRUE.equals(itemsCfg.get("fillBlankRows"));
        if (noPaging) {
            // 一页装下全部明细：不再按纸高估算
            rowsPerPage = Math.max(allRows.size(), 1);
        }

        List<List<Map<String, Object>>> pages = applyRowPaging(allRows, rowsPerPage, fillBlank);
        int totalPages = pages.size();

        boolean headerRepeat = headerCfg == null || !Boolean.FALSE.equals(headerCfg.get("repeat"));
        boolean footerRepeat = footerCfg == null || !Boolean.FALSE.equals(footerCfg.get("repeat"));

        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>");
        html.append("@page{size:").append(fmt(pageW)).append("mm ").append(fmt(pageH)).append("mm;margin:0;}");
        html.append("*{margin:0;padding:0;box-sizing:border-box;}");
        html.append("body{font-family:'SimSun','宋体','Microsoft YaHei',sans-serif;font-size:12px;color:#000;background:#fff;");
        // 辅助背景图（套打底图）需要浏览器打印背景，否则纸上只有文字
        html.append("-webkit-print-color-adjust:exact;print-color-adjust:exact;}");
        html.append(".print-page{background:#fff;font-size:12px;");
        html.append("-webkit-print-color-adjust:exact;print-color-adjust:exact;}");
        html.append("table{border-collapse:collapse;}");
        html.append("td,th{font-size:12px;vertical-align:middle;word-break:break-all;}");
        html.append("thead{display:table-header-group;}");
        html.append("</style></head><body>");

        for (int p = 0; p < totalPages; p++) {
            boolean first = p == 0;
            boolean last = p == totalPages - 1;
            html.append("<div class=\"print-page\" style=\"width:").append(fmt(pageW)).append("mm;");
            if (noPaging) {
                // 连续纸：高度随内容，不裁剪超出部分
                html.append("min-height:").append(fmt(pageH)).append("mm;height:auto;");
            } else {
                html.append("height:").append(fmt(pageH)).append("mm;");
            }
            html.append("padding:").append(fmt(mt)).append("mm ").append(fmt(mr)).append("mm ")
                    .append(fmt(mb)).append("mm ").append(fmt(ml)).append("mm;");
            html.append(noPaging ? "position:relative;" : "position:relative;overflow:hidden;");
            if (offsetX != 0 || offsetY != 0) {
                html.append("left:").append(fmt(offsetX)).append("mm;");
                html.append("top:").append(fmt(offsetY)).append("mm;");
            }
            // 辅助背景图：白色蒙层 + 底图，用 background-image 而不是叠加层，避免盖住内容
            String bgImage = safeBackgroundUrl(str(template.get("backgroundImage"), ""));
            if (!bgImage.isBlank()) {
                double bgOpacity = Math.max(0.05, Math.min(numOf(template.get("backgroundOpacity"), 0.25), 1));
                double overlay = 1 - bgOpacity;
                html.append("background-image:linear-gradient(rgba(255,255,255,").append(fmt(overlay))
                        .append("),rgba(255,255,255,").append(fmt(overlay)).append(")),url('")
                        .append(bgImage).append("');")
                        .append("background-size:100% 100%,contain;background-position:center;")
                        .append("background-repeat:no-repeat;");
            }
            if (!last) {
                html.append("page-break-after:always;");
            }
            html.append("\">");

            if (headerCfg != null && !headerCfg.isEmpty() && (first || headerRepeat)) {
                html.append("<div style=\"position:relative;")
                        .append(headerCfg.get("height") != null
                                ? "height:" + fmt(numOf(headerCfg.get("height"), 0)) + "mm;overflow:hidden;" : "")
                        .append("\">")
                        .append(renderFlowSection(headerCfg, data, p + 1, totalPages))
                        .append("</div>");
            }
            if (docCfg != null && !docCfg.isEmpty() && first) {
                html.append(renderFieldGrid(docCfg, data));
            }
            if (renderTable) {
                html.append(renderItemsTable(itemsCfg, resolveColumns(itemsCfg, data),
                        pages.get(p), allRows, last, priceMask));
            }
            if (summaryCfg != null && !summaryCfg.isEmpty() && last) {
                html.append(renderFieldGrid(summaryCfg, data));
            }
            if (footerCfg != null && !footerCfg.isEmpty() && (first || footerRepeat)) {
                html.append(renderPageFooter(footerCfg, data, p + 1, totalPages));
            }
            // 水印/公章逐页叠加：每页是独立的固定纸高容器，绝对定位不会跨页漂移
            html.append(overlays);
            html.append("</div>");
        }

        html.append("</body></html>");
        return html.toString();
    }

    /** 单据头 / 合计区：字段按栅格自动排布，不用算坐标 */
    @SuppressWarnings("unchecked")
    private String renderFieldGrid(Map<String, Object> cfg, Map<String, Object> data) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) cfg.getOrDefault("items", new ArrayList<>());
        if (items.isEmpty()) {
            return "";
        }
        int columns = Math.max(1, intOf(cfg.get("columns"), 12));
        int labelSpan = Math.max(1, intOf(cfg.get("labelSpan"), 1));
        // 单据头 / 合计区默认不画格子线：业务单据的标题、客户信息、签字栏是「文本块」，
        // 不是明细表；一律加 1px 边框会把表头和表尾打成一张张表格（用户 2026-11-19 反馈）。
        // 需要表格化外观的模板（如凭证、资产卡片）显式写 "border": true。
        boolean border = Boolean.TRUE.equals(cfg.get("border"));
        String bd = border ? "border:1px solid #333;" : "";
        // 无边框时给足行内留白：表头是文本块，不是格子；紧凑的 3px/5px 会让「标签值标签值」
        // 粘在一起，A4 上很难读。有边框时保持原来的紧凑格线。
        String base = border ? bd + "padding:3px 5px;" : "padding:4px 10px;line-height:1.55;";

        StringBuilder sb = new StringBuilder();
        sb.append("<table style=\"width:100%;table-layout:fixed;border-collapse:collapse;")
                .append(bd).append("\">");

        for (List<Map<String, Object>> rowItems : layoutGrid(items, columns)) {
            int used = rowItems.stream().mapToInt(it -> Math.max(1, intOf(it.get("span"), 1))).sum();
            sb.append("<tr>");
            for (Map<String, Object> it : rowItems) {
                int span = Math.max(1, intOf(it.get("span"), 1));
                String type = str(it.get("type"), "field");
                String extra = styleCss(styleOf(it));
                if ("label".equals(type)) {
                    sb.append("<td colspan=\"").append(span).append("\" style=\"").append(base)
                            .append(extra).append("\">")
                            .append(escapeHtml(str(it.get("content"), ""))).append("</td>");
                    continue;
                }
                int ls = Math.min(labelSpan, Math.max(1, span - 1));
                int vs = Math.max(1, span - ls);
                String label = str(it.get("label"), "");
                if (!label.isEmpty()) {
                    // 标签统一带全角冒号：表头是「客户名称：xxx」的阅读习惯，而不是两段文字贴在一起
                    String labelText = label.endsWith("：") || label.endsWith(":")
                            ? label : label + "：";
                    sb.append("<td colspan=\"").append(ls).append("\" style=\"").append(base)
                            .append("text-align:right;white-space:nowrap;color:#555;\">")
                            .append(escapeHtml(labelText)).append("</td>");
                } else {
                    vs += ls;
                }
                String value = cellValue(it, data);
                sb.append("<td colspan=\"").append(vs).append("\" style=\"").append(base)
                        .append(extra).append("\">")
                        .append(value.isEmpty() ? "&nbsp;" : escapeHtml(value)).append("</td>");
            }
            int filler = columns - used;
            if (filler > 0) {
                sb.append("<td colspan=\"").append(filler).append("\" style=\"").append(bd)
                        .append("\">&nbsp;</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</table>");
        return sb.toString();
    }

    /**
     * 明细表的列从哪来。
     *
     * <p>两种模式：</p>
     * <ul>
     *   <li><b>模板定列</b>（默认）—— 用 {@code items.columns}，单据类模板都走这条；</li>
     *   <li><b>数据定列</b>（{@code items.columnsFrom: "columns"}）—— 列定义从**数据**里取，
     *       给"结果集打印"用：列表页打的是"我当前看到的这批数据 + 当前列配置"，
     *       列是运行时才知道的，模板里写不死。</li>
     * </ul>
     *
     * <p>数据里的列定义兼容两种写法（用哪个都行，混着也行）：</p>
     * <pre>
     *   { "key": "productName", "title": "商品名称" }
     *   { "field": "productName", "header": "商品名称", "width": "120px", "align": "right", "digits": 2 }
     * </pre>
     * <p>数据里没给列（或给了空数组）时**回落到模板写死的 columns**，
     * 不让整张表凭空消失 —— 宁可少列也不要一片空白。</p>
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> resolveColumns(Map<String, Object> cfg, Map<String, Object> data) {
        String fromKey = cfg == null ? "" : str(cfg.get("columnsFrom"), "");
        if (!fromKey.isEmpty() && data != null) {
            Object raw = data.get(fromKey);
            if (raw instanceof List) {
                List<Map<String, Object>> resolved = new ArrayList<>();
                for (Object element : (List<Object>) raw) {
                    if (!(element instanceof Map)) {
                        continue;
                    }
                    Map<String, Object> source = (Map<String, Object>) element;
                    Object field = source.containsKey("field") ? source.get("field") : source.get("key");
                    if (field == null || String.valueOf(field).isEmpty()) {
                        continue;
                    }
                    Object header = source.containsKey("header") ? source.get("header") : source.get("title");
                    Map<String, Object> column = new LinkedHashMap<>();
                    column.put("field", String.valueOf(field));
                    column.put("header", header == null ? String.valueOf(field) : String.valueOf(header));
                    // 只在数据真的给了的时候才带上，免得覆盖 renderItemsTable 里的默认行为
                    for (String key : new String[]{"width", "align", "digits", "agg"}) {
                        Object value = source.get(key);
                        if (value == null) {
                            continue;
                        }
                        // 前端的列配置里 width 是**数字**（110），直接当 CSS 用会得到无效的 `width:110`
                        column.put(key, "width".equals(key) ? withPx(value) : value);
                    }
                    resolved.add(column);
                }
                if (!resolved.isEmpty()) {
                    return resolved;
                }
            }
            log.warn("items.columnsFrom={} 的数据里没有可用列，回落到模板里的 columns", fromKey);
        }
        if (cfg == null) {
            return new ArrayList<>();
        }
        return (List<Map<String, Object>>) cfg.getOrDefault("columns", new ArrayList<>());
    }

    /**
     * 明细表：&lt;thead&gt; 每页重印 + &lt;tbody&gt; 本页行 + &lt;tfoot&gt; 末页合计。
     *
     * @param columns  本页要画的列（可能来自模板 items.columns，也可能来自数据 items.columnsFrom）
     * @param rows     本页要画的行（可能含 __blank 补空行）
     * @param allRows  全部行 —— 合计必须按全量算，不能只算本页
     * @param showTotal 是否输出合计行（只在末页 true）
     */
    /** 宽度没带单位时补 px（前端列宽是纯数字，模板里则习惯写 "120px"） */
    private String withPx(Object width) {
        if (width instanceof Number) {
            return fmt(((Number) width).doubleValue()) + "px";
        }
        String text = String.valueOf(width).trim();
        if (text.isEmpty()) {
            return text;
        }
        // 已经是 px/em/%/auto 之类就原样用
        return text.matches("^-?\\d+(\\.\\d+)?$") ? text + "px" : text;
    }

    @SuppressWarnings("unchecked")
    private String renderItemsTable(Map<String, Object> cfg, List<Map<String, Object>> columns,
                                    List<Map<String, Object>> rows,
                                    List<Map<String, Object>> allRows, boolean showTotal,
                                    PriceMask priceMask) {
        if (columns.isEmpty()) {
            return "";
        }
        boolean border = !Boolean.FALSE.equals(cfg.get("border"));
        String bd = border ? "border:1px solid #333;" : "";
        // 12 列的 A4 明细需要更小的字号和更紧的单元格，否则日期/金额会在数字中间折行
        String fontSize = cfg.get("fontSize") != null
                ? "font-size:" + withPx(cfg.get("fontSize")) + ";" : "";
        String pad = str(cfg.get("cellPadding"), "3px 5px");
        String cellBase = bd + "padding:" + pad + ";" + fontSize;

        StringBuilder sb = new StringBuilder();
        sb.append("<table style=\"width:100%;table-layout:fixed;border-collapse:collapse;")
                .append(bd).append(fontSize).append("\">");

        sb.append("<colgroup>");
        for (Map<String, Object> col : columns) {
            String w = str(col.get("width"), "");
            sb.append("<col");
            if (!w.isEmpty() && !"auto".equalsIgnoreCase(w)) {
                sb.append(" style=\"width:").append(w).append("\"");
            }
            sb.append(">");
        }
        sb.append("</colgroup>");

        boolean repeatHeader = !Boolean.FALSE.equals(cfg.get("repeatHeader"));
        if (repeatHeader) {
            sb.append("<thead><tr>");
            for (Map<String, Object> col : columns) {
                // 列级样式（设计器里选中某列改的字号/颜色/粗细）与表级字号叠加
                sb.append("<th style=\"").append(cellBase).append(styleCss(styleOf(col)))
                        .append("font-weight:bold;")
                        .append("background:#f2f2f2;text-align:").append(alignOf(col))
                        .append(";white-space:nowrap;\">")
                        .append(escapeHtml(str(col.get("header"), ""))).append("</th>");
            }
            sb.append("</tr></thead>");
        }

        sb.append("<tbody>");
        for (Map<String, Object> row : rows) {
            boolean blank = Boolean.TRUE.equals(row.get("__blank"));
            sb.append("<tr>");
            for (Map<String, Object> col : columns) {
                String field = str(col.get("field"), "");
                String v = blank ? "" : cellValue(col, row);
                // 只遮明细单元格；tfoot 合计走 sumOf(allRows) 的原值，不受影响
                if (!blank && priceMask.matches(field, str(col.get("header"), ""))) {
                    v = priceMask.replacement();
                }
                String nowrap = Boolean.TRUE.equals(col.get("nowrap")) ? "white-space:nowrap;" : "";
                sb.append("<td style=\"").append(cellBase).append(styleCss(styleOf(col)))
                        .append("text-align:").append(alignOf(col)).append(";").append(nowrap).append("\">")
                        .append(v.isEmpty() ? "&nbsp;" : escapeHtml(v)).append("</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</tbody>");

        boolean hasAgg = columns.stream().anyMatch(c -> "sum".equals(c.get("agg")));
        if (showTotal && (hasAgg || Boolean.TRUE.equals(cfg.get("showTotal")))) {
            String totalLabel = str(cfg.get("totalLabel"), "合计");
            boolean labelPlaced = false;
            sb.append("<tfoot style=\"page-break-inside:avoid;\"><tr>");
            for (Map<String, Object> col : columns) {
                String text;
                if ("sum".equals(col.get("agg"))) {
                    text = formatNumber(sumOfColumn(allRows, col), intOf(col.get("digits"), 2));
                } else if (!labelPlaced) {
                    text = totalLabel;
                    labelPlaced = true;
                } else {
                    text = "";
                }
                sb.append("<td style=\"").append(cellBase).append(styleCss(styleOf(col)))
                        .append("font-weight:bold;text-align:")
                        .append(alignOf(col)).append("\">")
                        .append(escapeHtml(text)).append("</td>");
            }
            sb.append("</tr></tfoot>");
        }

        sb.append("</table>");
        return sb.toString();
    }

    /** 页眉 / 页脚：纵向流式排布（页码、签字栏都在这） */
    @SuppressWarnings("unchecked")
    private String renderFlowSection(Map<String, Object> cfg, Map<String, Object> data,
                                     int pageNo, int totalPages) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) cfg.getOrDefault("items", new ArrayList<>());
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> it : items) {
            String type = str(it.get("type"), "label");
            String css = styleCss(styleOf(it));
            switch (type) {
                case "pageNumber": {
                    String pat = str(it.get("format"), "第{0}页 / 共{1}页");
                    String text = pat.replace("{0}", String.valueOf(pageNo))
                            .replace("{1}", String.valueOf(totalPages));
                    sb.append("<div style=\"text-align:center;").append(css).append("\">")
                            .append(escapeHtml(text)).append("</div>");
                    break;
                }
                case "field": {
                    // 没给 label 时不打那个「：」—— 结果集打印的标题就是「只用值、不要标签」的用法
                    String label = str(it.get("label"), "");
                    sb.append("<div style=\"").append(css).append("\">");
                    if (!label.isEmpty()) {
                        sb.append(escapeHtml(label)).append("：");
                    }
                    sb.append(escapeHtml(cellValue(it, data))).append("</div>");
                    break;
                }
                case "barcode": {
                    // 与自由布局同一套编码：分区模板多为「明细要分页」的单据（拣货单等），
                    // 流式区出不了真码就等于逼用户在「多页明细」和「能扫码」之间二选一
                    String raw = cellValue(it, data);
                    String image = BarcodeImageRenderer.toDataUri(raw,
                            str(it.get("barcodeFormat"), "CODE128"), 360, 96);
                    sb.append("<div style=\"text-align:center;").append(css).append("\">");
                    if (image == null) {
                        sb.append(escapeHtml(raw));
                    } else {
                        sb.append("<img src=\"").append(image)
                                .append("\" style=\"height:14mm;width:auto;max-width:100%;\">");
                    }
                    sb.append("</div>");
                    break;
                }
                case "qrcode": {
                    String raw = cellValue(it, data);
                    String image = BarcodeImageRenderer.toDataUri(raw, "QR_CODE", 240, 240);
                    sb.append("<div style=\"text-align:center;").append(css).append("\">");
                    if (image == null) {
                        sb.append(escapeHtml(raw));
                    } else {
                        sb.append("<img src=\"").append(image)
                                .append("\" style=\"height:20mm;width:20mm;\">");
                    }
                    sb.append("</div>");
                    break;
                }
                case "image": {
                    String src = str(it.get("src"), "");
                    sb.append("<div style=\"text-align:center;").append(css).append("\">");
                    if (src.isEmpty()) {
                        sb.append("[图片]");
                    } else {
                        sb.append("<img src=\"").append(escapeHtml(src))
                                .append("\" style=\"max-height:20mm;max-width:100%;\">");
                    }
                    sb.append("</div>");
                    break;
                }
                default: {
                    String content = str(it.get("content"), "");
                    if (content.isEmpty()) {
                        sb.append("<div style=\"height:6mm;\"></div>");
                        break;
                    }
                    sb.append("<div style=\"").append(css).append("\">")
                            .append(escapeHtml(content)).append("</div>");
                }
            }
        }
        return sb.toString();
    }

    /** 页脚默认吸在纸底（签字栏必须在固定位置），position=flow 时跟着内容走 */
    private String renderPageFooter(Map<String, Object> cfg, Map<String, Object> data,
                                    int pageNo, int totalPages) {
        boolean bottom = !"flow".equalsIgnoreCase(str(cfg.get("position"), "bottom"));
        String css = bottom ? "position:absolute;left:0;right:0;bottom:0;" : "margin-top:6mm;";
        return "<div style=\"" + css + "\">" + renderFlowSection(cfg, data, pageNo, totalPages) + "</div>";
    }

    /** 固定行数切页；fillBlankRows 时末页补空行（套打用，纸上格子是印好的） */
    private List<List<Map<String, Object>>> applyRowPaging(List<Map<String, Object>> rows,
                                                            int rowsPerPage, boolean fillBlankRows) {
        List<List<Map<String, Object>>> pages = new ArrayList<>();
        if (rowsPerPage <= 0) {
            pages.add(new ArrayList<>(rows));
            return pages;
        }
        if (rows.isEmpty()) {
            pages.add(fillBlankRows ? blankRows(rowsPerPage) : new ArrayList<>());
            return pages;
        }
        for (int i = 0; i < rows.size(); i += rowsPerPage) {
            List<Map<String, Object>> chunk = new ArrayList<>(
                    rows.subList(i, Math.min(rows.size(), i + rowsPerPage)));
            if (fillBlankRows) {
                while (chunk.size() < rowsPerPage) {
                    chunk.add(blankRow());
                }
            }
            pages.add(chunk);
        }
        return pages;
    }

    /** 按 span 把栅格元素折行 —— 只算行数/行内容，不产出 HTML */
    private List<List<Map<String, Object>>> layoutGrid(List<Map<String, Object>> items, int columns) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        List<Map<String, Object>> cur = new ArrayList<>();
        int used = 0;
        for (Map<String, Object> it : items) {
            int span = Math.max(1, intOf(it.get("span"), 1));
            if (used + span > columns && !cur.isEmpty()) {
                rows.add(cur);
                cur = new ArrayList<>();
                used = 0;
            }
            cur.add(it);
            used += span;
        }
        if (!cur.isEmpty()) {
            rows.add(cur);
        }
        return rows;
    }

    /** 栅格区估算高度（mm）：行数 × 7mm + 边框 */
    @SuppressWarnings("unchecked")
    private double gridHeight(Map<String, Object> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> items = (List<Map<String, Object>>) cfg.getOrDefault("items", new ArrayList<>());
        if (items.isEmpty()) {
            return 0;
        }
        int columns = Math.max(1, intOf(cfg.get("columns"), 12));
        return layoutGrid(items, columns).size() * 7.0 + 2;
    }

    /** 页眉页脚估算高度（mm）：给了 height 就照用，否则按行数估 */
    @SuppressWarnings("unchecked")
    private double flowHeight(Map<String, Object> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return 0;
        }
        if (cfg.get("height") != null) {
            return numOf(cfg.get("height"), 0);
        }
        List<Map<String, Object>> items = (List<Map<String, Object>>) cfg.getOrDefault("items", new ArrayList<>());
        return items.isEmpty() ? 0 : items.size() * 7.0 + 2;
    }

    private List<Map<String, Object>> blankRows(int n) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add(blankRow());
        }
        return rows;
    }

    private Map<String, Object> blankRow() {
        Map<String, Object> m = new HashMap<>();
        m.put("__blank", Boolean.TRUE);
        return m;
    }

    /** 取字段值并按 formatConfig / digits 格式化 */
    @SuppressWarnings("unchecked")
    private String cellValue(Map<String, Object> item, Map<String, Object> data) {
        String field = str(item.get("field"), "");
        Object raw = field.isEmpty() ? null : data.get(field);
        Map<String, Object> fc = (Map<String, Object>) item.get("formatConfig");
        if (fc != null && !fc.isEmpty()) {
            if ("expression".equalsIgnoreCase(str(fc.get("type"), ""))) {
                return formatByExpression(raw, fc, data);
            }
            return format(raw, fc);
        }
        if (item.get("digits") != null) {
            return formatNumber(raw, intOf(item.get("digits"), 0));
        }
        return raw != null ? raw.toString() : "";
    }

    /**
     * 合计列求和：函数列（formatConfig.type=expression）按**展示值**求和，
     * 否则沿用原始字段求和。
     *
     * <p>例如「价格列显示 0」的函数列，合计也必须是 0；如果仍按原始价格求和，
     * 表格显示 0、合计却是真实金额，打印出来会对不上账。</p>
     */
    private BigDecimal sumOfColumn(List<Map<String, Object>> rows, Map<String, Object> col) {
        Object fc = col.get("formatConfig");
        boolean expression = fc instanceof Map<?, ?> map
                && "expression".equalsIgnoreCase(String.valueOf(map.get("type")));
        if (!expression) {
            return sumOf(rows, str(col.get("field"), ""));
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            String text = cellValue(col, row);
            if (text == null || text.isBlank()) {
                continue;
            }
            try {
                sum = sum.add(new BigDecimal(text.replace(",", "").trim()));
            } catch (NumberFormatException ignore) {
                // 非数值表达式不进合计
            }
        }
        return sum;
    }

    /** 全量求和（合计行用，不能只算本页） */
    private BigDecimal sumOf(List<Map<String, Object>> rows, String field) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            Object v = row.get(field);
            if (v == null) {
                continue;
            }
            try {
                sum = sum.add(new BigDecimal(v.toString()));
            } catch (NumberFormatException ignore) {
                // 非数值列不参与合计
            }
        }
        return sum;
    }

    /**
     * 人民币金额大写。
     * 1005.00 → 壹仟零伍元整 · 1234.56 → 壹仟贰佰叁拾肆元伍角陆分
     * 0.05 → 伍分 · 1234.50 → 壹仟贰佰叁拾肆元伍角整
     *
     * 超出 long 能表示的范围（≥ 1e15 元）直接退回数字串，不硬算。
     */
    private String rmbUpper(Object value) {
        if (value == null) {
            return "";
        }
        BigDecimal bd;
        try {
            bd = new BigDecimal(value.toString().trim().replace(",", ""));
        } catch (NumberFormatException e) {
            return value.toString();
        }
        boolean negative = bd.signum() < 0;
        bd = bd.abs().setScale(2, java.math.RoundingMode.HALF_UP);
        if (bd.compareTo(new BigDecimal("999999999999999.99")) > 0) {
            return (negative ? "-" : "") + bd.toPlainString() + "元";
        }
        BigInteger cents = bd.unscaledValue();
        int fen = cents.mod(BigInteger.TEN).intValue();
        int jiao = cents.divide(BigInteger.TEN).mod(BigInteger.TEN).intValue();
        long yuan = bd.toBigInteger().longValueExact();

        StringBuilder sb = new StringBuilder();
        if (negative) {
            sb.append("负");
        }
        if (yuan == 0 && jiao == 0 && fen == 0) {
            return sb.append("零元整").toString();
        }
        if (yuan > 0) {
            sb.append(intToUpper(yuan)).append("元");
        }
        if (jiao == 0 && fen == 0) {
            sb.append("整");
        } else if (jiao > 0 && fen == 0) {
            sb.append(RMB_DIGITS[jiao]).append("角整");
        } else if (jiao == 0) {
            if (yuan > 0) {
                sb.append("零");
            }
            sb.append(RMB_DIGITS[fen]).append("分");
        } else {
            sb.append(RMB_DIGITS[jiao]).append("角").append(RMB_DIGITS[fen]).append("分");
        }
        return sb.toString();
    }

    /**
     * 整数转中文大写。单位按「4 位一节」拼：
     *   pos%4 → ""/拾/佰/仟 ；pos/4 → ""/万/亿/万亿
     * 连续零只出一个「零」，且不在节权前重复出零。
     */
    private String intToUpper(long n) {
        if (n == 0) {
            return RMB_DIGITS[0];
        }
        String digits = Long.toString(n);
        int len = digits.length();
        StringBuilder sb = new StringBuilder();
        boolean zeroPending = false;
        for (int i = 0; i < len; i++) {
            int d = digits.charAt(i) - '0';
            int pos = len - 1 - i;
            if (d == 0) {
                zeroPending = sb.length() > 0;
                continue;
            }
            if (zeroPending) {
                sb.append(RMB_DIGITS[0]);
                zeroPending = false;
            }
            sb.append(RMB_DIGITS[d]).append(RMB_SUB[pos % 4]).append(RMB_SEC[pos / 4]);
        }
        return sb.toString();
    }

    /**
     * 背景图只接受 http(s) / data:image / 站内绝对路径，并转义 CSS 危险字符。
     * 背景图地址来自模板编辑输入，直接拼进 style 会造成 CSS 注入。
     */
    private String safeBackgroundUrl(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) {
            return "";
        }
        boolean allowed = url.startsWith("http://") || url.startsWith("https://")
                || url.startsWith("data:image/") || url.startsWith("/");
        if (!allowed) {
            return "";
        }
        return url.replace("\\", "%5C").replace("'", "%27")
                .replace("(", "%28").replace(")", "%29")
                .replace("\"", "%22").replace("\n", "").replace("\r", "");
    }

    /** 千分位 + 固定小数位（合计数值走这里，保证 84.00 不会退化成 84） */
    private String formatNumber(Object value, int digits) {
        if (value == null) {
            return "";
        }
        try {
            BigDecimal bd = new BigDecimal(value.toString()).setScale(digits, java.math.RoundingMode.HALF_UP);
            java.text.DecimalFormat df = new java.text.DecimalFormat();
            df.setDecimalFormatSymbols(java.text.DecimalFormatSymbols.getInstance(Locale.CHINA));
            df.setGroupingUsed(true);
            df.setMinimumFractionDigits(digits);
            df.setMaximumFractionDigits(digits);
            return df.format(bd);
        } catch (Exception e) {
            return value.toString();
        }
    }

    /** 纸张名义尺寸（mm），模板不给 pageWidth/pageHeight 时兜底 */
    private double[] paperMm(String paperSize) {
        switch (paperSize == null ? "" : paperSize.toUpperCase()) {
            case "A3": return new double[]{297, 420};
            case "A5": return new double[]{148, 210};
            case "A6": return new double[]{105, 148};
            case "B5": return new double[]{176, 250};
            case "LETTER": return new double[]{216, 279};
            case "A4":
            default: return new double[]{210, 297};
        }
    }

    private String alignOf(Map<String, Object> col) {
        String a = str(col.get("align"), "left");
        return "center".equals(a) || "right".equals(a) ? a : "left";
    }

    /** 自由布局表格：列未写对齐时按居中，和设计器画布一致 */
    private String freeTableAlign(Map<String, Object> col) {
        String a = str(col.get("align"), "center");
        return "left".equals(a) || "right".equals(a) ? a : "center";
    }

    /** 行内区块只认这几个 style key，其余一律忽略（避免模板塞任意 CSS） */
    private String styleCss(Map<String, Object> st) {
        if (st == null || st.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendStyleProp(sb, st, "fontSize", "font-size", "px");
        appendStyleProp(sb, st, "fontWeight", "font-weight");
        appendStyleProp(sb, st, "fontFamily", "font-family");
        appendStyleProp(sb, st, "color", "color");
        appendStyleProp(sb, st, "backgroundColor", "background-color");
        appendStyleProp(sb, st, "textAlign", "text-align");
        appendStyleProp(sb, st, "border", "border");
        appendStyleProp(sb, st, "padding", "padding");
        appendStyleProp(sb, st, "fontStyle", "font-style");
        appendStyleProp(sb, st, "lineHeight", "line-height");
        appendStyleProp(sb, st, "whiteSpace", "white-space");
        appendStyleProp(sb, st, "wordBreak", "word-break");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> styleOf(Map<String, Object> item) {
        Object st = item.get("style");
        return st instanceof Map ? (Map<String, Object>) st : new HashMap<>();
    }

    // ══════════════════════════════════════════════════════════════════════
    // 水印 / 公章 / 价格隐藏
    //
    // 三者都是模板顶层的可选配置：
    //   watermark          {text,image,opacity,angle,fontSize,color,repeat}
    //   stamp              {src,x,y,w,h,opacity}（x/y/w/h 单位 mm）
    //   hidePrices / priceVisibility(HIDE|MASK)
    //
    // 实现约束：
    //   · 叠加层一律 pointer-events:none，不能挡住打印弹窗的交互；
    //   · 位置用 absolute + 百分比/毫米，两种渲染路径（自由布局 / 分区流式）都能用；
    //   · 价格隐藏只改明细单元格显示值，合计（tfoot 的 agg:sum）仍按原始数据计算。
    // ══════════════════════════════════════════════════════════════════════

    /** 叠加层 HTML。没有配置时返回空串，输出与改动前完全一致。 */
    @SuppressWarnings("unchecked")
    private String buildOverlays(Map<String, Object> template) {
        StringBuilder sb = new StringBuilder();
        Object watermark = template.get("watermark");
        if (watermark instanceof Map) {
            sb.append(buildWatermark((Map<String, Object>) watermark));
        }
        Object stamp = template.get("stamp");
        if (stamp instanceof Map) {
            sb.append(buildStamp((Map<String, Object>) stamp));
        }
        return sb.toString();
    }

    /**
     * 水印层：图片铺底 + 文字平铺。repeat=false 时只放正中一个。
     *
     * <p>用重复的绝对定位 span 而不是 CSS background 文字，是因为最终打印环境
     * （浏览器 / wkhtmltopdf）对 CSS transform、background-clip 的支持参差；
     * 定位 + rotate 的兼容性最好。</p>
     */
    private String buildWatermark(Map<String, Object> cfg) {
        String text = str(cfg.get("text"), "");
        String image = sanitizeImageUrl(str(cfg.get("image"), ""));
        if (text.isEmpty() && image.isEmpty()) {
            return "";
        }
        double opacity = clamp(numOf(cfg.get("opacity"), 0.08), 0, 1);
        double angle = clamp(numOf(cfg.get("angle"), -30), -180, 180);
        double fontSize = clamp(numOf(cfg.get("fontSize"), 40), 6, 300);
        String color = safeColor(str(cfg.get("color"), "#999"));
        boolean repeat = !Boolean.FALSE.equals(cfg.get("repeat"));

        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"print-watermark-layer\" aria-hidden=\"true\" style=\"position:absolute;")
                .append("left:0;top:0;width:100%;height:100%;pointer-events:none;")
                .append("overflow:hidden;z-index:9998;\">");

        if (!image.isEmpty()) {
            sb.append("<div style=\"position:absolute;left:0;top:0;width:100%;height:100%;opacity:")
                    .append(fmt(opacity)).append(";background-image:url('")
                    .append(escapeHtml(image)).append("');background-repeat:")
                    .append(repeat ? "repeat" : "no-repeat")
                    .append(";background-position:center;background-size:")
                    .append(repeat ? "auto" : "contain").append(";\"></div>");
        }

        if (!text.isEmpty()) {
            int cols = repeat ? 3 : 1;
            int rows = repeat ? 5 : 1;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    double cx = (c + 0.5) * 100.0 / cols;
                    double cy = (r + 0.5) * 100.0 / rows;
                    sb.append("<div class=\"print-watermark-text\" style=\"position:absolute;left:")
                            .append(fmt(cx)).append("%;top:").append(fmt(cy))
                            .append("%;transform:translate(-50%,-50%) rotate(")
                            .append(fmt(angle)).append("deg);font-size:").append(fmt(fontSize))
                            .append("px;color:").append(color).append(";opacity:").append(fmt(opacity))
                            .append(";white-space:nowrap;font-family:'SimHei','Microsoft YaHei',sans-serif;")
                            .append("\">").append(escapeHtml(text)).append("</div>");
                }
            }
        }

        sb.append("</div>");
        return sb.toString();
    }

    /** 公章：mm 绝对定位，尺寸与位置由模板给死；地址不合法时整块忽略。 */
    private String buildStamp(Map<String, Object> cfg) {
        String src = sanitizeImageUrl(str(cfg.get("src"), ""));
        if (src.isEmpty()) {
            return "";
        }
        double x = numOf(cfg.get("x"), 0);
        double y = numOf(cfg.get("y"), 0);
        double w = clamp(numOf(cfg.get("w"), 40), 1, 500);
        double h = clamp(numOf(cfg.get("h"), 40), 1, 500);
        double opacity = clamp(numOf(cfg.get("opacity"), 1), 0, 1);
        return "<img class=\"print-stamp\" alt=\"\" src=\"" + escapeHtml(src)
                + "\" style=\"position:absolute;left:" + fmt(x) + "mm;top:" + fmt(y)
                + "mm;width:" + fmt(w) + "mm;height:" + fmt(h) + "mm;opacity:" + fmt(opacity)
                + ";pointer-events:none;z-index:9999;\">";
    }

    /**
     * 图片地址白名单：http/https、data:image、站内相对路径。
     * 其余（javascript:/file: 等）直接丢弃并告警，避免模板变成任意资源加载入口。
     */
    private String sanitizeImageUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String url = raw.trim();
        if (url.isEmpty()) {
            return "";
        }
        String lower = url.toLowerCase(Locale.ROOT);
        boolean allowed = lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("data:image/") || url.startsWith("/");
        if (!allowed) {
            log.warn("打印模板中的图片地址不被支持，已忽略: {}", url);
            return "";
        }
        // 去掉会破坏 style/attr 的字符（不会影响正常的 http/data URI）
        return url.replaceAll("[\"'<>`\\s]", "");
    }

    /** 颜色白名单：十六进制、rgb(a)、简单英文色名；其它回落到 #999。 */
    private String safeColor(String raw) {
        String color = raw == null ? "" : raw.trim();
        if (color.matches("#[0-9a-fA-F]{3,8}")
                || color.matches("rgba?\\([0-9.,%\\s]+\\)")
                || color.matches("[a-zA-Z]{2,20}")) {
            return color;
        }
        return "#999";
    }

    private double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /**
     * 明细价格隐藏策略。
     *
     * <p>HIDE → 单元格输出空；MASK → 输出 ***。
     * 只匹配明细列，且只作用于 tbody；合计行（agg:sum）始终使用原始数据。</p>
     */
    private static final class PriceMask {

        private static final java.util.regex.Pattern PRICE_PATTERN =
                java.util.regex.Pattern.compile("(price|amount|money|单价|金额)",
                        java.util.regex.Pattern.CASE_INSENSITIVE);

        private enum Mode { NONE, HIDE, MASK, ZERO }

        private final Mode mode;

        private PriceMask(Mode mode) {
            this.mode = mode;
        }

        static PriceMask of(Map<String, Object> template) {
            Object visibility = template.get("priceVisibility");
            String modeText = visibility == null ? "" : visibility.toString().trim();
            if ("MASK".equalsIgnoreCase(modeText)) {
                return new PriceMask(Mode.MASK);
            }
            if ("HIDE".equalsIgnoreCase(modeText)) {
                return new PriceMask(Mode.HIDE);
            }
            if ("ZERO".equalsIgnoreCase(modeText)) {
                return new PriceMask(Mode.ZERO);
            }
            Object hide = template.get("hidePrices");
            if (Boolean.TRUE.equals(hide) || "true".equalsIgnoreCase(String.valueOf(hide))) {
                return new PriceMask(Mode.HIDE);
            }
            return new PriceMask(Mode.NONE);
        }

        boolean matches(String field, String header) {
            if (mode == Mode.NONE) {
                return false;
            }
            if (field != null && PRICE_PATTERN.matcher(field).find()) {
                return true;
            }
            return header != null && PRICE_PATTERN.matcher(header).find();
        }

        String replacement() {
            if (mode == Mode.MASK) return "***";
            if (mode == Mode.ZERO) return "0";
            return "";
        }
    }

    private String str(Object v, String fallback) {
        if (v == null) {
            return fallback;
        }
        String s = v.toString();
        return s.isEmpty() ? fallback : s;
    }

    private int intOf(Object v, int fallback) {
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v == null) {
            return fallback;
        }
        try {
            return (int) Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private double numOf(Object v, double fallback) {
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        if (v == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** mm 数值转字符串：去掉多余的 .0，避免 210.0mm 这种脏输出 */
    private String fmt(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) {
            return String.valueOf((long) v);
        }
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    private String escapeHtml(String input) {
        if (input == null) return "";
        return input
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
