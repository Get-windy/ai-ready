package cn.aiedge.erp.printing.support;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.dev33.satoken.stp.StpUtil;

/**
 * 打印模块取当前租户。
 *
 * 单独抽出来是因为这段逻辑原先在控制器里被复制了多份，而租户取错的后果是
 * 「模板明明在库里却查不到」这种很难排查的现象。全模块只走这一个入口。
 */
public final class PrintTenantSupport {

    /** 取不到登录会话时的兜底租户（与既有业务数据同租户） */
    public static final long DEFAULT_TENANT_ID = 1L;

    private PrintTenantSupport() {
    }

    public static Long currentTenantId() {
        return currentTenantId(null);
    }

    /** 当前登录用户；无登录上下文（定时任务/内部调用）返回 null */
    public static Long currentUserId() {
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }

    /** 显式传了租户就用显式的（内部调用/定时任务场景），否则取登录会话 */
    public static Long currentTenantId(Long explicit) {
        if (explicit != null) {
            return explicit;
        }
        try {
            // 与业务查询共用同一个租户口径：优先平台超管的「活动租户」（act-as），
            // 其次登录会话租户。否则超管切换租户后，业务数据按活动租户查、
            // 打印模板/打印设置却仍按会话租户取，会出现「模板明明存在却查不到」。
            Long resolved = MyBatisPlusConfig.getCurrentTenantIdValue();
            if (resolved != null) {
                return resolved;
            }
        } catch (Exception ignored) {
            // 无登录上下文（定时任务/内部调用）→ 走兜底租户
        }
        return DEFAULT_TENANT_ID;
    }
}
