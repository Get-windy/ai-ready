package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 物流等级定义（{@code biz_logistics_grade}）。
 *
 * <p>等级体系按往来单位**类型**分开（2026-09-28 用户裁定，见
 * {@code docs/往来单位与配送模块合并方案-20260928.md} §1）。
 *
 * <p>物流的侧重点是**时效达成率 / 破损率 / 平均成本 / 覆盖区域 / 响应时长**，
 * 与客户的折扣授信、供应商的交付质量都不是同一组维度，故独立建表。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_logistics_grade")
public class LogisticsGrade {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String gradeCode;

    private String gradeName;

    private Integer gradeLevel;

    /** 时效达成率（%） */
    private BigDecimal onTimeRate;

    /** 破损率（%） */
    private BigDecimal damageRate;

    /** 平均成本 */
    private BigDecimal avgCost;

    /** 覆盖区域说明 */
    private String coverageArea;

    /** 响应时长（小时） */
    private BigDecimal responseHours;

    /** 等级适用的综合评分下界 */
    private BigDecimal minScore;

    /** 等级适用的综合评分上界 */
    private BigDecimal maxScore;

    private String gradeIcon;

    private String gradeColor;

    private Integer sortOrder;

    private Integer status;

    private String description;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
