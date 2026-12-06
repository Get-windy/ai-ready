package cn.aiedge.integration.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 同步配置变更审计（{@code sync_config_audit}，见迁移 {@code V11.759.0}）。
 *
 * <p>每次保存配置时，对**发生变化的**高影响字段各写一行：谁、什么时候、把哪个字段
 * 从什么改成了什么。它回答的是「阶段是什么时候从外链为准推到双系统并行的」这类问题 ——
 * {@code sync_data_source.update_time / update_by} 只能告诉你「最后一次是谁改的」。</p>
 *
 * <p>字段清单是**收敛的**（{@link #FIELD_PHASE} / {@link #FIELD_SYNC_CRON} /
 * {@link #FIELD_AUTO_SYNC_ENABLED} / {@link #FIELD_STATUS} / {@link #FIELD_BILL_TYPES}）：
 * 它们直接决定「系统会不会自己跑起来」，值得逐字段留痕；账号口令、备注之类不记
 * （口令绝不能进审计，见 {@code SyncConfigServiceImpl#updateConfig} 的写入点）。</p>
 *
 * <p>⚠️ 本表**只增不改**：没有 {@code deleted} / {@code update_time}，也没有提供
 * update/delete 的便捷方法。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_config_audit")
public class SyncConfigAudit {

    /** 审计行 id（雪花号：与全仓主键口径一致，插入前由 MP 生成） */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /**
     * 租户 id —— **会话隔离列**，读写都必须显式带上。
     *
     * <p>按字符串下发：租户号是 61 位雪花号，走 JSON number 到前端会被 double 截断
     * （同 {@link SyncDataSourceConfig#tenantId} 那处的口径）。</p>
     */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long tenantId;

    /** 配置 id（同样按字符串下发，理由同上） */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long configId;

    /** 操作人用户 id（取不到时为 0） */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long actorId;

    /** 操作人显示名快照：用户改名/注销后审计仍可读 */
    private String actorName;

    /** 发生变化的字段名，取值见 {@code FIELD_*} 常量 */
    private String fieldName;

    /** 变更前的值（{@code null} 表示原本为空） */
    private String oldValue;

    /** 变更后的值 */
    private String newValue;

    /** 变更发生时间 */
    private LocalDateTime createTime;

    /** 切换阶段（external_primary / dual / internal_only） */
    public static final String FIELD_PHASE = "phase";
    /** 定时同步的 cron 表达式 */
    public static final String FIELD_SYNC_CRON = "sync_cron";
    /** 分时段自动同步间隔（JSON 数组） */
    public static final String FIELD_SYNC_WINDOWS = "sync_windows";
    /** 是否允许后台定时自动同步（0/1） */
    public static final String FIELD_AUTO_SYNC_ENABLED = "auto_sync_enabled";
    /** 配置是否启用（0/1） */
    public static final String FIELD_STATUS = "status";
    /** 同步哪些单据类型（JSON 串） */
    public static final String FIELD_BILL_TYPES = "bill_types";
}
