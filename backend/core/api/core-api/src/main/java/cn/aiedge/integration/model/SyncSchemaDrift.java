package cn.aiedge.integration.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 源端字段漂移（{@code sync_schema_drift}，见迁移 {@code V11.758.0}）。
 *
 * <p><b>它回答的问题</b>：源系统（ql361 等）新增了字段、而我们的映射里没有对应目标字段时，
 * 这个字段在业务表里会**静默丢失** —— 同步日志全绿，页面某列永远是空/默认值。引擎在每类单据
 * 首批记录进映射前扫一次源侧字段集合，多出来的写一行到这里；本实体就是「Java 管理端把它读出来给人看」
 * 的那一半（此前只有写、没有读）。</p>
 *
 * <p>⚠️ {@code sample_value} 存的是「类型或脱敏提示」，**不是**字段值明文（源端可能是手机号/身份证），
 * 前端展示时按提示文案处理，不要当样例数据用。</p>
 *
 * <p>租户口径：{@code tenant_id} 是**会话隔离列**，查询必须显式带（见 {@code SyncSchemaDriftMapper}）。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_schema_drift")
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SyncSchemaDrift {

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    /** 租户 id（按字符串下发，避免雪花号在前端被 double 截断） */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long tenantId;

    /** 来源系统类型（如 ql361） */
    private String sourceType;

    /** 单据类型编码（如 601 = 销售出库单） */
    private String billType;

    /** 源侧新出现/变化的字段名 */
    private String fieldName;

    /** 漂移类型：added（本次唯一来源）/ removed / type_changed */
    private String changeType;

    /** 首次发现时间 */
    private LocalDateTime firstSeen;

    /** 最近一次巡检再次看到的时间（重复发现只刷这一列，不新增行） */
    private LocalDateTime lastSeen;

    /** 脱敏提示（类型名或截断示例），**不是**字段值明文 */
    private String sampleValue;

    /** 是否已人工处理：为 true 的不再计入待处理列表 */
    private Boolean resolved;

    /** 写入时间 */
    private LocalDateTime createTime;
}
