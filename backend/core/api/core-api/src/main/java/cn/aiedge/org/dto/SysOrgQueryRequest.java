package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 组织查询请求（B7-1）。
 *
 * <p>分页入参固定用 {@code pageNum/pageSize}（仓库分页参数门禁口径）。</p>
 */
@Data
@Schema(description = "组织查询请求")
public class SysOrgQueryRequest {

    @Schema(description = "组织编码（模糊）")
    private String code;

    @Schema(description = "组织名称（模糊）")
    private String name;

    @Schema(description = "组织类型")
    private String orgType;

    @Schema(description = "父组织ID")
    private Long parentId;

    @Schema(description = "状态：1 启用 / 0 停用")
    private Integer status;

    @Schema(description = "页码", example = "1")
    private Integer pageNum = 1;

    @Schema(description = "每页大小", example = "10")
    private Integer pageSize = 10;
}
