package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * **其他类型**往来单位的等级关系（{@code biz_party_grade_relation}，混用表）。
 *
 * <p>2026-09-28 等级体系重构（见 {@code docs/往来单位与配送模块合并方案-20260928.md} §1）：
 * 客户/供应商/物流三类关系各有独立关系表（{@link PartyCustomerGrade} /
 * {@link PartySupplierGrade} / {@link PartyLogisticsGrade}），本表**保留**给
 * 「其他」及未来新增类型混用，靠 {@link #partyRole} 区分
 * （值域同 {@code party.roles}）。
 *
 * <p>原先承载的 3357 条**客户**等级关系已在 V11.542.0 全量迁入
 * {@code biz_party_customer_grade}；消费客户等级请用
 * {@code PartyCustomerGradeService}，不要再查本表（查不到）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_party_grade_relation")
public class PartyGradeRelation {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户归属由 party_id 推导（V11.542.0 补列，与其余三张关系表同口径） */
    private Long tenantId;

    private Long partyId;

    /**
     * 往来单位角色（值域同 {@code party.roles}）：本表为混用表，靠它区分类型。
     * 客户/供应商/物流各自独立关系表，不应写入本表 —— 只有 OTHER 及未来新增类型走这里。
     */
    private String partyRole;

    private Long gradeId;

    private String gradeCode;

    private String gradeName;

    private BigDecimal totalAmount;

    private Integer totalOrders;

    private LocalDateTime obtainTime;

    private LocalDateTime expireTime;

    private Boolean permanent;

    private Long previousGradeId;

    private LocalDateTime upgradeTime;

    private LocalDateTime downgradeTime;

    private String downgradeReason;

    private Boolean manualAdjust;

    private Long adjustBy;

    private String adjustReason;

    private Integer status;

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
