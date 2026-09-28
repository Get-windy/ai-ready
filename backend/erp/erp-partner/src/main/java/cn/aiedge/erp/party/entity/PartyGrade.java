package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 其他往来单位等级定义（{@code biz_party_grade}，**混用一张表**）。
 *
 * <p>等级体系「b + a 组合」（2026-09-28 用户裁定，见
 * {@code docs/往来单位与配送模块合并方案-20260928.md} §1）：主要 3 类
 * （客户 / 供应商 / 物流）各自独立建表，**其余类型混用本表**，
 * 靠 {@code grade_scope} 区分（值域同 {@code biz_party.roles}）。
 *
 * <p>为什么混用表只放共性字段：往来单位类型太多，为每类都建一套表不现实；
 * 但差异维度又无法预知 ⇒ 共性字段（编码/名称/级别/排序/描述）做成列，
 * 差异字段走 {@link #extInfo}（JSON），确有必要再升格为独立列。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_party_grade")
public class PartyGrade {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 等级所属往来单位类型（值域同 party.roles：OTHER 及未来新增类型） */
    private String gradeScope;

    private String gradeCode;

    private String gradeName;

    private Integer gradeLevel;

    /** 差异字段的 JSON 兜底（共性字段已升格为列） */
    private String extInfo;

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
