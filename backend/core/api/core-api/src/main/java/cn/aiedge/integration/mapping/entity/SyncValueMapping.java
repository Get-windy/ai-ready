package cn.aiedge.integration.mapping.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import cn.aiedge.integration.mapping.support.JsonbTypeHandler.MapJsonbTypeHandler;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可复用值字典（sync_value_mapping）。
 *
 * <p>把「枚举转换」从每条映射各自的 {@code transform_rule} 里抽出来集中维护：
 * 一份 {@code items} 里的 {@code 显示值 → 落库值} 对应关系，可以被任意多条映射引用。</p>
 *
 * <p>⚠️ 本表在 {@code IGNORE_TENANT_TABLES} 里（{@code tenant_id} 是数据归属列：0 = 平台通用字典），
 * 查询必须显式 {@code tenant_id IN (本租户, 0)}，写/删只允许本租户。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_value_mapping")
public class SyncValueMapping {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    /** 数据归属租户；0 = 平台通用 */
    private Long tenantId;

    private String sourceType;

    /** 字典编码（映射行通过 value_map_code 引用） */
    private String mapCode;

    private String mapName;

    private String description;

    /**
     * 字典项：{@code {"现金": 0, "挂账": 1}}。
     *
     * <p>键 = 源系统的**显示值**，值 = 本地落库值（可以是数字、字符串、布尔）。
     * 用有序 Map 保证导出/回显顺序与录入一致。</p>
     */
    @TableField(value = "items_json", typeHandler = MapJsonbTypeHandler.class)
    private Map<String, Object> items = new LinkedHashMap<>();

    /** 1=启用, 0=禁用 */
    private Integer status;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    @TableLogic
    private Integer deleted;

    private Integer version;
}
