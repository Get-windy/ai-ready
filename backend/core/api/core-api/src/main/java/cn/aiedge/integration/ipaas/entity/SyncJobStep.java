package cn.aiedge.integration.ipaas.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * {@code sync_history} 的 <b>iPaaS 视图</b>（带 {@code job_id} 的新列 + 查询用的部分列）。
 *
 * <p><b>为什么不复用 {@code cn.aiedge.integration.model.SyncHistory}</b>：
 * 那是「同步历史」页在用的实体，字段口径与那边的响应契约绑死；本模块只需要
 * 「某次运行下有哪些步骤」这一个切片，另建一个只读视图型实体，改这边不会连带改到旧接口的
 * 响应体（旧接口一律不动，是本批改造的硬约束）。</p>
 *
 * <p><b>本实体只读</b>：{@code sync_history} 的写方是同步引擎（{@code core/target.py}
 * 与 {@code core/master_sync.py}），Java 侧只用它查步骤明细。</p>
 *
 * <p>主键是库侧自增（不是雪花），故 {@code IdType.AUTO}；
 * 与 {@code sync_dead_letter} 同口径：这张表没有 {@code create_by/update_by/deleted}。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_history")
public class SyncJobStep {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long configId;

    /** 冗余的配置名称（引擎写入） */
    private String configName;

    private String sourceType;

    /** 同步方向：恒 inbound */
    private String syncDirection;

    private String syncType;

    /** 单据类型（{@code master:<kind>} 表示基础资料项） */
    private String billType;

    private String status;

    private LocalDateTime startTime;

    /** 最后一次**有数据活动**的时刻（判断「卡住」只能看它，不能看跑了多久） */
    private LocalDateTime lastActivityAt;

    private LocalDateTime endTime;

    private Long durationMs;

    /** 源系统报告的总条数 */
    private Integer sourceTotal;

    private Integer pagesFetched;

    private Integer recordsTotal;

    private Integer recordsSynced;

    private Integer recordsCreated;

    private Integer recordsUpdated;

    private Integer recordsSkipped;

    private Integer recordsFailed;

    private String errorMessage;

    private String errorDetail;

    /** 触发方式: manual/cron */
    private String triggerType;

    private LocalDateTime syncFrom;

    private LocalDateTime syncTo;

    /**
     * 归属的运行 id（V11.754.0 新增列）。
     *
     * <p>引擎在 {@code job_context} 里写完 {@code sync_history} 后会补写这一列；
     * 老数据、或用 once 模式跑的作业该列是 {@code null}（不属于任何运行）。</p>
     */
    private String jobId;

    @TableField("create_by")
    private Long createBy;

    @TableField("create_time")
    private LocalDateTime createTime;
}
