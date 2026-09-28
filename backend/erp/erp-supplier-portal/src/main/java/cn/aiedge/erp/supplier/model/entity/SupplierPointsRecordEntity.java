package cn.aiedge.erp.supplier.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 往来单位积分流水（落点：{@code biz_party_points_record}）。
 *
 * <p>2026-09-28 供应商主数据并入 {@code biz_party}（方案 §3）后，本表由
 * {@code erp_supplier_points_record} 改名而来，语义列 {@code supplier_id}/{@code supplier_code}
 * 改为 {@code party_id}/{@code party_code}（指向 {@code biz_party.id}）。
 * Java 字段名保持不变以维持对外契约。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("biz_party_points_record")
public class SupplierPointsRecordEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 租户（本表原为 varchar，V11.543.0 已改 BIGINT 以匹配租户拦截器注入的 Long） */
    @TableField("tenant_id")
    private Long tenantId;

    /** 往来单位ID（biz_party.id；对应库列 party_id） */
    @TableField("party_id")
    private Long supplierId;

    /** 往来单位编码（对应库列 party_code） */
    @TableField("party_code")
    private String supplierCode;

    @TableField("rule_code")
    private String ruleCode;

    @TableField("record_type")
    private String recordType;

    @TableField("points_amount")
    private BigDecimal pointsAmount;

    @TableField("record_description")
    private String recordDescription;

    @TableField("related_business_type")
    private String relatedBusinessType;

    @TableField("related_business_id")
    private String relatedBusinessId;

    @TableField("related_business_code")
    private String relatedBusinessCode;

    @TableField("business_time")
    private LocalDateTime businessTime;

    @TableField("record_date")
    private LocalDateTime recordDate;

    @TableField("effective_time")
    private LocalDateTime effectiveTime;

    @TableField("expire_time")
    private LocalDateTime expireTime;

    @TableField("current_balance")
    private BigDecimal currentBalance;

    @TableField("before_level_code")
    private String beforeLevelCode;

    @TableField("after_level_code")
    private String afterLevelCode;

    @TableField("operator_id")
    private String operatorId;

    @TableField("operator_name")
    private String operatorName;

    @TableField("approval_status")
    private String approvalStatus;

    @TableField("approver_id")
    private String approverId;

    @TableField("approver_name")
    private String approverName;

    @TableField("approval_time")
    private LocalDateTime approvalTime;

    @TableField("approval_comment")
    private String approvalComment;

    @TableField(value = "created_time", fill = FieldFill.INSERT)
    private LocalDateTime createdTime;

    @TableField("created_by")
    private String createdBy;

    @TableField(value = "updated_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedTime;

    @TableField("updated_by")
    private String updatedBy;

    @Version
    @TableField("version")
    private Integer version;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;

    @TableField("extend_info")
    private String extendInfo;
}