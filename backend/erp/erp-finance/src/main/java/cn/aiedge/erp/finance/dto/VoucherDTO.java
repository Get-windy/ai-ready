package cn.aiedge.erp.finance.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 记账凭证DTO
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class VoucherDTO {
    private Long id;
    private String voucherNo;
    private LocalDate voucherDate;
    private Integer fiscalYear;
    private Integer fiscalPeriod;
    private String voucherType;
    private String summary;
    private String handlerName;
    private String deptName;
    private String sourceNo;
    /** 发生组织 id（sys_org.id，B7-3）：单据头传入，未选为 null。 */
    private Long orgId;
    /** 所属法人 id（发生组织的法人，B7-3）：写路径由 orgId 解析后落库。 */
    private Long legalEntityId;
    private Integer attachments;
    private Integer printCount;
    private String prepBy;
    private LocalDateTime prepAt;
    private String auditBy;
    private LocalDateTime auditAt;
    private String postBy;
    private LocalDateTime postAt;
    private String status;
    private BigDecimal totalDebit;
    private BigDecimal totalCredit;
    private String remark;
    private List<VoucherItemDTO> items;
}
