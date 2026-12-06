package cn.aiedge.integration.mapping.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import cn.aiedge.integration.mapping.support.JsonbTypeHandler.MapJsonbTypeHandler;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 映射方案发布/回滚审计（sync_mapping_audit）。
 *
 * <p>每次「发布」或「回滚」写一条：谁（{@code actor_id} / {@code actor_name}）、
 * 什么时候（{@code create_time}）、对哪个方案第几版（{@code profile_id} / {@code version}）、
 * 发布了多少行、涉及哪些单据类型。</p>
 *
 * <p><b>刻意不做逐字段 diff</b>：字段级差异由 {@code sync_mapping_revision.snapshot} 承担，
 * 审计行只回答「这次动作本身是什么」。{@code diff_jsonb} 留成 jsonb，是为了将来真要补
 * 内容摘要时**不必再改表**。</p>
 *
 * <p>⚠️ 本表**只增不改**：没有 {@code deleted} / {@code version} 逻辑列，也没有
 * {@code update_time} —— 结构上就不提供「改历史审计」的路径。</p>
 *
 * <p>⚠️ 归属口径与 v2 四张表一致：{@code tenant_id} 是**数据归属列**（0 = 平台通用方案），
 * 不是会话过滤列。因此本表需登记在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}，
 * 否则租户会话读平台通用方案的审计行会被租户插件注入条件而查不到
 * （漏登记的后果与 {@code sync_mapping_revision} 完全相同）。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_mapping_audit")
public class SyncMappingAudit {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    /** 方案 id（归属由它表达；本表不按 tenant_id 做可见性过滤） */
    private Long profileId;

    /** 数据归属租户；0 = 平台通用方案 */
    private Long tenantId;

    /** 本次发布生成的版本号（与 profile.current_version 对齐） */
    private Integer version;

    /** 动作：{@link #ACTION_PUBLISH}（回滚也经发布落地，remark 里注明回滚来源版本） */
    private String action;

    /** 操作人用户 id（取不到时为 0，与 published_by 口径一致） */
    private Long actorId;

    /** 操作人显示名快照：用户改名/注销后审计仍可读 */
    private String actorName;

    /** 本次发布的映射行数 */
    private Integer rowCount;

    /** 本次涉及的单据类型（去重、逗号分隔） */
    private String billTypes;

    /** 发布备注 / 回滚说明 */
    private String remark;

    /**
     * 精简变更描述，例如
     * {@code {"billTypes":["sale_order"],"rows":12,"status":"PUBLISHED"}}。
     *
     * <p>不是逐字段 diff；用 {@code MapJsonbTypeHandler} 显式按 jsonb 发送，
     * 避免 PG 因 varchar 类型拒绝写入。</p>
     */
    @TableField(value = "diff_jsonb", typeHandler = MapJsonbTypeHandler.class)
    private Map<String, Object> diffJsonb = new LinkedHashMap<>();

    /** 审计产生时间（动作发生时刻，不是数据变更时刻） */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 动作：发布 */
    public static final String ACTION_PUBLISH = "PUBLISH";

    /** 动作：回滚 */
    public static final String ACTION_ROLLBACK = "ROLLBACK";
}
