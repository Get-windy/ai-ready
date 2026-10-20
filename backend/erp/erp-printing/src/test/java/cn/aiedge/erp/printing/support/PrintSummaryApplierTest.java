package cn.aiedge.erp.printing.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 汇总打印分组：属性商品 / 批次效期 / 空数据 / 字段缺失。
 */
@DisplayName("汇总打印分组")
class PrintSummaryApplierTest {

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return row;
    }

    @Test
    @DisplayName("属性商品：同商品同属性求和，属性不同不并组，行号重排")
    void groupsByProductAndAttribute() {
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(row("lineNo", 1, "productId", 1L, "productName", "甲",
                "lineAttribute", "红", "quantity", new BigDecimal("1"), "amount", new BigDecimal("10")));
        items.add(row("lineNo", 2, "productId", 1L, "productName", "甲",
                "lineAttribute", "红", "quantity", new BigDecimal("2"), "amount", new BigDecimal("20")));
        items.add(row("lineNo", 3, "productId", 1L, "productName", "甲",
                "lineAttribute", "蓝", "quantity", new BigDecimal("3"), "amount", new BigDecimal("30")));
        items.add(row("lineNo", 4, "productId", 2L, "productName", "乙",
                "lineAttribute", "红", "quantity", new BigDecimal("4"), "amount", new BigDecimal("40")));

        List<Map<String, Object>> result = PrintSummaryApplier.summarize(
                items, PrintSummaryApplier.Mode.PRODUCT_ATTR);

        assertEquals(3, result.size());
        assertEquals(new BigDecimal("3"), result.get(0).get("quantity"));
        assertEquals(new BigDecimal("30"), result.get(0).get("amount"));
        assertEquals("红", result.get(0).get("lineAttribute"));
        assertEquals(1, result.get(0).get("lineNo"));

        assertEquals(new BigDecimal("3"), result.get(1).get("quantity"));
        assertEquals("蓝", result.get(1).get("lineAttribute"));
        assertEquals(2, result.get(1).get("lineNo"));

        assertEquals(new BigDecimal("4"), result.get(2).get("quantity"));
        assertEquals(3, result.get(2).get("lineNo"));

        // 入参不被修改
        assertEquals(new BigDecimal("1"), items.get(0).get("quantity"));
    }

    @Test
    @DisplayName("属性商品：兼容 productAttribute / productLineAttr / specification 等真实字段名")
    void productAttrAliases() {
        List<Map<String, Object>> result = PrintSummaryApplier.summarize(List.of(
                row("productId", 1L, "productAttribute", "A", "quantity", 1),
                row("productId", 1L, "productAttribute", "A", "quantity", 2),
                row("productId", 1L, "specification", "500g", "quantity", 3)
        ), PrintSummaryApplier.Mode.PRODUCT_ATTR);

        // A 组两条；规格维度不同的行与 A 不同组
        assertEquals(2, result.size());
        assertEquals(3, ((BigDecimal) result.get(0).get("quantity")).intValue());
        assertEquals(3, ((BigDecimal) result.get(1).get("quantity")).intValue());
    }

    @Test
    @DisplayName("批次效期：同批号同效期求和，效期不同不并组，非批次行保持独立")
    void groupsByBatchAndExpiry() {
        List<Map<String, Object>> result = PrintSummaryApplier.summarize(List.of(
                row("lineNo", 1, "productId", 1L, "batchNo", "P001", "expiryDate", "2027-01-01", "quantity", 1),
                row("lineNo", 2, "productId", 1L, "batchNo", "P001", "expiryDate", "2027-01-01", "quantity", 2),
                row("lineNo", 3, "productId", 1L, "batchNo", "P001", "expiryDate", "2027-02-01", "quantity", 3),
                row("lineNo", 4, "productId", 2L, "quantity", 4)
        ), PrintSummaryApplier.Mode.BATCH_EXPIRY);

        assertEquals(3, result.size());
        assertEquals(new BigDecimal("3"), result.get(0).get("quantity"));
        assertEquals(1, result.get(0).get("lineNo"));
        assertEquals(new BigDecimal("3"), result.get(1).get("quantity"));
        assertEquals(2, result.get(1).get("lineNo"));
        // 无批号/效期的行不与其他无批次行合并（未参与求和，保持原值类型）
        assertEquals(4, ((Number) result.get(2).get("quantity")).intValue());
        assertEquals(3, result.get(2).get("lineNo"));
    }

    @Test
    @DisplayName("批次效期：批号字段兼容 batchCode / batchNumber，同值可并组")
    void batchAliases() {
        List<Map<String, Object>> result = PrintSummaryApplier.summarize(List.of(
                row("batchCode", "B1", "quantity", 1),
                row("batchNumber", "B1", "quantity", 2)
        ), PrintSummaryApplier.Mode.BATCH_EXPIRY);

        assertEquals(1, result.size());
        assertEquals(new BigDecimal("3"), result.get(0).get("quantity"));
    }

    @Test
    @DisplayName("空数据：返回空列表，不抛异常")
    void emptyItems() {
        assertTrue(PrintSummaryApplier.summarize(List.of(), PrintSummaryApplier.Mode.PRODUCT_ATTR).isEmpty());
        assertTrue(PrintSummaryApplier.summarize(null, PrintSummaryApplier.Mode.BATCH_EXPIRY).isEmpty());
    }

    @Test
    @DisplayName("分组字段完全缺失：放弃汇总并原样返回副本")
    void missingDimensionFields() {
        List<Map<String, Object>> items = List.of(row("quantity", 1), row("quantity", 2));

        List<Map<String, Object>> byProduct = PrintSummaryApplier.summarize(
                items, PrintSummaryApplier.Mode.PRODUCT_ATTR);
        List<Map<String, Object>> byBatch = PrintSummaryApplier.summarize(
                items, PrintSummaryApplier.Mode.BATCH_EXPIRY);

        assertEquals(2, byProduct.size());
        assertEquals(2, byBatch.size());
        assertNotSame(items.get(0), byBatch.get(0));
    }

    @Test
    @DisplayName("数量字段缺失：仍可分组，但不写数量；金额照常求和")
    void missingQuantityKeepsGrouping() {
        List<Map<String, Object>> result = PrintSummaryApplier.summarize(List.of(
                row("productId", 1L, "lineAttribute", "A", "amount", new BigDecimal("5.5")),
                row("productId", 1L, "lineAttribute", "A", "amount", new BigDecimal("4.5"))
        ), PrintSummaryApplier.Mode.PRODUCT_ATTR);

        assertEquals(1, result.size());
        assertFalse(result.get(0).containsKey("quantity"));
        assertEquals(new BigDecimal("10.0"), result.get(0).get("amount"));
    }

    @Test
    @DisplayName("NONE：返回副本，不改动原数据")
    void modeNoneReturnsCopy() {
        List<Map<String, Object>> items = List.of(row("productId", 1L, "quantity", 1));
        List<Map<String, Object>> result = PrintSummaryApplier.summarize(
                items, PrintSummaryApplier.Mode.NONE);

        assertEquals(1, result.size());
        assertNotSame(items.get(0), result.get(0));
        assertEquals(PrintSummaryApplier.Mode.NONE, PrintSummaryApplier.parseMode(null));
        assertEquals(PrintSummaryApplier.Mode.PRODUCT_ATTR,
                PrintSummaryApplier.parseMode("product_attr"));
        assertEquals(PrintSummaryApplier.Mode.NONE, PrintSummaryApplier.parseMode("unknown"));
    }
}
