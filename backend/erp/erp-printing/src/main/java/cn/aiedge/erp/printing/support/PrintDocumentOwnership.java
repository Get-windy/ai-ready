package cn.aiedge.erp.printing.support;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.util.SpringContextHolder;
import cn.aiedge.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 打印取数时的单据归属校验。
 *
 * <p>规则与业务模块一致：{@code create_by} 为空的历史单据放行；本人单据放行；
 * 其余必须持有 {@code print:others} 才允许打印。判定本身复用
 * {@link DocOwnershipGuard#canPrintDoc(Long)}，不在这里另写一套。</p>
 *
 * <p><b>为什么不注入 Guard</b>：{@code GenericPrintDataProvider} 是业务模块用
 * {@code new} 出来的（见各模块的 *PrintProvidersConfig），不在 Spring 容器里，
 * 构造参数又不能改（会牵动所有业务模块）。Guard 本身无状态、判定全部走
 * {@code SecurityUtils} 静态方法，因此从容器取 bean、取不到时直接 new 一个，
 * 两者行为等价。</p>
 *
 * <p><b>取不到 createBy 时</b>：按「无归属」放行，与 Guard 的历史数据口径一致，
 * 避免存量单据突然打不出来。哪些装配器取不到归属由各自模块说明。</p>
 */
@Slf4j
public final class PrintDocumentOwnership {

    /** 无 Spring 上下文（单元测试 / 容器尚未就绪）时的兜底实例；Guard 无状态，可安全共享 */
    private static final DocOwnershipGuard FALLBACK_GUARD = new DocOwnershipGuard();

    private PrintDocumentOwnership() {
    }

    /**
     * 校验当前登录用户是否允许打印这张<b>非草稿</b>单据（兼容旧调用）。
     */
    public static void assertCanPrint(String pageCode, Object createBy) {
        assertCanPrint(pageCode, createBy, false);
    }

    /**
     * 校验当前登录用户是否允许打印这张单据。
     *
     * @param pageCode 页面编码，用于错误提示与日志
     * @param createBy 单据创建人（实体上的 {@code createBy}，允许为 null）
     * @param draft    是否草稿；草稿额外要求 {@code print:draft}
     * @throws BusinessException 403，无权打印
     */
    public static void assertCanPrint(String pageCode, Object createBy, boolean draft) {
        Long owner = parseUserId(createBy);
        DocOwnershipGuard guard = SpringContextHolder.getBeanOrNull(DocOwnershipGuard.class);
        if (guard == null) {
            guard = FALLBACK_GUARD;
        }
        if (guard.canPrintDoc(owner, draft)) {
            return;
        }
        log.warn("打印权限校验未通过：pageCode={}, createBy={}, draft={}", pageCode, owner, draft);
        throw BusinessException.forbidden("无权打印该单据（页面：" + pageCode
                + "）。打印需要 print:format:view；草稿单还需 print:draft；打印他人单据还需 print:others");
    }

    /**
     * 单据状态是否草稿（本系统单据绝大多数以 0 表示草稿）。
     *
     * <p>支持数字 0 / 字符串 "0" / "DRAFT"（忽略大小写）。无法识别时按非草稿处理，
     * 避免把正常单据误拦。装配器知道更精确的状态语义时，应直接调用带 {@code draft} 的重载。</p>
     */
    public static boolean isDraftStatus(Object status) {
        if (status == null) {
            return false;
        }
        if (status instanceof Number number) {
            return number.intValue() == 0;
        }
        String text = String.valueOf(status).trim();
        return "0".equals(text) || "DRAFT".equalsIgnoreCase(text);
    }

    /** 从摊平后的打印数据里取归属用户；没有该字段返回 null（按无归属处理） */
    public static Long createByOf(Map<String, Object> data) {
        return data == null ? null : parseUserId(data.get("createBy"));
    }

    /** 兼容 Long / Integer / 字符串等形态；无法识别时按「无归属」处理 */
    public static Long parseUserId(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException e) {
            log.warn("单据 createBy 不是可识别的用户 ID，按无归属处理：{}", text);
            return null;
        }
    }
}
