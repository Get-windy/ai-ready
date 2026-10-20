package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 模板版本快照视图：templateJson 已解析为 Map，前端无需二次 JSON.parse。
 */
@Data
public class PrintTemplateVersionVO {

    private Long versionId;

    private Long templateId;

    private Long tenantId;

    private Integer versionNo;

    private Map<String, Object> templateJson;

    private String paperSize;

    private BigDecimal paperWidth;

    private BigDecimal paperHeight;

    private BigDecimal marginTop;

    private BigDecimal marginBottom;

    private BigDecimal marginLeft;

    private BigDecimal marginRight;

    private String status;

    private Long createdBy;

    private LocalDateTime createdAt;
}
