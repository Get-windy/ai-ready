package cn.aiedge.base.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 角色「有效权限」总览 VO。
 *
 * <p>回答的是「这个角色最终实际拥有什么」，而不是「它自己勾了什么」——
 * 前者 = 本角色直接授权 ∪ 继承链上各祖先角色的授权（复合角色 / 角色继承展开）。</p>
 *
 * <p><b>口径与运行时严格对齐</b>（对照 {@code SysUserMapper.selectPermissionCodesByUserId}
 * 的递归 CTE）：祖先角色必须 {@code deleted = 0 且 status = 0}（sys_role 的 0 = 启用）；
 * 权限必须 {@code status = 0}（sys_permission 的 0 = 正常）；菜单必须 {@code status = 1}
 * （sys_menu 的启用值是 1，与 sys_role / sys_permission **相反**）。</p>
 *
 * <p><b>哪些维度真正会展开继承</b>：截至 2026-09-28，运行时只有**功能权限码**与**菜单**
 * 走继承展开（上面的递归 CTE），单据类型 / 数据范围规则 / 字段级权限在运行时只按**直接角色**
 * 取（{@code RoleBillTypeService#getUserMaxPermissionLevel}、
 * {@code PermissionServiceImpl#getUserCustomDataScopes}、{@code FieldPermissionCache#load}
 * 都用「用户直接角色」集合）。故后三个维度里来自继承的条目会带
 * {@code inheritedIneffective = true}，提示「配了但当前不生效」，避免把配置当成效果。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
public class RoleEffectivePermissionVO {

    /** 角色ID */
    private Long roleId;

    /** 角色名称 */
    private String roleName;

    /** 角色编码 */
    private String roleCode;

    /** 状态：0=启用 1=停用（sys_role 的 0 是启用） */
    private Integer status;

    /** 本角色自身的数据可见范围：0 全部 / 1 本部门 / 2 本部门及以下 / 3 仅本人 / 4 自定义 */
    private Integer dataScope;

    /** 本角色是否生效：停用角色的有效权限恒为空（与运行时一致） */
    private boolean effective;

    /** 继承链：自身 depth=0 在前，其后为各生效祖先（BFS 顺序，已去重、已防环） */
    private List<LineageNode> lineage = new ArrayList<>();

    /** 有效功能权限（运行时真正生效，含继承展开） */
    private List<Grant> permissions = new ArrayList<>();

    /** 可见菜单（运行时真正下发的菜单，含继承展开） */
    private List<Grant> menus = new ArrayList<>();

    /** 单据类型权限（level > 0 的条目；继承来的当前不生效） */
    private List<Grant> billTypes = new ArrayList<>();

    /** 逐对象数据范围规则（继承来的当前不生效） */
    private List<Grant> dataScopeRules = new ArrayList<>();

    /** 字段级（敏感信息保护）规则（继承来的当前不生效） */
    private List<Grant> fieldPermissions = new ArrayList<>();

    /** 继承链节点 */
    @Data
    public static class LineageNode {
        private Long roleId;
        private String roleName;
        private String roleCode;
        /** 0=本角色，1=直接父角色，2=祖父…… */
        private Integer depth;
        /** 0=启用 1=停用 */
        private Integer status;
        /** 该角色自身的数据可见范围 */
        private Integer dataScope;
    }

    /**
     * 一条「有效授权」。
     *
     * <p>同一项被多处授予时只保留**最近的一处**：本角色优先，其次深度小的祖先
     * （与「就近覆盖」的直觉一致，也便于界面回答「这条到底是谁给的」）。</p>
     */
    @Data
    public static class Grant {
        /** 授权对象ID（权限ID / 菜单ID / 规则ID）；单据类型没有可用主键，用编码代替 */
        private Long id;
        /** 编码：权限码 / 菜单编码 / 单据类型编码 / 数据范围规则类型 */
        private String code;
        /** 展示名：权限名 / 菜单名 / 单据类型中文名 / 表.字段 */
        private String name;
        /** 附加说明（停用提示、数据范围条件摘要等），没有则为 null */
        private String extra;
        /** 权限所属模块码（仅功能权限有值，界面据此分组）；其余维度为 null */
        private String moduleCode;
        /** 单据类型的权限级别：1 查看 / 2 编辑 / 3 审核；非单据类型条目为 null */
        private Integer level;
        /** 字段权限是否可见：1 可见 0 隐藏；非字段权限条目为 null */
        private Integer visible;
        /** 来源角色ID；null = 本角色直接授权 */
        private Long sourceRoleId;
        /** 来源角色名称（本角色也填名字，便于界面直接展示） */
        private String sourceRoleName;
        /** 来源角色在继承链上的深度：0=本角色 */
        private Integer depth;
        /**
         * 该条目来自继承、但**运行时并不生效**（单据类型 / 数据范围 / 字段级权限三个维度专用）。
         * 功能权限与菜单恒为 false。
         */
        private boolean inheritedIneffective;
    }
}
