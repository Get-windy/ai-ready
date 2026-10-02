package cn.aiedge.common.utils;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 报表结果行（{@code List<Map<String,Object>>}）的排序（全站唯一实现）。
 *
 * <p>报表的「按某列排序」既可能排数值列也可能排文本列，而 Map 取值只有 Object，
 * 直接 {@code toString().compareTo} 会把 10 排到 9 前面。故此处约定：
 * <b>两侧都是 {@link Number} 时按数值比，否则按字符串比；null 一律排最后</b>（与 SQL 的
 * {@code ORDER BY ... NULLS LAST} 一致）。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class ReportRows {

    private ReportRows() {
    }

    /**
     * 按字段排序（原地）。
     *
     * @param rows  待排序结果行
     * @param field 排序字段名
     * @param asc   true 升序，false 降序
     */
    public static void sortBy(List<Map<String, Object>> rows, String field, boolean asc) {
        Comparator<Map<String, Object>> comparator = (a, b) -> {
            Object va = a.get(field);
            Object vb = b.get(field);
            if (va == null && vb == null) {
                return 0;
            }
            if (va == null) {
                return 1;
            }
            if (vb == null) {
                return -1;
            }
            if (va instanceof Number && vb instanceof Number) {
                return NumberParsers.toDecimal(va).compareTo(NumberParsers.toDecimal(vb));
            }
            return va.toString().compareTo(vb.toString());
        };
        rows.sort(asc ? comparator : comparator.reversed());
    }
}
