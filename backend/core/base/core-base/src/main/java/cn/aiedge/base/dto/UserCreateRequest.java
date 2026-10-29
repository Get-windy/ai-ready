package cn.aiedge.base.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 创建用户请求
 */
@Data
public class UserCreateRequest {
    private Long tenantId;

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 50, message = "用户名长度3-50字符")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 100, message = "密码长度6-100字符")
    private String password;

    private String nickname;
    private String email;
    private String phone;
    private String avatar;
    private Integer gender;
    private Integer userType;

    /** 是否 AI 操作员账号；开启后登录可获取能力清单 */
    private Boolean aiEnabled;

    /**
     * 状态（1-启用，0-停用/禁用；不传 = 启用）。
     *
     * <p>本字段此前缺失，导致前端表单的「状态」单选项在入口就被吞掉：
     * 无论选什么都不落库，服务层再无条件写 0（旧约定「0=正常」），
     * 新建账号因此都登不进去。见 {@code SysUser#status} 与 {@code SysUserServiceImpl#createUser}。</p>
     */
    private Integer status;

    private Long deptId;
    private Long postId;
}
