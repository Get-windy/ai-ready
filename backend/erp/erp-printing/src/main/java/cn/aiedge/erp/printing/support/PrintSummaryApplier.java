package cn.aiedge.erp.printing.support;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 明细汇总（纯函数，不改动入参）。
 *
 * <p>两种口径：</p>
 * <ul>
 *   <li>{@code PRODUCT_ATTR}：按 {@code productId} + 属性字段分组，数量与金额求和；</li>
 *   <li>{@code BATCH_EXPIRY}：按批号 + 到期日期分组，数量与金额求和。</li>
 * </ul>
 *
 * <p><b>字段名必须来自真实实体</b>：各模块明细实体的命名并不统一（销售订单是
 * {@code lineAttribute}，零售/出库是 {@code productAttribute}，退货是 {@code productLineAttr}，
 * 批号既有 {@code batchNo} 也有 {@code batchCode}/{@code batchNumber}），所以这里只收敛同义名；
 * 某一行缺分组字段时保持独立行，不把不相关的行并成一条。完全取不到分组维度时整体放弃汇总并 warn。</p>
 *
 * <p>汇总后的数量/金额仍是数值（打印设置的定长格式化由 {@link PrintBehaviorApplier} 在其后执行），
 * 因此模板里的 {@code agg: "sum"} 口径不变。</p>
 */
@Slf4j
public final class PrintSummaryApplier {

    public enum Mode {
        NONE,
        PRODUCT_ATTR,
        BATCH_EXPIRY
    }

    private static final List<String> QTY_ALIASES =
            List.of("quantity", "qty", "billQty", "outQty", "inQty", "数量");

    private static final List<String> AMOUNT_ALIASES =
            List.of("amount", "lineAmount", "billAmount", "金额");

    private static final List<String> PRODUCT_ALIASES =
            List.of("productId", "productCode", "productName");

    /** 属性字段（按实际实体命名收敛；specification/spec 作为最后的规格维度） */
    private static final List<String> ATTR_ALIASES = List.of(
            "lineAttribute", "productAttribute", "productLineAttr",
            "attrValues", "attributeValue", "specification", "spec");

    private static final List<String> BATCH_ALIASES = List.of(
            "batchNo", "batchCode", "batchNumber", "lotNo", "lotNumber", "批号");

    private static final List<String> EXPIRY_ALIASES = List.of(
            "expiryDate", "expireDate", "expirationDate", "validUntil", "validDate", "到期日期");

    private PrintSummaryApplier() {
    }

