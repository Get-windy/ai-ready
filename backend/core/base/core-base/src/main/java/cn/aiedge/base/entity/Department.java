package cn.aiedge.base.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 部门实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sys_department")
public class Department extends BaseEntity {

    /**
     * 部门编码
     */
    private String deptCode;

    /**
     * 部门名称
     */
    private String deptName;

    /**
     * 父部门ID
     */
    private Long parentId;

    /**
     * 祖级路径（如：0,1,2）
     */
    private String ancestors;

    /**
     * 是否「租户默认组织架构模板」：1 = 新租户开通时复制给该租户；0 = 平台自用（不复制）。
     *
     * <p>模板与平台自用的组织**同在系统租户**（{@code tenant_id = 1}），靠本标记区分 ——
     * 与 {@code SysRole.isSystem} 同构（角色那边还多一个 {@code scope} 维度可区分平台/租户）。</p>
     */
    private Integer isTemplate;

    /**
     * 部门负责人ID
     */
    private Long leaderId;

    /**
     * 部门负责人姓名
     */
    private String leaderName;

    /**
     * 联系电话
     */
    private String phone;

    /**
     * 邮箱
     */
    private String email;

    /**
     * 排序号
     */
    private Integer sort;

    /**
     * 状态 0-禁用 1-启用
     */
    private Integer status;

    /**
     * 备注
     */
    private String remark;
}
