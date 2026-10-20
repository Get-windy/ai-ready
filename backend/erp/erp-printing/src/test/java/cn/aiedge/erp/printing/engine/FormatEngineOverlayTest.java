package cn.aiedge.erp.printing.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 水印 / 公章 / 价格隐藏测试。
 *
 * <p>覆盖两条渲染路径：v1 自由布局（components）与 v2 分区流式（sections）。
 * 关键口径：明细金额被遮挡，但 tfoot 的 agg:sum 合计必须仍按原始值计算。</p>
 */
@DisplayName("格式化引擎：水印/公章/价格隐藏")
class FormatEngineOverlayTest {

    private FormatEngine formatEngine;

    @BeforeEach
    void setUp() {
        formatEngine = new FormatEngineImpl(new ExpressionEvaluator(), new ObjectMapper());
    }

    private static int count(String s, String sub) {
        int c = 0;
        for (int i = 0; (i = s.indexOf(sub, i)) >= 0; i += sub.length()) {
            c++;
        }
        return c;
    }

    @Test
    @DisplayName("v1 自由布局：水印平铺 + 公章绝对定位 + 明细价格隐藏")
    void testV1WatermarkStampAndHidePrices() {
        String template = """
                {
                  "paperSize": "A4",
                  "watermark": {"text": "作废", "image": "https://example.com/wm.png",
                                "opacity": 0.08, "angle": -30,
                                "fontSize": 40, "color": "#999", "repeat": true},
                  "stamp": {"src": "https://example.com/seal.png",
                            "x": 120, "y": 200, "w": 40, "h": 40, "opacity": 0.9},
                  "hidePrices": true,
                  "components": [
                    {"type": "table", "x": 0, "y": 0, "w": 190, "h": 100, "field": "items",
                     "columns": [
                       {"header": "商品", "field": "productName"},
                       {"header": "单价", "field": "unitPrice"},
                       {"header": "金额", "field": "amount"}
                     ]}
                  ]
                }
                """;
        String data = """
                {"items": [{"productName": "商品A", "unitPrice": 1234.56, "amount": 9876.54}]}
                """;

        String html = formatEngine.renderToHtml(template, data);

        // 水印：repeat=true → 3 列 × 5 行
        assertTrue(html.contains("print-watermark-layer"));
        assertEquals(15, count(html, "print-watermark-text"), "平铺水印应有 15 个文字块");
        assertTrue(html.contains("作废"));
        assertTrue(html.contains("rotate(-30deg)"));
        assertTrue(html.contains("font-size:40px"));
        assertTrue(html.contains("opacity:0.08"));
        assertTrue(html.contains("background-image:url('https://example.com/wm.png')"),
                "水印图片应作为平铺背景");
        assertTrue(html.contains("pointer-events:none"), "水印不能拦截交互");

        // 公章：mm 定位 + 透明度
        assertTrue(html.contains("print-stamp"));
        assertTrue(html.contains("https://example.com/seal.png"));
        assertTrue(html.contains("left:120mm"));
        assertTrue(html.contains("top:200mm"));
        assertTrue(html.contains("width:40mm"));
        assertTrue(html.contains("height:40mm"));
        assertTrue(html.contains("opacity:0.9"));

        // 价格隐藏：明细值不出现，非价格列保留
        assertTrue(html.contains("商品A"));
        assertFalse(html.contains("1234.56"), "单价应被隐藏");
        assertFalse(html.contains("9876.54"), "金额应被隐藏");
    }

    @Test
    @DisplayName("v2 分区模板：水印/公章逐页输出，价格隐藏但合计仍按原值")
    void testSectionsOverlayAndTotalPreserved() {
        String template = """
                {
                  "paperSize": "A4",
                  "watermark": {"text": "内部", "repeat": false, "opacity": 0.1},
                  "stamp": {"src": "https://example.com/seal.png",
                            "x": 10, "y": 20, "w": 30, "h": 30, "opacity": 0.5},
                  "hidePrices": true,
                  "sections": {
                    "items": {
                      "repetHeader": true,
                      "columns": [
                        {"header": "商品", "field": "productName"},
                        {"header": "单价", "field": "unitPrice"},
                        {"header": "金额", "field": "lineAmount", "agg": "sum", "digits": 2}
                      ]
                    }
                  }
                }
                """;
        String data = """
                {"items": [
                  {"productName": "甲", "unitPrice": 11.11, "lineAmount": 100.50},
                  {"productName": "乙", "unitPrice": 22.22, "lineAmount": 200.25}
                ]}
                """;

        String html = formatEngine.renderToHtml(template, data);

        // repeat=false → 每页一个文字块（这里是 1 页）
        assertEquals(1, count(html, "print-watermark-text"));
        assertEquals(1, count(html, "print-stamp"));
        assertTrue(html.contains("内部"));

        // 明细金额被遮
        assertFalse(html.contains("100.50"), "明细金额应被隐藏");
        assertFalse(html.contains("200.25"), "明细金额应被隐藏");
        assertFalse(html.contains("11.11"), "明细单价应被隐藏");

        // 合计必须仍按原值：100.50 + 200.25 = 300.75
        assertTrue(html.contains("<tfoot"), "应有合计行");
        assertTrue(html.contains("300.75"), "合计不能被价格隐藏影响");
    }

    @Test
    @DisplayName("priceVisibility=MASK：明细输出 ***，且优先于 hidePrices")
    void testPriceVisibilityMask() {
        String template = """
                {
                  "paperSize": "A4",
                  "hidePrices": true,
                  "priceVisibility": "MASK",
                  "components": [
                    {"type": "table", "x": 0, "y": 0, "w": 190, "h": 50, "field": "items",
                     "columns": [
                       {"header": "商品", "field": "productName"},
                       {"header": "金额", "field": "amount"}
                     ]}
                  ]
                }
                """;
        String html = formatEngine.renderToHtml(template,
                "{\"items\":[{\"productName\":\"商品A\",\"amount\":8888.88}]}");

        assertTrue(html.contains("***"), "MASK 模式应输出 ***");
        assertFalse(html.contains("8888.88"));
    }

    @Test
    @DisplayName("priceVisibility=HIDE：即使 hidePrices=false 也隐藏")
    void testPriceVisibilityHide() {
        String template = """
                {
                  "paperSize": "A4",
                  "hidePrices": false,
                  "priceVisibility": "HIDE",
                  "components": [
                    {"type": "table", "x": 0, "y": 0, "w": 190, "h": 50, "field": "items",
                     "columns": [
                       {"header": "商品", "field": "productName"},
                       {"header": "金额", "field": "amount"}
                     ]}
                  ]
                }
                """;
        String html = formatEngine.renderToHtml(template,
                "{\"items\":[{\"productName\":\"商品A\",\"amount\":7777.77}]}");

        assertFalse(html.contains("7777.77"));
        assertFalse(html.contains("***"), "HIDE 模式应留空而不是掩码");
    }

    @Test
    @DisplayName("未配置水印/公章时输出保持不变（不生成叠加层）")
    void testNoOverlayWhenNotConfigured() {
        String template = """
                {"paperSize":"A4","components":[
                  {"type":"label","x":0,"y":0,"w":100,"h":10,"content":"普通单据"}]}
                """;
        String html = formatEngine.renderToHtml(template, "{}");

        assertTrue(html.contains("普通单据"));
        assertFalse(html.contains("print-watermark-layer"));
        assertFalse(html.contains("print-stamp"));
    }
}
