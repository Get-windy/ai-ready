package cn.aiedge.erp.pricing.strategy.algorithm.pricing;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 定价策略参数读取（本包 4 个定价算法共用）。
 *
 * <p>策略参数是一张 {@code Map<String, Object>}（来自 {@code PricingStrategy.parameters} 的 JSON 反序列化），
 * 取数时既可能是 {@link BigDecimal}，也可能是 JSON 反序列化出来的 {@link Number}/{@link String}，
 * 故统一在此做类型归一；取不到或解析失败一律回落到默认值，不抛异常。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class PricingParameterUtils {

    private PricingParameterUtils() {
    }

    /**
     * 从策略参数里取一个数值型配置项。
     *
     * @param parameters   策略参数，可为 null
     * @param fieldName    参数名
     * @param defaultValue 取不到或无法解析时的默认值
     * @return 参数值；永不返回 null（除非 defaultValue 本身为 null）
     */
    public static BigDecimal extract(Map<String, Object> parameters, String fieldName, BigDecimal defaultValue) {
        if (parameters == null) {
            return defaultValue;
        }

        try {
            Object value = parameters.get(fieldName);
            if (value instanceof BigDecimal) {
                return (BigDecimal) value;
            } else if (value instanceof Number) {
                return new BigDecimal(value.toString());
            } else if (value instanceof String) {
                return new BigDecimal((String) value);
            }
        } catch (Exception e) {
            // 参数是用户填的自由文本，解析失败按「未配置」处理，交由调用方用默认值继续
        }

        return defaultValue;
    }
}
