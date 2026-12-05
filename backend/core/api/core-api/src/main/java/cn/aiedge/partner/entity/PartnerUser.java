package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 伙伴门户账号。登录身份为 {@code partner:<id>}，与员工账号完全隔离。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_user")
public class PartnerUser extends PartnerBaseEntity {

    public static final String ROLE_OWNER = "OWNER";
    public static final String ROLE_FINANCE = "FINANCE";
    public static final String ROLE_SALES = "SALES";

    private Long partnerId;

    private String username;

    /** 密码哈希：绝不允许随接口下发（平台账号列表也会返回本实体）。 */
    @JsonIgnore
    private String password;

    private String displayName;

    private String phone;

    private String email;

    /** OWNER / FINANCE / SALES */
    private String roleCode;

    /** 1 启用、0 停用 */
    private Integer status;

    private LocalDateTime lastLoginTime;
}
