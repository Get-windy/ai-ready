package cn.aiedge.integration.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 同步历史记录
 */
@Data
@Accessors(chain = true)
@TableName("sync_history")
public class SyncHistory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 关联的同步配置ID */
    private Long configId;

    /** 冗余存储配置名称 */
    private String configName;

    /** 外部系统类型 */
    private String sourceType;

    /** 同步方向 */
    private String syncDirection;

    /** 同步类型: full/incremental */
    private String syncType;

    /** 单据类型 */
    private String billType;

    /** 状态: running/success/failed/partial */
    private String status;

    private LocalDateTime startTime;

    /**
     * 本次同步**最后一次有数据活动**的时刻（引擎每拉完一页盖一次）。
     *
     * <p>判断"卡住"只能用它，不能看跑了多久 —— 全量拉几十万条本来就要跑几小时，
     * 按时间判会误报（2026-10-15 的教训：一次同步跑了 20 小时，但它每分钟都在落数据，
     * 是慢不是卡）。与 {@link #startTime} 一起给前端算"多久没动了"。</p>
     */
    private LocalDateTime lastActivityAt;

    private LocalDateTime endTime;

    /** 耗时毫秒 */
    private Long durationMs;

    /**
     * 源系统报告的**总条数**（第一页即取得，边同步边写）。
     *
     * <p>回答用户口径里的「是全量同步了，还是只同步了一部分」。⚠️ **必须与
     * {@link #recordsSynced}、{@link #pagesFetched} 交叉核实** —— 单看它会误判
     * （源侧总数可能把明细行也算进来，与本地落库口径不完全同源）。</p>
     */
    private Integer sourceTotal;

    /** 已拉取页数（每页 +1）。与 {@link #lastActivityAt} 一起反映"拉到哪了" */
    private Integer pagesFetched;

    private Integer recordsTotal;

    private Integer recordsSynced;

    private Integer recordsCreated;

    private Integer recordsUpdated;

    private Integer recordsSkipped;

    private Integer recordsFailed;

    /** 错误信息 */
    private String errorMessage;

    /** 详细错误日志 */
    private String errorDetail;

    /** 触发方式: manual/cron */
    private String triggerType;

    /**
     * 本次抓取的**起点**（增量 = 上次成功时间；全量 = null「不限起点」）。
     *
     * <p>用户口径（2026-10-15）：「日期间隔是多久」—— 记下窗口才能回答"这次到底覆盖了哪段"，
     * 也才能做爬虫的分片累加核实（切段分别抓、累加，与一次全量的总数对照）。</p>
     */
    private LocalDateTime syncFrom;

    /** 本次抓取的**终点**（通常 null = 抓到当下） */
    private LocalDateTime syncTo;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
