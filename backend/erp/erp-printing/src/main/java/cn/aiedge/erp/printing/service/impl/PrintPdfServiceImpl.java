package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.service.PrintPdfService;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 openhtmltopdf 的 PDF 生成。
 *
 * <p>几个现实约束与对应处理：
 * <ul>
 *   <li>FormatEngine 输出的是 HTML5（{@code <meta>}/{@code <br>}/{@code <img>} 不闭合、含 &amp;nbsp;），
 *       而 openhtmltopdf 的 XML 解析器要求良构 XHTML ⇒ 先做一次轻量规范化；</li>
 *   <li>中文字体依赖部署机器的系统字体。逐个尝试常见中文字体，失败则退回无字体模式：
 *       宁可中文缺字也不抛 500；</li>
 *   <li>最终仍失败时抛 400 可读错误，前端能直接展示原因。</li>
 * </ul>
 */
@Slf4j
@Service
public class PrintPdfServiceImpl implements PrintPdfService {

    /** 常见中文字体（Windows / Linux / macOS），按优先级尝试 */
    private static final String[] FONT_CANDIDATES = {
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/simsun.ttc",
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simkai.ttf",
            "C:/Windows/Fonts/simfang.ttf",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/System/Library/Fonts/PingFang.ttc"
    };

    /** 与 FormatEngine 的 body font-family 对齐 */
    private static final String[] FONT_FAMILIES = {"SimSun", "Microsoft YaHei", "sans-serif"};

    private static final Pattern VOID_TAG = Pattern.compile(
            "(?i)<(meta|br|hr|img|input|link|col|area|base|embed|param|source|track|wbr)"
                    + "(\\s[^<>]*?)?\\s*(?<!/)>");
    private static final Pattern NAMED_ENTITY = Pattern.compile("&([a-zA-Z][a-zA-Z0-9]*);");

    private static final Map<String, String> ENTITIES = new HashMap<>();

    static {
        // XML 内置实体保持原样
        ENTITIES.put("amp", "amp");
        ENTITIES.put("lt", "lt");
        ENTITIES.put("gt", "gt");
        ENTITIES.put("quot", "quot");
        ENTITIES.put("apos", "apos");
        // HTML 常用命名实体转数字引用（XML 只认 5 个内置实体）
        ENTITIES.put("nbsp", "#160");
        ENTITIES.put("ensp", "#8194");
        ENTITIES.put("emsp", "#8195");
        ENTITIES.put("thinsp", "#8201");
        ENTITIES.put("mdash", "#8212");
        ENTITIES.put("ndash", "#8211");
        ENTITIES.put("hellip", "#8230");
        ENTITIES.put("ldquo", "#8220");
        ENTITIES.put("rdquo", "#8221");
        ENTITIES.put("lsquo", "#8216");
        ENTITIES.put("rsquo", "#8217");
        ENTITIES.put("bull", "#8226");
        ENTITIES.put("middot", "#183");
        ENTITIES.put("times", "#215");
        ENTITIES.put("divide", "#247");
        ENTITIES.put("copy", "#169");
        ENTITIES.put("reg", "#174");
        ENTITIES.put("trade", "#8482");
        ENTITIES.put("yen", "#165");
        ENTITIES.put("euro", "#8364");
        ENTITIES.put("pound", "#163");
        ENTITIES.put("deg", "#176");
        ENTITIES.put("plusmn", "#177");
        ENTITIES.put("laquo", "#171");
        ENTITIES.put("raquo", "#187");
        ENTITIES.put("frac12", "#189");
        ENTITIES.put("sup2", "#178");
    }

    @Override
    public byte[] toPdf(String html) {
        String xhtml = prepareXhtml(html);
        List<String> fonts = existingFonts();

        Exception lastError = null;
        // 字体逐个试：.ttc 在部分环境下不受支持，失败就换下一个，最后退回无字体
        for (String font : fonts) {
            try {
                return build(xhtml, font);
            } catch (Exception e) {
                lastError = e;
                log.warn("PDF 渲染失败（字体 {}），尝试下一候选: {}", font, rootMessage(e));
            }
        }
        try {
            return build(xhtml, null);
        } catch (Exception e) {
            if (lastError != null) {
                log.error("PDF 渲染失败（含无字体重试）", e);
            }
            throw BusinessException.badRequest("PDF 生成失败：" + rootMessage(lastError != null ? lastError : e));
        }
    }

    private byte[] build(String xhtml, String fontPath) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.withHtmlContent(xhtml, null);
            if (fontPath != null) {
                registerFont(builder, fontPath);
            }
            builder.toStream(output);
            builder.run();
            return output.toByteArray();
        }
    }

    private void registerFont(PdfRendererBuilder builder, String fontPath) {
        Path path = Paths.get(fontPath);
        for (String family : FONT_FAMILIES) {
            builder.useFont(() -> openQuietly(path), family);
        }
    }

    private InputStream openQuietly(Path path) {
        try {
            return Files.newInputStream(path);
        } catch (IOException e) {
            // 交给 openhtmltopdf 抛错，外层会切换到下一个字体候选
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    private List<String> existingFonts() {
        List<String> fonts = new ArrayList<>();
        for (String candidate : FONT_CANDIDATES) {
            try {
                if (Files.isRegularFile(Paths.get(candidate))) {
                    fonts.add(candidate);
                }
            } catch (Exception ignored) {
                // 非法路径直接跳过
            }
        }
        if (fonts.isEmpty()) {
            log.warn("未找到可用的中文字体，PDF 中的中文可能缺字（不影响生成）");
        }
        return fonts;
    }

    /**
     * HTML5 → 良构 XHTML：
     * ① 裸 & 转义；② 命名实体转数字；③ 空元素自闭合。
     */
    private String prepareXhtml(String html) {
        if (!StringUtils.hasText(html)) {
            return "<html><body></body></html>";
        }
        String normalized = html;
        normalized = normalized.replaceAll(
                "&(?!(?:#\\d+|#x[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);)", "&amp;");

        Matcher matcher = NAMED_ENTITY.matcher(normalized);
        StringBuffer buffer = new StringBuffer();
        while (matcher.find()) {
            String name = matcher.group(1);
            String mapped = ENTITIES.get(name);
            // 未知实体按文本输出，避免 XML 解析直接失败
            String replacement = mapped != null ? "&" + mapped + ";" : "&#38;" + name + ";";
            matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(buffer);
        normalized = buffer.toString();

        return VOID_TAG.matcher(normalized).replaceAll("<$1$2/>");
    }

    private String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return StringUtils.hasText(message) ? message : current.getClass().getSimpleName();
    }
}
