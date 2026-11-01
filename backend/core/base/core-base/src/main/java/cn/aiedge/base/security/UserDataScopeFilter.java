package cn.aiedge.base.security;

import cn.aiedge.base.service.UserDataScopeService;
import cn.aiedge.base.utils.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 操作员「对象级数据权限」的统一读取入口（全部操作员 → 数据权限）。
 *
 * <p><b>语义</b>（与 `sys_user_data_scope` 的既有配置口径一致）：</p>
 * <ul>
 *   <li>该操作员在这个维度<b>没有任何配置</b> ⇒ 返回 {@code null}，调用方**不限制**；</li>
 *   <li>配置了对象清单 ⇒ 返回被授权的对象 id，调用方据此过滤「可见 / 可选」。</li>
 * </ul>
 *
 * <p>「未配置 = 不限制」是刻意保留的过渡口径：全量上线数据权限前，绝大多数操作员
 * 都没有配置，若按「未配置 = 什么都看不到」处理会把所有老账号打成空列表。</p>
 *
 * <p><b>为什么放在 core-base</b>：它与 {@link ModuleEntitlementResolver} 同层 ——
 * 菜单/接口/业务查询都要复用同一份判定，不能各模块自己读表。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserDataScopeFilter {

    private final UserDataScopeService userDataScopeService;

    /**
     * 当前登录用户在指定维度被授权的对象 id。
     *
     * @param scopeKey 维度（warehouse / transfer / department / partner / product / fund / customer_level）
     * @return 授权 id 集合；{@code null} 表示该用户在此维度未配置 ⇒ 不限制
     */
    public Set<String> allowedIds(String scopeKey) {
        Long userId = SecurityUtils.getCurrentUserId();
        if (userId == null || scopeKey == null) {
            return null;
        }
        try {
            List<String> ids = userDataScopeService.getUserScopes(userId).get(scopeKey);
            if (ids == null || ids.isEmpty()) {
                return null;
            }
            return Set.copyOf(ids);
        } catch (Exception e) {
            // 读配置失败不能把业务列表打成空（数据权限不是隔离的最后一道防线），按未配置放行并记错
            log.error("读取操作员数据权限失败，本维度按「未配置」放行: userId={}, scopeKey={}", userId, scopeKey, e);
            return null;
        }
    }

    /** 当前用户是否被允许访问该维度的某个对象（未配置 ⇒ 放行）。 */
    public boolean isAllowed(String scopeKey, Long targetId) {
        Set<String> allowed = allowedIds(scopeKey);
        return allowed == null || (targetId != null && allowed.contains(String.valueOf(targetId)));
    }
}
