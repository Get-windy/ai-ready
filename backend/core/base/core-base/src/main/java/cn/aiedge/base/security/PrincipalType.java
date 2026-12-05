package cn.aiedge.base.security;

import cn.dev33.satoken.stp.StpUtil;

/**
 * 登录身份域标记（写入 Sa-Token 会话）。
 *
 * <p><b>为什么需要它</b>：员工与商城买家共用同一个 {@link StpUtil} 与同一个 token 命名空间，
 * 登录 ID 分别来自 {@code sys_user.id} 与 {@code shop_user.id}。仅靠 URL 前缀和权限码区分，
 * 会让「登录即可、无权限码」的员工端点对商城 token 敞开。</p>
 *
 * <p>约定：员工入口一律写 {@link #STAFF}，商城入口一律写 {@link #MALL}；
 * 历史会话没有标记时按员工处理（兼容期），但商城端从不接受无标记身份。</p>
 */
public final class PrincipalType {

    public static final String STAFF = "staff";
    public static final String MALL = "mall";
    /** 推广伙伴门户账号：独立于员工与商城买家，只允许访问 /api/partner/**。 */
    public static final String PARTNER = "partner";

    /** Sa-Token 会话键名 */
    public static final String SESSION_KEY = "principal_type";

    private PrincipalType() {
    }

    public static void markStaff() {
        mark(STAFF);
    }

    public static void markMall() {
        mark(MALL);
    }

    public static void markPartner() {
        mark(PARTNER);
    }

    private static void mark(String type) {
        if (!StpUtil.isLogin()) {
            return;
        }
        StpUtil.getSession().set(SESSION_KEY, type);
    }

    /** 当前登录身份域；未登录返回 null，历史会话可能返回 null。 */
    public static String current() {
        if (!StpUtil.isLogin()) {
            return null;
        }
        Object value = StpUtil.getSession().get(SESSION_KEY);
        return value == null ? null : value.toString();
    }
}
