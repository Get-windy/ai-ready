package cn.aiedge.erp.monitor.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 业务指标实体
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Accessors(chain = true)
@TableName("erp_business_metric")
public class BusinessMetric {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 指标编码 */
    private String metricCode;

    /** 指标名称 */
    private String metricName;

    /** 指标类型：order-订单, inventory-库存, user-用户, sales-销售, purchase-采购, finance-财务, system-系统 */
    private String metricType;

    /** 指标值 */
    private BigDecimal metricValue;

    /** 指标单位 */
    private String unit;

    /** 统计周期：realtime-实时, 1m-1分钟, 5m-5分钟, 15m-15分钟, 1h-1小时, 4h-4小时, 1d-1天, 1w-1周, 1M-1月 */
    private String period;

    /** 统计时间 */
    private LocalDateTime statTime;

    /** 维度1类型 */
    private String dimension1Type;

    /** 维度1值 */
    private String dimension1Value;

    /** 维度2类型 */
    private String dimension2Type;

    /** 维度2值 */
    private String dimension2Value;

    /** 维度3类型 */
    private String dimension3Type;

    /** 维度3值 */
    private String dimension3Value;

    /**
     * 口径来源（表/公式标识），口径可追溯用。
     * 2026-10-02：随 target_value/completion_rate/chain_ratio/year_ratio 四死列的删除而新增，
     * 与 V11.593.0 迁移对齐；写入方见 {@code MetricCollectorServiceImpl#createMetric}。
     */
    private String source;

    /** 口径版本号，口径变更时递增，用于识别旧口径行 */
    private String calcVersion;

    /** 重算批次标识，便于按批回滚/比对 */
    private String calcBatch;

    /** 状态：normal-正常, warning-警告, critical-严重, unknown-未知 */
    private String status;

    /** 备注 */
    private String remark;

    /** 是否删除 */
    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;
}
