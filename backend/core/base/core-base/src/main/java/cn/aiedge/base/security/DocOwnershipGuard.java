package cn.aiedge.base.security;

import cn.aiedge.base.utils.SecurityUtils;
import org.springframework.stereotype.Component;

/**
 * 单据归属类权限的统一判定（「能不能看/改/打印别人的单据」）。
 *
 * <p><b>默认口径</b>：登录用户只能查看、修改、打印<b>自己经手</b>的单据
 * （业务表的 {@code create_by} = 当前用户）。下面四个权限码用于放开到他人单据：</p>
 * <ul>
 *   <li>{@code doc:draft:view-others} —— 查看他人草稿；</li>
 *   <li>{@code doc:draft:edit-others} —— 修改/删除他人草稿；</li>
 *   <li>{@code doc:view-others} —— 查看他人已提交/已审核单据；</li>
 *   <li>{@code print:format:view} —— 基础打印权（打印自己的单据也需要）；</li>
 *   <li>{@code print:draft} —— 打印草稿单；</li>
 *   <li>{@code print:others} —— 打印他人单据；</li>
 *   <li>{@code doc:export} —— 基础导出权（导出自己的单据也需要）；</li>
 *   <li>{@code doc:export-others} —— 导出他人单据。</li>
 * </ul>
 *
 * <p><b>安全回退</b>：{@code createBy == null} 的历史单据按「无归属」放行。
 * 权限上线前的老数据没有可靠归属，若一律拒绝会让存量单据全部不可见/不可打印；
 * 这是有意的 fail-open，真正的隔离仍由租户拦截器与功能权限承担。</p>
 *
 * <p><b>列表过滤</b>不在本类拼 SQL（列名来自各模块，集中拼串容易出注入与漂移）；
 * 各 Service 用 {@link #canViewOthers()} / {@link #canViewOthersDraft()} 自行构建
 * {@code (create_by 为空 or 本人) or (草稿且有草稿查看权) or (非草稿且有查看权)} 条件。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Component
public class DocOwnershipGuard {

    public static final String DRAFT_VIEW_OTHERS = "doc:draft:view-others";
    public static final String DRAFT_EDIT_OTHERS = "doc:draft:edit-others";
    public static final String VIEW_OTHERS = "doc:view-others";
    public static final String PRINT_OTHERS = "print:others";
    public static final String EXPORT_OTHERS = "doc:export-others";
    /** 基础导出权：导出**自己的**单据也需要它。 */
    public static final String EXPORT_BASIC = "doc:export";
    /** 基础打印权限：打印**自己的**单据也需要它（与渲染接口的注解同一口径）。 */
    public static final String PRINT_BASIC = "print:format:view";
    /** 草稿单打印：打印草稿额外需要它（已有权限码，此前无消费方）。 */
    public static final String PRINT_DRAFT = "print:draft";

    /** 当前用户是否可查看他人（任意状态）单据。 */
    public boolean canViewOthers() {
        return SecurityUtils.hasPermission(VIEW_OTHERS);
    }

    /** 当前用户是否可查看他人草稿。 */
    public boolean canViewOthersDraft() {
        return SecurityUtils.hasPermission(DRAFT_VIEW_OTHERS);
    }

    /** 当前用户是否可修改/删除他人草稿。 */
    public boolean canEditOthersDraft() {
        return SecurityUtils.hasPermission(DRAFT_EDIT_OTHERS);
    }

    /** 当前用户是否可打印他人单据。 */
    public boolean canPrintOthers() {
        return SecurityUtils.hasPermission(PRINT_OTHERS);
    }

    /** 当前用户是否具备基础导出权（导出自己的单据）。 */
    public boolean canExportBasic() {
        return SecurityUtils.hasPermission(EXPORT_BASIC);
    }

    /** 当前用户是否可导出他人单据（必须同时具备基础导出权）。 */
    public boolean canExportOthers() {
        return canExportBasic() && SecurityUtils.hasPermission(EXPORT_OTHERS);
    }

    /**
     * 是否允许查看某张单据。
     *
     * @param createBy 单据创建人（允许为 null = 历史无归属数据）
     * @param draft    是否草稿状态
     */
    public boolean canViewDoc(Long createBy, boolean draft) {
        if (createBy == null) {
            return true;
        }
        Long me = SecurityUtils.getCurrentUserId();
        if (me != null && me.equals(createBy)) {
            return true;
        }
        return draft ? canViewOthersDraft() : canViewOthers();
    }

    /**
     * 是否允许修改/删除某张<b>草稿</b>。
     * 非草稿的修改不在本方法职责内（由功能权限 + 状态机负责）。
     */
    public boolean canEditDraft(Long createBy) {
        if (createBy == null) {
            return true;
        }
        Long me = SecurityUtils.getCurrentUserId();
        if (me != null && me.equals(createBy)) {
            return true;
        }
        return canEditOthersDraft();
    }

    /** 是否允许打印某张非草稿单据。 */
    public boolean canPrintDoc(Long createBy) {
        return canPrintDoc(createBy, false);
    }

    /**
     * 是否允许打印某张单据。
     *
     * <p>「自己的单据」不再无条件放行：基础打印权限 {@code print:format:view} 是前提；
     * 草稿单额外需要 {@code print:draft}；他人单据再额外需要 {@code print:others}。</p>
     *
     * @param createBy 单据创建人（null = 历史无归属，归属维度放行）
     * @param draft    是否草稿
     */
    public boolean canPrintDoc(Long createBy, boolean draft) {
        if (!SecurityUtils.hasPermission(PRINT_BASIC)) {
            return false;
        }
        if (draft && !SecurityUtils.hasPermission(PRINT_DRAFT)) {
            return false;
        }
        if (createBy == null) {
            return true;
        }
        Long me = SecurityUtils.getCurrentUserId();
        if (me != null && me.equals(createBy)) {
            return true;
        }
        return canPrintOthers();
    }

    /**
     * 是否允许导出某张单据。
     *
     * <p>「自己的单据」同样需要基础导出权 {@code doc:export}；
     * 他人单据再额外需要 {@code doc:export-others}。</p>
     */
    public boolean canExportDoc(Long createBy) {
        if (!canExportBasic()) {
            return false;
        }
        if (createBy == null) {
            return true;
        }
        Long me = SecurityUtils.getCurrentUserId();
        if (me != null && me.equals(createBy)) {
            return true;
        }
        return SecurityUtils.hasPermission(EXPORT_OTHERS);
    }
}
