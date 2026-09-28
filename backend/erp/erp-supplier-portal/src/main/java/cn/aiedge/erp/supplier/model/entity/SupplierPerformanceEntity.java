package cn.aiedge.erp.supplier.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 供应商绩效（落点：{@code biz_party_performance}）。
 *
 * <p>2026-09-28 供应商主数据并入 {@code biz_party}（方案 §3）后，本表由
 * {@code erp_supplier_performance} 改名而来，语义列 {@code supplier_id}/{@code supplier_code}
 * 改为 {@code party_id}/{@code party_code}（指向 {@code biz_party.id}）。
 *
 * <p>Java 字段名保持 {@code supplierId}/{@code supplierCode} 不变 —— 它们同时是
 * {@code SupplierPerformanceDTO} 的对外字段名，改字段名会破坏前端契约（断链红线）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("biz_party_performance")
public class SupplierPerformanceEntity {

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

    @TableField("evaluation_period")
    private String evaluationPeriod;

    @TableField("evaluation_type")
    private Integer evaluationType;

    @TableField("evaluation_date")
    private LocalDateTime evaluationDate;

    @TableField("evaluator_id")
    private String evaluatorId;

    @TableField("evaluator_name")
    private String evaluatorName;

    @TableField("quality_score")
    private Double qualityScore;

    @TableField("delivery_score")
    private Double deliveryScore;

    @TableField("price_score")
    private Double priceScore;

    @TableField("service_score")
    private Double serviceScore;

    @TableField("technology_score")
    private Double technologyScore;

    @TableField("response_score")
    private Double responseScore;

    @TableField("compliance_score")
    private Double complianceScore;

    @TableField("comprehensive_score")
    private Double comprehensiveScore;

    @TableField("performance_level")
    private String performanceLevel;

    @TableField("level_change")
    private Integer levelChange;

    @TableField("quality_deductions")
    private String qualityDeductions;

    @TableField("delivery_deductions")
    private String deliveryDeductions;

    @TableField("service_deductions")
    private String serviceDeductions;

    @TableField("strengths")
    private String strengths;

    @TableField("improvement_suggestions")
    private String improvementSuggestions;

    @TableField("evaluation_conclusion")
    private String evaluationConclusion;

    @TableField("attachment_info")
    private String attachmentInfo;

    @TableField("status")
    private Integer status;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField("create_by")
    private String createBy;

    @TableField(value = "update_time", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField("update_by")
    private String updateBy;

    @Version
    @TableField("version")
    private Integer version;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;

    @TableField("extend_info")
    private String extendInfo;
}