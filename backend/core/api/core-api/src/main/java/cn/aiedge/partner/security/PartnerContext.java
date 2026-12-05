package cn.aiedge.partner.security;

import cn.aiedge.common.exception.BusinessException;
import cn.dev33.satoken.stp.StpUtil;

/**
 * 伙伴登录上下文。
 *
 * <p>伙伴登录 ID 统一为 {@code partner:<partner_user.id>}：加前缀是为了避免与
 * {@code sys_user.id} 在 Sa-Token 同一 token 命名空间里撞车（同 ID 会共享会话）。</p>
 */
public final class PartnerContext {

    public static final String LOGIN_ID_PREFIX = "partner:";
    public static final String SESSION_PARTNER_ID = "partnerId";
    public static final String SESSION_PARTNER_USER_ID = "partnerUserId";
    public static final String SESSION_PARTNER_ROLE = "partnerRole";
    public static final String SESSION_PARTNER_NAME = "partnerName";
    public static final String SESSION_DISPLAY_NAME = "partnerDisplayName";

    private PartnerContext() {
    }

    public static String loginId(Long partnerUserId) {
        return LOGIN_ID_PREFIX + partnerUserId;
    }

    /** 伙伴账号 ID；员工/商城 token 返回 null。 */
    public static Long currentPartnerUserId() {
        try {
            if (!StpUtil.isLogin()) {
                return null;
            }
            String loginId = StpUtil.getLoginIdAsString();
            if (loginId == null || !loginId.startsWith(LOGIN_ID_PREFIX)) {
                return null;
            }
            return Long.parseLong(loginId.substring(LOGIN_ID_PREFIX.length()));
        } catch (Exception e) {
            return null;
        }
    }

    /** 当前伙伴 ID；非伙伴登录直接 403。 */
    public static Long requirePartnerId() {
        Object value = StpUtil.getSession().get(SESSION_PARTNER_ID);
        if (value == null) {
            throw BusinessException.forbidden("当前登录身份不是推广伙伴");
        }
        return Long.parseLong(value.toString());
    }

    public static Long requirePartnerUserId() {
        Long id = currentPartnerUserId();
        if (id == null) {
            throw BusinessException.forbidden("当前登录身份不是推广伙伴");
        }
        return id;
    }

    public static String currentRole() {
        Object value = StpUtil.getSession().get(SESSION_PARTNER_ROLE);
        return value == null ? null : value.toString();
    }
}
