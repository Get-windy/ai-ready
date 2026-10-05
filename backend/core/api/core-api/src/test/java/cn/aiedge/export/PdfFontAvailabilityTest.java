package cn.aiedge.export;

import cn.aiedge.export.service.PdfExportService;
import com.itextpdf.text.pdf.BaseFont;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 钉住 PDF 中文字体的可用性。
 *
 * <p><b>为什么需要这个测试</b>：{@link PdfExportService} 在构造器里用
 * {@code BaseFont.createFont("STSong-Light", "UniGB-UCS2-H", …)} 加载 Adobe CJK 字体，
 * 该字体名由 {@code com.itextpdf:itext-asian} 提供。缺这个依赖时 createFont 会抛异常、
 * 字体字段留 null，导出的 PDF 中文全部异常 —— 而**编译期完全看不出来**，
 * 只在启动日志里刷一条 WARN（历史上它确实反复出现在生产日志中）。
 *
 * <p>本测试是纯 JUnit、不加载 Spring，一次断言就能把「依赖是否真的在 classpath」钉死。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
class PdfFontAvailabilityTest {

    @Test
    void stsongLightFont_shouldBeLoadable() throws Exception {
        BaseFont font = BaseFont.createFont("STSong-Light", "UniGB-UCS2-H", BaseFont.NOT_EMBEDDED);
        assertNotNull(font, "STSong-Light 不可用：请确认 com.itextpdf:itext-asian 已在 classpath");
    }

    @Test
    void exportPdf_withChinese_shouldProduceValidPdf() {
        PdfExportService service = new PdfExportService();

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("name", "商品名称");
        headers.put("stock", "库存数量");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.exportPdf(List.of(new Item("测试商品")), headers, "中文标题", out);

        byte[] bytes = out.toByteArray();
        assertTrue(bytes.length > 4, "PDF 应有内容输出");
        assertTrue(bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F',
                "输出应以 PDF 魔数 %PDF 开头");
    }

    /** 供 {@code BeanUtil.beanToMap} 取值的简单 POJO */
    public static class Item {
        private String name;

        public Item() {
        }

        public Item(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
