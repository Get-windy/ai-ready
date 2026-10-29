package cn.aiedge.integration.ai;

import cn.aiedge.base.util.DataMaskSerializer;

import java.lang.reflect.Method;
import java.time.temporal.Temporal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把既有实体/DTO 的**白名单字段**转成对外 snake_case Map。
 *
 * <p>为什么不用整对象序列化：Party/Supplier/Invoice 等实体带有银行卡、税号、授信等敏感字段，
 * 直接序列化会绕过 {@code @DataMask} 与最小必要原则。这里按字段白名单取值，
 * 手机号统一走与普通用户相同的字段权限脱敏。</p>
 */
final class AiMaps {

    private AiMaps() {
    }

    static Map<String, Object> pick(Object bean, String... fields) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (bean == null) {
            return out;
        }
        for (String field : fields) {
            Object value = read(bean, field);
            if (value == null) {
                out.put(snake(field), null);
            } else if (value instanceof Enum<?> e) {
                out.put(snake(field), e.name());
            } else if (value instanceof Temporal) {
                out.put(snake(field), value.toString());
            } else {
                out.put(snake(field), mask(field, value));
            }
        }
        return out;
    }

    static List<Map<String, Object>> pickList(Collection<?> beans, String... fields) {
        if (beans == null) {
            return List.of();
        }
        return beans.stream().map(b -> pick(b, fields)).toList();
    }

    static Object read(Object bean, String field) {
        if (bean == null || field == null || field.isEmpty()) {
            return null;
        }
        String getter = "get" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
        try {
            Method method = bean.getClass().getMethod(getter);
            return method.invoke(bean);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    static String snake(String camel) {
        return camel.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    private static Object mask(String field, Object value) {
        if (!(value instanceof String text)) {
            return value;
        }
        if (isPhoneField(field)) {
            // 与普通用户同一套字段权限：biz_party.phone
            return DataMaskSerializer.maskForCurrentUser("biz_party", "phone", text, "PHONE");
        }
        return text;
    }

    private static boolean isPhoneField(String field) {
        return "phone".equals(field)
                || "contactPhone".equals(field)
                || "customerPhone".equals(field)
                || "supplierPhone".equals(field)
                || "receiverPhone".equals(field);
    }
}
