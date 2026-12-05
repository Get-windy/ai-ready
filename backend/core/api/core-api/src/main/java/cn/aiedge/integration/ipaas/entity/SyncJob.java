package cn.aiedge.integration.ipaas.entity;

import cn.aiedge.integration.mapping.support.JsonbTypeHandler.ListJsonbTypeHandler;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 外链同步**运行汇总**（{@code sync_job}，迁移 V11.754.0）。
 *
 * <p>一次「点同步」= 一行 {@code sync_job}；它下挂的每个单据类型是
 * {@code sync_history} 里的一行（{@code sync_history.job_id} 指回来）。回答的是
 * 「这次运行跑了几类、整体成没成、跑多久、拉了多少条」，而不是「某一类单据的历史」。</p>
 *
 * <p><b>双写真相</b>：引擎（{@code sync-engine/core/job_recorder.py}）与 Java 侧都会写这张表，
 * 且两边按 {@code (tenant_id, job_id)} 的**同一幂等口径** upsert：</p>
 * <ul>
 *   <li>引擎按 {@code job_recorder.start_job/finish_job} 维护状态与计数；</li>
 *   <li>Java 侧在「手动触发」时先登记一行（{@code queued}），让用户在页面上**立刻**能看到这次运行，
 *       并把本次运行的 {@code jobId} 作为同步历史的 {@code job_id} 返回 —— 引擎当前版本
 *       （{@code api_server.trigger_sync}）自己生成 16 位随机 jobId 且不回填 history，
 *       因此 Java 侧以自己登记的 jobId 作为「运行」的对外标识（见
 *       {@code SyncIpaasServiceImpl#triggerJob} 的口径说明）。</li>
 * </ul>
 *
 * <p><b>租户隔离</b>：本表**有** {@code tenant_id} 且**不**在
 * {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 里 ⇒ 租户插件自动注入；
 * 但手写 SQL（统计聚合）不会被注入，必须显式带 {@code tenant_id}。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_job")
public class SyncJob {

    /** 主键：雪花 ID（迁移里是 `BIGINT PRIMARY KEY`，没有 DB 默认值） */
    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    /** 归属租户（插件自动注入读条件；写入由业务显式赋值） */
    private Long tenantId;

    /** 归属的同步配置（{@code sync_data_source.id}） */
    private Long configId;

    /**
     * 运行标识（{@code VARCHAR(64)}）。
     *
     * <p>与 {@code sync_history.job_id} / {@code sync_dead_letter.job_id} 同值，
     * 是把「一次运行」和它的步骤明细、错误行串起来的唯一钥匙。</p>
     */
    private String jobId;

    /** 外部系统类型（ql361 = 来肯云商） */
    private String sourceType;

    /** 同步类型：full / incremental / repair / master / update */
    private String syncType;

    /** 触发方式：manual / cron / api / retry */
    private String triggerType;

    /** 状态：queued / running / success / partial / failed / cancelled */
    private String status;

    /**
     * 本次运行覆盖的单据类型数组（jsonb 数组，如 {@code ["601","602"]}）。
     *
     * <p>由 {@code ListJsonbTypeHandler} 按 {@code jsonb} 发送/读回（本仓连接没开
     * {@code stringtype=unspecified}，不加处理器时 jsonb 列会直接拒绝 varchar 值）；
     * 处理器泛型是 {@code List<Map<String,Object>>}，写入时按**运行时类型**序列化，
     * 因此写进去的仍是 {@code ["601","602"]} 这样的字符串数组。
     * 元素可以是单据类型码，也可以是 {@code master:goods} 这类基础资料项。</p>
     */
    @TableField(value = "bill_types", typeHandler = ListJsonbTypeHandler.class)
    private List<Map<String, Object>> billTypes;

    /** 步骤总数（= bill_types 去重后的个数） */
    private Integer totalSteps;

    /** 已完成步骤数 */
    private Integer finishedSteps;

    private Long recordsTotal;

    private Long recordsSynced;

    private Long recordsCreated;

    private Long recordsUpdated;

    private Long recordsSkipped;

    private Long recordsFailed;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 耗时（毫秒）；运行中为 null */
    private Long durationMs;

    /** 失败/部分失败的原因（引擎侧截断到 4000 字符） */
    private String errorMessage;

    /** 触发者（当前登录用户） */
    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;

    /** 乐观锁列（迁移里 NOT NULL DEFAULT 0；本实体不做条件更新，故不加 @Version） */
    private Integer version;
}
