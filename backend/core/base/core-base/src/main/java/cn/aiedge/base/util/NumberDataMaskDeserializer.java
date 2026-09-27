package cn.aiedge.base.util;

import cn.aiedge.base.annotation.DataMaskNumber;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;

import java.io.IOException;
import java.math.BigDecimal;

/**
 * 数字型敏感字段（金额 / 成本价 / 折扣率 / 欠款等）的**写入侧**闸门，
 * 配合 {@link DataMaskNumber} 使用（与 {@link NumberDataMaskSerializer} 对称）。
 *
 * <p>数字字段只支持「可见 / 隐藏」两态，隐藏时读不下发、写不接受非空值。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.29
 */
public class NumberDataMaskDeserializer extends JsonDeserializer<BigDecimal> implements ContextualDeserializer {

    private final String table;

    /** 当前属性名（Java 属性名），与 table 一起构成 sys_field_permission 的匹配键 */
    private final String fieldName;

    /** 默认构造（Jackson 内省用） */
    public NumberDataMaskDeserializer() {
        this(null, null);
    }

    public NumberDataMaskDeserializer(String table, String fieldName) {
        this.table = table;
        this.fieldName = fieldName;
    }

    @Override
    public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        BigDecimal value = p.getDecimalValue();
        FieldPermissionCache.assertWritable(p, table, fieldName, value);
        return value;
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
        if (property == null) {
            return this;
        }
        DataMaskNumber ann = property.getAnnotation(DataMaskNumber.class);
        if (ann == null) {
            ann = property.getContextAnnotation(DataMaskNumber.class);
        }
        if (ann == null) {
            return this;
        }
        return new NumberDataMaskDeserializer(ann.table(), property.getName());
    }
}
