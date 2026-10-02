package cn.aiedge.base.audit;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.json.JSONUtil;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 字段级变更快照与差异比较（金额 / 状态类字段留痕的公共实现）。
 *
 * <p><b>为什么需要它</b>：审计 B5 复核发现，全仓既有的变更留痕只有「操作了哪个接口」级别
 * （{@code sys_oper_log.diff_data} 列自 V3.8.0 起就存在、注释也写明「记录修改前后的内容差异」，
 * 但**从未有代码写入**）。「谁把订单金额从 100 改成 1」「谁把单据从待审批改成已通过」这类
 * 字段级凭证因此完全缺失。本类是纯函数实现，不依赖 Spring / 数据库，便于单测兜住。</p>
 *
 * <p><b>为什么不直接用 {@code Objects.equals}</b>：金额字段是 {@link BigDecimal}，
 * {@code new BigDecimal("100.00").equals(new BigDecimal("100.0"))} 为 {@code false}，
 * 用 equals 会把「没有实质变化」的写操作全判成变更、留下大量噪声凭证。
 * 故数值统一按 {@code compareTo} 比较。</p>
 *
 * @author AI-Ready Team
 * @since 2026-10-02
 */
public final class FieldChangeDiff {

    private FieldChangeDiff() {
    }

    /**
     * 抓取实体指定字段的当前值快照。
     *
     * <p>写操作前抓一次、写操作后再抓一次，两次交给 {@link #diffJson} 比对。</p>
     *
     * @param entity 实体（可为 null，返回空快照）
     * @param fields 需要留痕的字段名（Java 属性名，走 getter）
     * @return 字段名 → 值 的有序快照
     */
    public static Map<String, Object> capture(Object entity, String... fields) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        if (entity == null || fields == null) {
            return snapshot;
        }
        for (String field : fields) {
            snapshot.put(field, BeanUtil.getProperty(entity, field));
        }
        return snapshot;
    }

    /**
     * 比较前后快照，生成只含**变化字段**的差异 JSON（每个字段带 before/after）。
     *
     * @return 差异 JSON；无任何变化时返回 null（调用方据此跳过留痕，避免刷无意义的日志）
     */
    public static String diffJson(Map<String, Object> before, Map<String, Object> after, String... fields) {
        if (before == null || after == null || fields == null) {
            return null;
        }
        Map<String, Object> changed = new LinkedHashMap<>();
        for (String field : fields) {
            Object beforeValue = before.get(field);
            Object afterValue = after.get(field);
            if (sameValue(beforeValue, afterValue)) {
                continue;
            }
            Map<String, Object> pair = new LinkedHashMap<>();
            pair.put("before", beforeValue);
            pair.put("after", afterValue);
            changed.put(field, pair);
        }
        return changed.isEmpty() ? null : JSONUtil.toJsonStr(changed);
    }

    /**
     * 值是否相等：数值按数值语义比较（{@code 100.00} 与 {@code 100.0} 视为相同），其余按 equals。
     */
    static boolean sameValue(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a instanceof BigDecimal ba && b instanceof BigDecimal bb) {
            return ba.compareTo(bb) == 0;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            return new BigDecimal(na.toString()).compareTo(new BigDecimal(nb.toString())) == 0;
        }
        return Objects.equals(a, b);
    }
}
