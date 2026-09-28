package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 供应商等级定义（{@code biz_supplier_grade}）。
 *
 * <p>等级体系按往来单位**类型**分开（2026-09-28 用户裁定，见
 * {@code docs/往来单位与配送模块合并方案-20260928.md} §1）：主要 3 类各自独立建表，
 * 其余类型混用 {@link PartyGrade}。
 *
 * <p>为什么供应商等级不能和客户等级共用一张表：侧重点完全不同 ——
 * 客户看折扣率/授信额度/账期，供应商看**交付准时率/质量合格率/价格竞争力/合作年限**。
 * 硬塞一张表只会全靠冗余字段，查询与前端表单互相牵制。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_supplier_grade")
public class SupplierGrade {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String gradeCode;

    private String gradeName;

    private Integer gradeLevel;

    /** 准时交付率（%） */
    private BigDecimal onTimeDeliveryRate;

    /** 质量合格率（%） */
    private BigDecimal qualityPassRate;

    /** 价格竞争力评分 */
    private BigDecimal priceCompetitiveness;

    /** 合作年限 */
    private BigDecimal cooperationYears;

    /** 考核总分 */
    private BigDecimal assessmentScore;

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
