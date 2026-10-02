package cn.aiedge.common.utils;

import java.math.BigDecimal;

/**
 * 报表/聚合结果里的数值取数（全站唯一实现）。
 *
 * <p>MyBatis 聚合查询回来的 {@code Map<String,Object>} 里，同一个数值列可能是
 * {@link BigDecimal}（numeric）、{@link Number}（count/bigint）或 {@link String}（某些驱动/视图），
 * 各报表 Service 为此各自抄了一份 {@code toDecimal}。统一在此实现：**空值与非数值一律按 0 处理，不抛异常**
 * ——报表缺列时页面显示 0 比整页 500 合理。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class NumberParsers {

    private NumberParsers() {
    }

    /**
     * 宽松转 {@link BigDecimal}。
     *
     * @param value 任意数值列取值，可为 null
     * @return 数值；null / 无法解析时返回 {@link BigDecimal#ZERO}
     */
    public static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
