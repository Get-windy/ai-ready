package cn.aiedge.base.util;

import cn.aiedge.base.annotation.DataMaskNumber;
import cn.aiedge.base.entity.SysFieldPermission;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.math.BigDecimal;

/**
 * 数字型敏感字段（金额/成本价/折扣率等）的脱敏序列化器，配合 {@link DataMaskNumber} 使用。
 *
 * <p>只有一个动作：当前用户所属角色把该「表.字段」配成不可见（{@code visible = 0}）时输出字符串
 * {@value DataMaskSerializer#MASKED_VALUE}，否则原样输出数字。数字没有「部分打码」的通用形式，故不支持 maskType。</p>
 *
 * <p><b>注意</b>：不可见时 JSON 类型会从 number 变成 string（{@code "**"}），
 * 依赖该字段做数值计算的调用方必须先判空/判类型，不能直接 {@code BigDecimal} 解析。</p>
 *
 * <p>配置读取失败一律降级为「按原值输出」，绝不因脱敏链路异常导致响应序列化失败。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
public class NumberDataMaskSerializer extends JsonSerializer<BigDecimal> implements ContextualSerializer {

    private final String table;

    /** 当前属性名，与 table 一起构成 sys_field_permission 的匹配键 */
    private final String fieldName;

    /** 默认构造（Jackson 反序列化用） */
    public NumberDataMaskSerializer() {
        this(null, null);
    }

    public NumberDataMaskSerializer(String table, String fieldName) {
        this.table = table;
        this.fieldName = fieldName;
    }

    @Override
    public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider provider) throws IOException {
        // 先判权限：不可见时无论库里有没有值都输出遮蔽码（放在 null 判断之前，
        // 否则「无权限 + 无值」仍是 null，前端分不清「没权限」还是「没数据」）
        SysFieldPermission config = FieldPermissionCache.findForCurrentUser(table, fieldName);
        if (config != null && config.getVisible() != null && config.getVisible() == 0) {
            // 配置为不可见：金额不下发真实值，输出遮蔽码字符串
            // （提示：不要写数字 0，也不要用 null —— 前者会被误读为「真的欠款为 0」，
            //  后者会被前端当成「无数据」，遮蔽码才能表达「无查看权限」）
            gen.writeString(DataMaskSerializer.MASKED_VALUE);
            return;
        }
        if (value == null) {
            gen.writeNull();
            return;
        }
        gen.writeNumber(value);
    }

    /**
     * 非 Jackson 序列化场景按当前用户字段权限决定金额是否可下发。
     * 口径与序列化器一致：{@code visible=0} → null，否则原值。
     *
     * <p>返回类型是 {@link BigDecimal}，无法承载遮蔽码字符串，故这里仍返回 null；
     * 调用方（AI 组装、自定义 DTO）必须把 null 视为「不可见」，不要当 0 使用。</p>
     */
    public static BigDecimal maskForCurrentUser(String table, String fieldName, BigDecimal value) {
        if (value == null) {
            return null;
        }
        SysFieldPermission config = FieldPermissionCache.findForCurrentUser(table, fieldName);
        if (config != null && config.getVisible() != null && config.getVisible() == 0) {
            return null;
        }
        return value;
    }

    @Override
    public JsonSerializer<?> createContextual(SerializerProvider provider, BeanProperty property) {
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
        return new NumberDataMaskSerializer(ann.table(), property.getName());
    }
}
