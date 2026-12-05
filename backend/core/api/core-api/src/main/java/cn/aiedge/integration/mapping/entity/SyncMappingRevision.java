package cn.aiedge.integration.mapping.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import cn.aiedge.integration.mapping.support.JsonbTypeHandler.ListJsonbTypeHandler;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 映射方案发布快照（sync_mapping_revision）。
 *
 * <p>每次发布写一条：{@code snapshot} 是当时的**全部映射行**（jsonb 数组），
 * 回滚时按它重建草稿再发布为新版本。快照不可变 —— 只增不改。</p>
 *
 * <p>⚠️ 本表没有 tenant_id（归属由 profile_id 决定），在
 * {@code IGNORE_TENANT_TABLES} 里；读它必须先校验 profile 归属。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_mapping_revision")
public class SyncMappingRevision {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    private Long profileId;

    /** 版本号（与 profile.current_version 对齐，同 profile 内唯一） */
    private Integer version;

    /**
     * 发布快照：{@code [{列名: 值}, ...]}，每项对应一条 sync_field_mapping 行。
     *
     * <p>刻意用「列名 → 值」的松散结构而不是绑定实体的强类型结构：快照是**历史事实**，
     * 将来表加列/改列时旧快照仍要能读出来并回滚。</p>
     */
    @TableField(value = "snapshot", typeHandler = ListJsonbTypeHandler.class)
    private List<Map<String, Object>> snapshot;

    private String remark;

    private LocalDateTime publishedAt;

    private Long publishedBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
