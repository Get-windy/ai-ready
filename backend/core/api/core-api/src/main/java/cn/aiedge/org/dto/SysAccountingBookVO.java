package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 账套 VO（B7-3）。既作返回，也作新增 / 编辑的入参（字段与 {@code SysAccountingBook} 对齐）。
 */
@Data
@Schema(description = "账套")
public class SysAccountingBookVO {

    @Schema(description = "账套ID")
    private Long id;

    @Schema(description = "租户ID")
    private Long tenantId;

    @Schema(description = "所属法人组织ID（必须是 COMPANY 且 is_legal_entity=1）")
    private Long orgId;

    @Schema(description = "所属法人名称（只读展示，不靠前端拼接）")
    private String orgName;

    @Schema(description = "账套编码（同租户内唯一）")
    private String code;

    @Schema(description = "账套名称")
    private String name;

    @Schema(description = "会计年度起始（MM-DD，如 01-01）")
    private String fiscalYearStart;

    @Schema(description = "记账本位币（bas_currency.code）")
    private String currency;

    @Schema(description = "科目表标识")
    private String chartOfAccounts;

    @Schema(description = "状态：1 启用 / 0 停用")
    private Integer status;

    @Schema(description = "备注")
    private String remark;

    @Schema(description = "创建时间")
    private LocalDateTime createTime;

    @Schema(description = "更新时间")
    private LocalDateTime updateTime;
}
