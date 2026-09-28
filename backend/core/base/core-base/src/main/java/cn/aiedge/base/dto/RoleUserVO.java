package cn.aiedge.base.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 角色成员（「这个角色被分配给了哪些用户」）精简 VO。
 *
 * <p>供「岗位权限」页的「谁有这角色」区块使用（{@code GET /api/role/{id}/users}）。</p>
 *
 * <p><b>为什么不直接返回 {@code SysUser}</b>：{@code SysUser} 上带 {@code password}
 * 密码哈希、{@code extInfo} 扩展 JSON、{@code lastLoginIp} 等内部字段。虽然
 * {@code password} 已标 {@code @JsonIgnore}，但把整个实体当响应体仍会把与「角色成员」
 * 无关的内部字段一并暴露给前端；且实体字段随表结构变动时会静默改变接口契约。
 * 因此这里显式列出「列表展示真正需要」的 9 个字段。</p>
 *
 * <p><b>不含 tenantId</b>：调用方本身就是当前租户的会话，租户归属由拦截器收敛，
 * 前端不需要、也不应该拿到别租户的标识。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
public class RoleUserVO {

    /** 用户ID（sys_user.id） */
    private Long id;

    /** 登录用户名 */
    private String username;

    /** 真实姓名（sys_user.real_name，可为空） */
    private String realName;

    /** 昵称 */
    private String nickname;

    /** 手机号 */
    private String phone;

    /** 部门ID（sys_user.dept_id，可为空） */
    private Long deptId;

    /** 部门名称（LEFT JOIN sys_department 得到；部门不存在或用户未挂部门时为 null） */
    private String deptName;

    /** 状态：0=正常 1=禁用 2=锁定（sys_user.status 的实体注释口径） */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;
}
