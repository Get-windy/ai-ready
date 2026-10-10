package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 用户组织授权 VO（B7-1）。
 */
@Data
@Schema(description = "用户组织授权")
public class UserOrgAuthVO {

    @Schema(description = "用户ID")
    private Long userId;

    @Schema(description = "已授权的组织ID列表")
    private List<Long> orgIds;

    @Schema(description = "默认组织ID")
    private Long defaultOrgId;

    @Schema(description = "授权明细（含组织名，供只读展示）")
    private List<Item> items;

    /**
     * 单条授权明细。
     */
    @Data
    @Schema(description = "用户组织授权明细")
    public static class Item {

        @Schema(description = "组织ID")
        private Long orgId;

        @Schema(description = "组织名称")
        private String orgName;

        @Schema(description = "组织编码")
        private String orgCode;

        @Schema(description = "组织类型")
        private String orgType;

        @Schema(description = "是否默认组织")
        private Boolean isDefault;
    }
}
