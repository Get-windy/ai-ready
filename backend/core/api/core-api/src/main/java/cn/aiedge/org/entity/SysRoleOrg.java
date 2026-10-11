package cn.aiedge.org.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 角色 ↔ 组织/法人授权（{@code sys_role_org}，B7-3）。
 *
 * <p><b>与 {@code sys_data_scope}（部门轴）并列的第二条数据轴，互不替代</b>：
 * 部门轴管「行级可见范围」，本表管「该角色能在哪些组织/法人下作业」。</p>
 *
 * <p><b>两种角色形态是同一字段的两种大小</b>：授多个法人（或全部）=「多法人角色」（页内可选），
 * 只授 1 个 =「单法人角色」（页内锁定只读）。见设计书〇.5。</p>
 *
 * <p><b>有效组织/法人集合</b> = 用户所有角色的本表并集（经 {@code sys_user_role}）
 * ∪ 用户直授（{@code sys_user_org}）。收敛成「可选法人列表」与「SQL 过滤集」两样东西。</p>
 *
 * <p><b>红线</b>：① 组织/法人过滤**永远在授权集合内收敛**（减权，不是扩权）；
 * ② {@code tenant_id} 优先级高于 {@code org_id} —— 先租户、后组织。</p>
 *
 * <p><b>租户口径</b>：本表带 {@code tenant_id} 且不在忽略清单内 ⇒ 自动按会话租户过滤，
 * 绝不跨租户授权。{@code (role_id, org_id)} 由部分唯一索引兜底（见 V11.625.0）。</p>
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("sys_role_org")
public class SysRoleOrg {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 角色 id（sys_role.id） */
    private Long roleId;

    /** 组织 id（sys_org.id）；可指向 COMPANY(法人) 或任意组织节点 */
    private Long orgId;

    /**
     * 是否可操作：1 可开单/过账 / 0 仅可见。
     * <p>一期不分离「可见」与「可操作」（设计书〇.5 按推荐收口），统一置 1；本列为预留位。</p>
     */
    private Integer canOperate;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
