package cn.aiedge.integration.model;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 同步数据源配置
 *
 * 租户管理员在此配置要绑定的外部系统（来肯云商等）。
 * 每个租户对每种外部系统只能有一条配置。
 */
@Data
@Accessors(chain = true)
@TableName("sync_data_source")
public class SyncDataSourceConfig {

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    /** 租户ID（多租户隔离） */
    private Long tenantId;

    /** 外部系统类型: ql361=来肯云商 */
    private String sourceType;

    /** 自定义显示名称 */
    private String displayName;

    /** 登录账号 */
    private String sourceUsername;

    /** 登录密码（加密存储） */
    private String sourcePassword;

    /**
     * 是否已配置密码 —— **只读派生字段，不落库**。
     *
     * 查询接口会把 `sourcePassword` 抹掉后再返回（绝不把明文密码发给前端），
     * 前端靠这个标志决定密码框显示占位掩码还是空；编辑时留空即表示"不修改密码"。
     */
    @TableField(exist = false)
    private Boolean hasPassword;

    /** API 基础地址 */
    private String baseUrl;

    /** 同步方式: full=全量, incremental=增量 */
    private String syncMode;

    /** 同步频率 cron 表达式 */
    private String syncCron;

    /** 心跳检测间隔（秒） */
    private Integer heartbeatInterval;

    /** 同步单据类型列表 (JSON) */
    private String billTypes;

    /**
     * 该配置使用的**字段映射方案**（默认 default）。
     *
     * default = 平台通用映射（`sync_field_mapping` 里 `source_config_id=0`、`profile='default'`
     * 那一套，全租户共用）；如需为该配置单独用另一套，在「字段映射」页里另建方案并在此指定。
     */
    private String mappingProfile;

    /**
     * 验证同步：**每类单据最多同步的条数**（0 = 不限）。
     *
     * <p>开发验证阶段用它做小样试跑：填 10 就每类只跑 10 条，先看字段/明细对不对，
     * 不必动辄全量几万条、跑很久还不好定位问题。</p>
     *
     * <p>>0 时同步引擎（`sync-engine/core/pipeline.py` 的 `verify_limit`）会
     * 只跑第一页、且 **不推进增量水位** —— 否则验证跑完之后，正式增量同步会从
     * 验证那一刻往后拉，中间的数据被静默跳过。</p>
     */
    private Integer verifyLimit;

    /** 同步方向: inbound=外部→系统, outbound=系统→外部, bidirectional=双向 */
    private String syncDirection;

    /** 状态: 0=禁用, 1=启用 */
    private Integer status;

    /** 最后同步时间 */
    private LocalDateTime lastSyncTime;

    /** 备注 */
    private String remark;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    /** 更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    /** 逻辑删除 */
    @TableLogic
    @TableField("deleted")
    private Integer deleted;
}