    /** 解析模式；空值/未知值返回 NONE */
    public static Mode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Mode.NONE;
        }
        try {
            return Mode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("未知的汇总模式：{}，按不汇总处理", raw);
            return Mode.NONE;
        }
    }

    /**
     * 按模式汇总明细。
     *
     * @param items 装配后的明细行（不会被修改）
     * @param mode  汇总模式；null/NONE 或空数据时返回等价的副本
     */
    public static List<Map<String, Object>> summarize(List<Map<String, Object>> items, Mode mode) {
        if (items == null || items.isEmpty()) {
            return new ArrayList<>();
        }
        if (mode == null || mode == Mode.NONE) {
            return copyRows(items);
        }
        return mode == Mode.PRODUCT_ATTR ? summarizeByProductAttr(items) : summarizeByBatchExpiry(items);
    }

    private static List<Map<String, Object>> summarizeByProductAttr(List<Map<String, Object>> items) {
        boolean productPresent = items.stream().anyMatch(row -> firstField(row, PRODUCT_ALIASES) != null);
        if (!productPresent) {
            log.warn("属性商品汇总打印已开启，但明细没有 productId/productCode/productName 字段，本次不汇总");
            return copyRows(items);
        }
        boolean attrPresent = items.stream().anyMatch(row -> firstField(row, ATTR_ALIASES) != null);
        if (!attrPresent) {
            log.warn("属性商品汇总打印已开启，但明细没有属性/规格字段（lineAttribute/productAttribute/"
                    + "attrValues/specification…），仅按商品汇总");
        }

        List<Object> order = new ArrayList<>();
        Map<List<Object>, Accumulator> groups = new LinkedHashMap<>();
        int ungrouped = 0;

        for (Map<String, Object> row : items) {
            Field product = firstField(row, PRODUCT_ALIASES);
            if (product == null) {
                order.add(copyRow(row));
                ungrouped++;
                continue;
            }
            Field attr = firstField(row, ATTR_ALIASES);

            List<Object> key = new ArrayList<>(2);
            key.add(valueKey(product.value()));
            key.add(attr == null ? null : valueKey(attr.value()));

            Accumulator accumulator = groups.get(key);
            if (accumulator == null) {
                accumulator = new Accumulator(copyRow(row));
                groups.put(key, accumulator);
                order.add(accumulator);
            }
            accumulator.add(row);
        }

        if (ungrouped > 0) {
            log.warn("属性商品汇总：{} 行缺少商品标识，已保持独立行", ungrouped);
        }
        return finalizeRows(order);
    }

    private static List<Map<String, Object>> summarizeByBatchExpiry(List<Map<String, Object>> items) {
        boolean batchPresent = items.stream()
                .anyMatch(row -> firstField(row, BATCH_ALIASES) != null
                        || firstField(row, EXPIRY_ALIASES) != null);
        if (!batchPresent) {
            log.warn("批次效期汇总打印已开启，但明细没有 batchNo/expiryDate 字段，本次不汇总");
            return copyRows(items);
        }

        List<Object> order = new ArrayList<>();
        Map<List<Object>, Accumulator> groups = new LinkedHashMap<>();
        int ungrouped = 0;

        for (Map<String, Object> row : items) {
            Field batch = firstField(row, BATCH_ALIASES);
            Field expiry = firstField(row, EXPIRY_ALIASES);
            // 非批次商品（两个维度都没有）不参与分组，否则所有非批次行会被并成一条
            if (batch == null && expiry == null) {
                order.add(copyRow(row));
                ungrouped++;
                continue;
            }

            List<Object> key = new ArrayList<>(2);
            key.add(batch == null ? null : valueKey(batch.value()));
            key.add(expiry == null ? null : valueKey(expiry.value()));

            Accumulator accumulator = groups.get(key);
            if (accumulator == null) {
                accumulator = new Accumulator(copyRow(row));
                groups.put(key, accumulator);
                order.add(accumulator);
            }
            accumulator.add(row);
        }

        if (ungrouped > 0) {
            log.warn("批次效期汇总：{} 行没有批号/到期日期，已保持独立行", ungrouped);
        }
        return finalizeRows(order);
    }

    /** 按首次出现顺序输出；Accumulator 落到汇总行，普通 Map 原样保留 */
    private static List<Map<String, Object>> finalizeRows(List<Object> order) {
        List<Map<String, Object>> result = new ArrayList<>(order.size());
        boolean hasLineNo = false;
        for (Object element : order) {
            Map<String, Object> row = element instanceof Accumulator accumulator
                    ? accumulator.toRow() : castRow(element);
            if (row != null && row.containsKey("lineNo")) {
                hasLineNo = true;
            }
            result.add(row);
        }
        if (hasLineNo) {
            int lineNo = 1;
            for (Map<String, Object> row : result) {
                if (row.containsKey("lineNo")) {
                    row.put("lineNo", lineNo++);
                }
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castRow(Object element) {
        return element instanceof Map ? (Map<String, Object>) element : null;
    }

    private static List<Map<String, Object>> copyRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> copies = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            copies.add(copyRow(row));
        }
        return copies;
    }

    private static Map<String, Object> copyRow(Map<String, Object> row) {
        return new LinkedHashMap<>(row);
    }

    /** 取第一个非空别名字段 */
    private static Field firstField(Map<String, Object> row, List<String> aliases) {
        for (String alias : aliases) {
            Object value = row.get(alias);
            if (value != null && !(value instanceof String text && text.isBlank())) {
                return new Field(alias, value);
            }
        }
        return null;
    }

    private static BigDecimal number(Object value) {
        if (value == null || value instanceof Boolean) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        try {
            return new BigDecimal(String.valueOf(value).replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 分组键值归一化：数值只按数值形态归一（1 与 1.0 视为同一组）；
     * 字符串不做数值化，避免商品编码 "001" 与 "1" 被并组。
     */
    private static Object valueKey(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return "n:" + decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Number number) {
            return "n:" + new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), valueKey(entry.getValue()));
            }
            return "m:" + sorted;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> keys = new ArrayList<>(collection.size());
            for (Object element : collection) {
                keys.add(valueKey(element));
            }
            return "l:" + keys;
        }
        return "s:" + String.valueOf(value).trim();
    }

    private record Field(String key, Object value) {
    }

    /** 一组的累加器：以首行为底稿，数量/金额按组求和 */
    private static final class Accumulator {

        private final Map<String, Object> row;

        private String qtyKey;
        private BigDecimal qtySum = BigDecimal.ZERO;
        private boolean qtySeen;

        private String amountKey;
        private BigDecimal amountSum = BigDecimal.ZERO;
        private boolean amountSeen;

        private Accumulator(Map<String, Object> row) {
            this.row = row;
        }

        private void add(Map<String, Object> source) {
            Field qty = firstField(source, QTY_ALIASES);
            BigDecimal qtyValue = qty == null ? null : number(qty.value());
            if (qtyValue != null) {
                if (qtyKey == null) {
                    qtyKey = qty.key();
                }
                qtySum = qtySum.add(qtyValue);
                qtySeen = true;
            }

            Field amount = firstField(source, AMOUNT_ALIASES);
            BigDecimal amountValue = amount == null ? null : number(amount.value());
            if (amountValue != null) {
                if (amountKey == null) {
                    amountKey = amount.key();
                }
                amountSum = amountSum.add(amountValue);
                amountSeen = true;
            }
        }

        private Map<String, Object> toRow() {
            if (qtyKey != null && qtySeen) {
                row.put(qtyKey, qtySum);
            }
            if (amountKey != null && amountSeen) {
                row.put(amountKey, amountSum);
            }
            return row;
        }
    }
}
