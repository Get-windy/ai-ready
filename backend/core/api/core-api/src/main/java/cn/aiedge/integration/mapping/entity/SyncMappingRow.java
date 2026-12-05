package cn.aiedge.integration.mapping.entity;

import cn.aiedge.integration.mapping.support.JsonbTypeHandler.MapJsonbTypeHandler;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 字段映射**行**（物理表仍是 {@code sync_field_mapping}，v2 只加列不改名）。
 *
 * <p>与旧实体 {@code cn.aiedge.integration.model.SyncFieldMapping} 指向同一张表，
 * 但面向 v2 语义：显式 {@code scope}（HEADER/DETAIL）取代「{@code source_label} 以
 * 「明细.」开头」的隐含约定；结构化 {@code transform_config}（jsonb）取代裸 JSON 字符串
 * {@code transform_rule}；{@code mapping_status} 区分草稿行与已发布行。</p>
 *
 * <p><b>为什么另建实体而不是给旧实体加字段</b>：旧实体的 {@code id} 是
 * {@code IdType.AUTO}（库里该列确实是 BIGSERIAL），而 v2 新行需要与旧行共存；
 * 用独立实体可以把 v2 的读写口径（草稿/发布、jsonb、版本）集中在一处，
 * 不去动旧接口的行为（旧接口必须保持可用）。</p>
 *
 * <p>⚠️ 本表在 {@code IGNORE_TENANT_TABLES} 里：{@code tenant_id} 是数据归属列，
 * 所有读写都必须显式按 {@code profile_id} / {@code tenant_id} 过滤。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_field_mapping")
public class SyncMappingRow {

    /** 库里是 BIGSERIAL，交由数据库生成（与旧实体一致） */
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 兼容旧列：同步配置 id；平台通用映射为 0 */
    private Long sourceConfigId;

    /** v2：映射方案 id */
    private Long profileId;

    private String sourceType;

    /** 单据类型（601/604/…） */
    private String billType;

    /** HEADER / DETAIL */
    private String scope;

    private String sourceField;

    private String sourceLabel;

    private String targetField;

    private String targetLabel;

    /** direct / enum / default / to_str / to_int / to_float / to_date / to_bool / lookup */
    private String transformType;

    /** 结构化转换配置（jsonb）；也是旧 transform_rule 的自然归宿 */
    @TableField(value = "transform_config", typeHandler = MapJsonbTypeHandler.class)
    private Map<String, Object> transformConfig = new LinkedHashMap<>();

    /** 旧列：转换规则（JSON 字符串）。v2 写入时保留一份，便于旧引擎/旧接口读取 */
    private String transformRule;

    /** 值字典编码（transform_type=enum 时可替代内联 mapping） */
    private String valueMapCode;

    private String defaultValue;

    private Boolean required;

    private Integer sortOrder;

    /** 1=启用, 0=禁用 */
    private Integer status;

    /** 兼容旧列：映射方案编码（= profile.profile_code） */
    private String profile;

    /** DRAFT / PUBLISHED */
    private String mappingStatus;

    /** 该行所属的已发布版本号 */
    private Integer mappingVersion;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;
}
