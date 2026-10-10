package cn.aiedge.org.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 用户 ↔ 组织授权（{@code sys_user_org}，B7-1）。
 *
 * <p>多对多 + 每用户至多一个默认组织。决定「该用户能看 / 能选哪些组织」，
 * 是 B7-2 组织过滤与 B7-3 报表授权的数据基础（本批只做授权本身，不做过滤插件）。</p>
 *
 * <p><b>租户口径</b>：本表带 {@code tenant_id} 且不在忽略清单内 ⇒ 自动按会话租户过滤，
 * 绝不跨租户授权。同租户内 {@code (user_id, org_id)} 与 {@code (is_default=1)} 由
 * 部分唯一索引兜底（见 V11.621.0）。</p>
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("sys_user_org")
public class SysUserOrg {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 用户 id（sys_user.id） */
    private Long userId;

    /** 组织 id（sys_org.id） */
    private Long orgId;

    /** 是否默认组织：1 是（每用户至多一个）/ 0 否 */
    private Integer isDefault;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
