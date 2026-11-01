package cn.aiedge.base.util;

import cn.aiedge.base.annotation.DataMask;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;

import java.io.IOException;

/**
 * 敏感字符串字段的**写入侧**闸门，配合 {@link DataMask} 使用（与 {@link DataMaskSerializer} 对称）。
 *
 * <p>此前字段级权限只有输出一半：{@code sys_field_permission} 把某「表.字段」配成隐藏后，
 * 值不再下发，但客户端仍可直接 POST 该字段并正常落库 —— 「能让别人看不见，挡不住别人写」。
 * 本类补上另一半。</p>
 *
 * <p>判定口径与放行条件见 {@link FieldPermissionCache#assertWritable}：只拦「隐藏 + 提交了非空值」。</p>
 *
 * <p>遮蔽码 {@value DataMaskSerializer#MASKED_VALUE} 是「无查看权限」的回显，不是真实值：
 * 收到时按「未修改」处理（返回 null），不计入越权提交。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.29
 */
public class DataMaskDeserializer extends JsonDeserializer<String> implements ContextualDeserializer {

    private final String table;

    /** 当前属性名（Java 属性名），与 table 一起构成 sys_field_permission 的匹配键 */
    private final String fieldName;

    /** 默认构造（Jackson 内省用） */
    public DataMaskDeserializer() {
        this(null, null);
    }

    public DataMaskDeserializer(String table, String fieldName) {
        this.table = table;
        this.fieldName = fieldName;
    }

    @Override
    public String deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        String value = p.getValueAsString();
        // 读侧对「不可见」字段下发遮蔽码，前端/回填表单会原样回传。
        // 这种值不是用户输入的新数据，语义是「本次不修改」：
        // 返回 null（更新时被忽略），既不会把 "**" 写进库，也不会被下面的写侧闸门判成越权提交而保存失败。
        if (isMaskedValue(value)) {
            return null;
        }
        FieldPermissionCache.assertWritable(p, table, fieldName, value);
        return value;
    }

    /** 是否为「无查看权限」的遮蔽码（容忍首尾空白） */
    private static boolean isMaskedValue(String value) {
        return value != null && DataMaskSerializer.MASKED_VALUE.equals(value.trim());
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
        if (property == null) {
            return this;
        }
        DataMask ann = property.getAnnotation(DataMask.class);
        if (ann == null) {
            ann = property.getContextAnnotation(DataMask.class);
        }
        if (ann == null) {
            return this;
        }
        return new DataMaskDeserializer(ann.table(), property.getName());
    }
}
