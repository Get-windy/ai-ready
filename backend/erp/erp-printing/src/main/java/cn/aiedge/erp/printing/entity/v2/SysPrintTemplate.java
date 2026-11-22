package cn.aiedge.erp.printing.entity.v2;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = false)
@TableName("sys_print_template")
public class SysPrintTemplate {

    @TableId(type = IdType.AUTO)
    private Long templateId;

    private Long tenantId;

    private String pageCode;

    /**
     * 打印场景：DOC=单据整页，其余为标签场景（见 {@code PrintTemplateScene}）。
     */
    private String scene;

    /**
     * 渲染模式：PAGE=整页单据，LABEL=标签画布。
     */
    private String templateMode;

    private String templateName;

    /** PG 列是 jsonb；必须用类型处理器显式按 jsonb 发送，否则 BaseMapper 的 insert/updateById 会报 varchar→jsonb */
    @TableField(value = "template_json", typeHandler = cn.aiedge.erp.printing.support.JsonbStringTypeHandler.class)
    private String templateJson;

    private String paperSize;

    private BigDecimal paperWidth;

    private BigDecimal paperHeight;

    private BigDecimal marginTop;

    private BigDecimal marginBottom;

    private BigDecimal marginLeft;

    private BigDecimal marginRight;

    private String status;

    private Boolean isDefault;

    private Integer version;

    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    private Long updatedBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
