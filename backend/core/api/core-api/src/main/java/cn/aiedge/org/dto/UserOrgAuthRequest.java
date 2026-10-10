package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 用户组织授权请求（B7-1）：用户 ↔ 组织多选 + 默认组织单选。
 */
@Data
@Schema(description = "用户组织授权请求")
public class UserOrgAuthRequest {

    @Schema(description = "授权的组织ID列表（全量覆盖语义）")
    private List<Long> orgIds;

    @Schema(description = "默认组织ID（必须包含在 orgIds 内；不传则取第一个）")
    private Long defaultOrgId;
}
