package cn.aiedge.base.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 用户实体
 * 支持多租户架构
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Accessors(chain = true)
@TableName("sys_user")
public class SysUser {

    /**
     * 用户ID（主键）
     */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /**
     * 租户ID（多租户支持）
     */
    private Long tenantId;

    /**
     * 用户名（唯一）
     */
    private String username;

    /**
     * 密码（加密存储）
     *
     * <p>⚠️ 必须 `@JsonIgnore`：`GET /api/user/page` 等端点直接返回本实体，
     * 不加注解会把密码哈希随响应体外泄（HR「全部操作员」等页面同样受影响）。
     * 若某个端点确实需要写密码，请走专用 DTO，而不是放开本字段的序列化。</p>
     */
    @JsonIgnore
    private String password;

    /**
     * 昵称
     */
    private String nickname;

    /**
     * 真实姓名
     */
    private String realName;

    /**
     * 邮箱
     */
    private String email;

    /**
     * 手机号
     */
    private String phone;

    /**
     * 头像URL
     */
    private String avatar;

    /**
     * 性别（0-未知 1-男 2-女）
     */
    private Integer gender;

    /**
     * 用户类型（0-系统用户 1-企业用户 2-代理用户）
     */
    private Integer userType;

    /**
     * 是否 AI 操作员账号。
     *
     * <p>开启后，AI 登录接口会返回能力清单（manifest）与调用指南入口；
     * 权限、租户、数据范围仍与普通用户完全一致，不产生任何额外特权。</p>
     */
    private Boolean aiEnabled;

    /**
     * 是否超级管理员（**历史字段，已非权威**）。
     *
     * <p>2026-09-28 用户裁定：超管身份**只认角色，不认标记**。平台超管的权威判定是
     * 「是否持有 {@code SuperAdminConfig} 配置的角色码（默认 {@code SUPER_ADMIN}）」，
     * 见 {@code UnifiedPermissionCacheService#getPermissions}；本字段仅作历史数据与展示，
     * 不再参与鉴权与保护校验。</p>
     */
    private Boolean isSuperAdmin;

    /**
     * 是否租户管理员（**历史字段，已非权威**）。
     *
     * <p>2026-09-28 用户裁定：租户超管的权威判定是「是否持有 {@code TenantAdminConfig}
     * 配置的角色码（默认 {@code TENANT_ADMIN}）」，见
     * {@code UnifiedPermissionCacheService#resolveTenantAdminPermissions}。
     * 此前以本字段判定会导致「在角色页摘掉 TENANT_ADMIN 并不降权」——
     * 管理员以为收权了，其实没有。本字段保留仅为历史数据与展示。</p>
     */
    private Boolean isTenantAdmin;

    /**
     * 状态（**1-启用/正常，0-停用/禁用**）。
     *
     * <p>⚠️ 2026-09-28 修正：此前注释写的是「0-正常 1-禁用 2-锁定」，方向与实现和数据都相反，
     * 前端「用户管理」页曾照着它写判定（本次一并修正）。现在的权威口径是
     * **status == 1 才是唯一能登录的值**，依据三者一致：</p>
     * <ul>
     *   <li>登录门 {@code SysUserServiceImpl#verifyCredentials} / {@code #findByPhoneForLogin}：
     *       {@code status != 1} 一律 403「用户已禁用或锁定」；</li>
     *   <li>{@code AGENTS.md} §状态字段规范：status=1 表示启用/正常；</li>
     *   <li>库内数据：admin 等可登录账号均为 status=1，租户注册流程把「待审批」的用户显式置 0、
     *       审批通过再置 1（见 {@code TenantRegistrationService}）。</li>
     * </ul>
     *
     * <p>⚠️ **本表与 {@code sys_role.status} 语义相反，不要「统一」**：{@code sys_role} 是
     * **0 = 启用**（见 {@code SysUserMapper.xml#selectRoleCodesByUserId} 的 {@code r.status = 0}，
     * 2026-09-19 为该方向专门加固过），{@code sys_permission} 同为 0=正常，{@code sys_menu} 则是 1=启用。
     * 逐表取值是本库既成事实，改动前先看对应 SQL。</p>
     */
    private Integer status;

    /**
     * 部门ID
     */
    private Long deptId;

    /**
     * 岗位ID
     */
    private Long postId;

    /**
     * 最后登录时间
     */
    private LocalDateTime lastLoginTime;

    /**
     * 最后登录IP
     */
    private String lastLoginIp;

    /**
     * 数据权限范围（ALL-全数据 DEPT-本部门 DEPT_CHILD-本部门及子部门 SELF-仅本人）
     * 若为空则继承角色 dataScope
     */
    private String dataScope;

    /**
     * 登录次数
     */
    private Integer loginCount;

    /**
     * 密码最后更新时间（用于密码过期校验）
     */
    private LocalDateTime passwordUpdateTime;

    /**
     * 扩展信息（JSON）
     */
    @TableField(typeHandler = com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler.class)
    private String extInfo;

    /**
     * 是否删除（0-未删除 1-已删除）
     */
    @TableLogic
    private Integer deleted;

    /**
     * 创建时间
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 创建人ID
     */
    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    /**
     * 更新人ID
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;
}