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

    /**
     * 租户ID（多租户隔离）。
     *
     * <p>必须按**字符串**序列化：租户 id 是 61 位雪花号，走 JSON number 到前端会被
     * JS 的 double 截断（{@code 2104228493089542145} → {@code …100}）。前端「清空同步数据」
     * 要把它回传给后端按租户清库 —— 截断后的 id 匹配不到任何行，表现为
     * 「提示清空成功、实际一行没删」（同 {@link #id} 那处的口径）。</p>
     */
    @JsonSerialize(using = ToStringSerializer.class)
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

    /**
     * 当前口令能否用本机密钥解密 —— **只读派生字段，不落库**。
     *
     * <p>口令是加密存储的；后端/引擎密钥与密文不匹配时，引擎会在登录前直接失败，
     * 旧实现只写日志，页面上看起来“配置齐全但同步没反应”。这里在读接口就把
     * 解密结果告诉前端，让配置详情显示明确错误，而不是静默失败。</p>
     */
    @TableField(exist = false)
    private Boolean credentialValid;

    /** 凭据不可用的原因（给前端展示；不包含明文/密文） */
    @TableField(exist = false)
    private String credentialError;

    /** API 基础地址 */
    private String baseUrl;

    /** 同步方式: full=全量, incremental=增量 */
    private String syncMode;

    /** 同步频率 cron 表达式 */
    private String syncCron;

    /**
     * 分时段自动同步间隔（JSON 数组）：
     * [{"start":"08:00","end":"18:00","interval":30}, ...]。
     * 为空时走 syncCron；非空时由 sync-engine 按当前时段选择 interval（秒）。
     */
    private String syncWindows;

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

    /**
     * 系统切换阶段 —— 换系统的三阶段路线（2026-10-14 引入，见迁移 `V11.631.0__Add_Sync_Phase.sql`）。
     *
     * <p>租户的目的不是"一次性把数据搬过来"，而是**安全地换掉旧系统**：</p>
     * <ul>
     *   <li>{@code external_primary} 阶段一·外链为准：旧系统还在用，单据与基础资料都按源覆盖；</li>
     *   <li>{@code dual} 阶段二·双系统并行：两边都在录单。单据继续同步，但
     *       <b>库存 / 资金 / 往来余额必须以本系统为准</b> —— 并行期旧系统的这些绝对量已不准，
     *       拿它覆盖等于把并行期发生过的出入库、收付款抹掉（库存这条尤其快，Java 侧
     *       30 秒就会把镜像草稿过账）；</li>
     *   <li>{@code internal_only} 阶段三·只用本系统：停止一切同步。</li>
     * </ul>
     *
     * <p>取值域由 DB 的 CHECK 约束、引擎 {@code core/db.py} 的 PHASES、与本字段共用同一份口径。</p>
     */
    private String phase;

    /**
     * 同步方向 —— <b>恒为 {@code inbound}（外部 → 系统），平台固定，不是可配项</b>。
     *
     * <p>为什么留这一列：迁移期本系统只是外部平台的**只读消费者**，绝不写回外部平台
     * （用户 2026-09-27 裁定）。写入口径见 {@code SyncConfigServiceImpl.createConfig/updateConfig}
     * —— 两处都**忽略请求体里的值**、强制写 {@code inbound}；引擎 {@code core/db.py} 同样
     * 读出来就丢弃、写死 inbound。</p>
     *
     * <p>⚠️ 别照迁移 {@code V9.25.0} 的初始注释以为还有 {@code outbound} / {@code bidirectional}
     * 两种取值：那两种**从未有实现**，是全仓零消费的死定义（2026-10-14 核实）。前端已改成
     * 固定标签「外部→系统（只读）」，不会再诱导用户以为可以改。</p>
     */
    private String syncDirection;

    /** 状态: 0=禁用, 1=启用 */
    private Integer status;

    /**
     * 是否允许**后台定时自动同步** —— 0 否（默认）/ 1 是（2026-10-15 引入，见迁移
     * {@code V11.634.0__Add_Sync_Auto_Enabled.sql}）。
     *
     * <p>与 {@link #status} 是**两件事**，不可混用：</p>
     * <ul>
     *   <li>{@code status} = 这条配置是否可用；停用后<b>手动同步也不给跑</b>；</li>
     *   <li>{@code autoSyncEnabled} = 是否允许<b>无人触发的定时运行</b>。前端「立即同步」按钮
     *       不受它限制（租户点一次跑一次）；只有它为 1，同步引擎的调度器才会注册 cron 作业。</li>
     * </ul>
     *
     * <p><b>默认 0 是刻意的</b>（用户口径：不能自动运行租户不知情的同步）：引擎侧
     * {@code core/db.get_auto_sync_configs()} 只取本列为 1 的配置，所以"只配了 cron 但没显式开启"
     * 不会自动跑；租户显式停止后也不会自己重启（{@code toggleStatus(id, false)} 会把它清零）。</p>
     */
    private Integer autoSyncEnabled;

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
