package cn.aiedge.erp.party.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 供应商等级关系（{@code biz_party_supplier_grade}）：往来单位 × {@link SupplierGrade}。
 *
 * <p>形状与 {@link PartyCustomerGrade} / {@link PartyLogisticsGrade} 一致，
 * 只是指向各自的定义表（2026-09-28 等级体系重构）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("biz_party_supplier_grade")
public class PartySupplierGrade {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long partyId;

    private Long gradeId;

    private String gradeCode;

    private String gradeName;

    /** 累计采购额（升级判定依据） */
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
