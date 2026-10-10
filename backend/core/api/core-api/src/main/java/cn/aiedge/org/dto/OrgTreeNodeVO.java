package cn.aiedge.org.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 「组织 + 部门」合并树节点（B7-1，A 案）。
 *
 * <p><b>合并树是怎么表达的</b>：{@code sys_org}（组织/法人，业务账务归属）与
 * {@code sys_department}（部门，数据可见范围）是**两条不同的轴**，两表各有自己的
 * {@code parentId}，且 A 案明令「{@code sys_department} 保持不动」——因此两表之间
 * **没有、也不新增外键**。合并树的做法是：一个**虚拟根**（{@code nodeType = ROOT}），
 * 其下同时挂两棵子树——组织的根节点与部门的根节点，各自沿用本表的父子关系。</p>
 *
 * <p>{@code key} 用类型前缀（如 {@code org-12} / {@code dept-34}）区分两表同号 id，
 * 前端用同一棵树渲染，右栏按 {@code nodeType} 分派到组织或部门的编辑逻辑。</p>
 */
@Data
@Schema(description = "组织+部门合并树节点")
public class OrgTreeNodeVO {

    @Schema(description = "树节点唯一键（org-<id> / dept-<id> / root）")
    private String key;

    @Schema(description = "原始 id（虚拟根为 0）")
    private Long id;

    @Schema(description = "节点类型：ROOT 虚拟根 / ORG 组织 / DEPT 部门")
    private String nodeType;

    @Schema(description = "名称")
    private String name;

    @Schema(description = "编码")
    private String code;

    @Schema(description = "组织类型（仅 ORG 节点）")
    private String orgType;

    @Schema(description = "组织类型中文名（仅 ORG 节点）")
    private String orgTypeLabel;

    @Schema(description = "是否法人（仅 ORG 节点）")
    private Boolean isLegalEntity;

    @Schema(description = "所属法人ID（仅 ORG 节点）")
    private Long legalEntityId;

    @Schema(description = "所属法人名称（仅 ORG 节点，只读展示）")
    private String legalEntityName;

    @Schema(description = "状态：ORG 1 启用/0 停用；DEPT 0 启用/1 停用（沿用各自表口径）")
    private Integer status;

    @Schema(description = "排序号")
    private Integer sortNo;

    @Schema(description = "父节点 key（虚拟根为 null）")
    private String parentKey;

    @Schema(description = "子节点")
    private List<OrgTreeNodeVO> children;
}
