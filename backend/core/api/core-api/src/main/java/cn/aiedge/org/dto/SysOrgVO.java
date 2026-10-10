package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 组织信息 VO（B7-1）。
 */
@Data
@Schema(description = "组织信息")
public class SysOrgVO {

    @Schema(description = "组织ID")
    private Long id;

    @Schema(description = "租户ID")
    private Long tenantId;

    @Schema(description = "组织编码")
    private String code;

    @Schema(description = "组织名称")
    private String name;

    @Schema(description = "父组织ID（顶层为 0）")
    private Long parentId;

    @Schema(description = "父组织名称")
    private String parentName;

    @Schema(description = "组织类型：COMPANY/BRANCH/STORE/WAREHOUSE/DEPT")
    private String orgType;

    @Schema(description = "组织类型中文名")
    private String orgTypeLabel;

    @Schema(description = "祖级路径")
    private String levelPath;

    @Schema(description = "层级（0 起）")
    private Integer level;

    @Schema(description = "是否法人：true 是（仅 COMPANY）")
    private Boolean isLegalEntity;

    @Schema(description = "所属法人的组织ID")
    private Long legalEntityId;

    @Schema(description = "所属法人名称（只读展示，不靠前端拼接）")
    private String legalEntityName;

    @Schema(description = "法人代表")
    private String legalPerson;

    @Schema(description = "统一社会信用代码")
    private String taxNo;

    @Schema(description = "注册地址")
    private String regAddress;

    @Schema(description = "开票抬头")
    private String invoiceTitle;

    @Schema(description = "开户行")
    private String bankName;

    @Schema(description = "银行账号")
    private String bankAccount;

    @Schema(description = "状态：1 启用 / 0 停用")
    private Integer status;

    @Schema(description = "排序号")
    private Integer sortNo;

    @Schema(description = "备注")
    private String remark;

    @Schema(description = "子组织（树形读取用）")
    private List<SysOrgVO> children;

    @Schema(description = "创建时间")
    private LocalDateTime createTime;

    @Schema(description = "更新时间")
    private LocalDateTime updateTime;
}
