package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 客户等级关系（{@code biz_party_customer_grade}）：往来单位 × {@link CustomerGrade}。
 *
 * <p>2026-09-28 由 {@code biz_party_grade_relation} **改名迁移**而来
 * （V11.542.0，3357 条数据全带过去）：关系表要能**真正外键指向各自的定义表**，
 * 才能避免「靠约定区分类型」的隐患，故客户关系单独成表；
 * 原 {@code biz_party_grade_relation} 保留为「其他类型」的混用关系表
 * （见 {@link PartyGradeRelation}）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_party_customer_grade")
public class PartyCustomerGrade {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户归属由 party_id 推导（迁移时从 biz_party.tenant_id 回填） */
    private Long tenantId;

    private Long partyId;

    private Long gradeId;

    private String gradeCode;

    private String gradeName;

    /** 累计消费额（升级判定依据） */
    private BigDecimal totalAmount;

    /** 累计订单数（升级判定依据） */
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
