package cn.aiedge.erp.basedata.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 成本中心档案（{@code bas_cost_center}）。
 *
 * <p>树形结构：{@code parentId} 指向同表父节点，顶层为 0；
 * 删除前须确认无子节点（见 Controller 的引用保护）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("bas_cost_center")
public class BasCostCenter {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 成本中心编码 */
    private String code;

    /** 成本中心名称 */
    private String name;

    /** 父节点 id，顶层为 0 */
    private Long parentId;

    /** 成本中心类型（如 PRODUCTION 生产 / SALES 销售 / ADMIN 管理） */
    private String centerType;

    /** 负责人姓名 */
    private String manager;

    private Integer sortOrder;

    /** 状态：1 = 启用，0 = 停用 */
    private Integer status;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;

    /** 树形列表用：子节点（非数据库列） */
    @TableField(exist = false)
    private List<BasCostCenter> children;
}
