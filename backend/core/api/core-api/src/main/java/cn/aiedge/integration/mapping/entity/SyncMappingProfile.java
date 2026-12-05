package cn.aiedge.integration.mapping.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 外链同步 **映射方案**（sync_mapping_profile）。
 *
 * <p>一个方案 = 某个外部系统（{@code source_type}）下的一套完整字段映射，带
 * 草稿 / 发布 / 版本 / 回滚语义。行归属由 {@code tenant_id} 表达：</p>
 * <ul>
 *   <li>{@code tenant_id = 0} + {@code profile_code = 'default'} ⇒ <b>平台通用方案</b>，
 *       全租户共用、对租户<b>只读</b>，只有平台超管可改（改动会影响所有租户的导入）；</li>
 *   <li>{@code tenant_id = 本租户} ⇒ 本租户自有方案（通常是「复制平台通用方案」得到的）。</li>
 * </ul>
 *
 * <p>⚠️ 本表在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 里（{@code tenant_id} 是数据归属列，
 * 不是会话过滤条件），所有查询都必须显式按 {@code tenant_id} / {@code profile_id} 过滤。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_mapping_profile")
public class SyncMappingProfile {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    /** 数据归属租户；0 = 平台通用 */
    private Long tenantId;

    /** 外部系统类型（ql361 = 来肯云商） */
    private String sourceType;

    /** 方案编码（同租户 + 同 sourceType 下唯一；default = 平台通用方案） */
    private String profileCode;

    /** 方案名称 */
    private String profileName;

    private String description;

    /** 当前已发布版本号（发布一次 +1） */
    private Integer currentVersion;

    /** DRAFT / PUBLISHED / ARCHIVED */
    private String status;

    private Boolean isDefault;

    private LocalDateTime publishedAt;

    private Long publishedBy;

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

    /** 乐观锁列（表结构自带，⚠️ 刻意不加 @Version：避免与既有按 id 的整行更新互相打架） */
    private Integer version;
}
