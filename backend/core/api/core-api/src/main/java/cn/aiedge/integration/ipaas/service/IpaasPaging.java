package cn.aiedge.integration.ipaas.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * iPaaS 控制台的分页口径（**全站统一 {@code pageNum/pageSize}**）。
 *
 * <p>为什么要「归一化」而不是直接透传：</p>
 * <ul>
 *   <li>前端历史上混用过 {@code current/size} 与 {@code pageNum/pageSize}（见
 *       {@code frontend/apps/pc-admin/docs/backend-requirements.md} 的 B-01），
 *       本模块只认后一种，但**接住**前一种，避免「传了 current 却永远第 1 页」；</li>
 *   <li>{@code pageNum=0} / 负数 / {@code pageSize=100000} 这类值必须收敛：
 *       MP 分页插件 {@code maxLimit=500} 会**静默**裁剪，前端会以为「数据就这么多」。
 *       这里先夹到合法区间，至少保证 {@code size} 与返回条数一致、可解释。</li>
 * </ul>
 *
 * <p>纯静态工具，无外部依赖 ⇒ 单测不需要 Spring / DB。</p>
 */
public final class IpaasPaging {

    /** 一页上限：与 MyBatis-Plus 分页插件的 maxLimit 保持一致，超出的在此收敛而不是被静默裁剪 */
    public static final long MAX_PAGE_SIZE = 500L;

    /** 默认一页：看板类列表的常见值 */
    public static final long DEFAULT_PAGE_SIZE = 20L;

    private IpaasPaging() {
    }

    /** 页码归一：{@code null}/0/负数一律算第 1 页。 */
    public static long normalizePageNum(Integer pageNum) {
        return pageNum == null || pageNum < 1 ? 1L : pageNum;
    }

    /** 每页条数归一：{@code null}/0/负数 → {@value #DEFAULT_PAGE_SIZE}；超过上限 → 上限。 */
    public static long normalizePageSize(Integer pageSize) {
        if (pageSize == null || pageSize < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize.longValue(), MAX_PAGE_SIZE);
    }

    /** 偏移量 = (pageNum-1) * pageSize（手写 LIMIT/OFFSET 的查询用它）。 */
    public static long offset(Integer pageNum, Integer pageSize) {
        return (normalizePageNum(pageNum) - 1) * normalizePageSize(pageSize);
    }

    /** 总页数（向下取整向上补一；total=0 时为 0）。 */
    public static long pages(long total, long size) {
        if (total <= 0 || size <= 0) {
            return 0L;
        }
        return (total + size - 1) / size;
    }

    /**
     * 组装分页对象。键名固定为 {@code records/total/current/size/pages}
     * —— 前端的表格组件按这套读，缺一个就会退回默认渲染。
     */
    public static <T> Map<String, Object> page(List<T> records, long total, Integer pageNum, Integer pageSize) {
        long current = normalizePageNum(pageNum);
        long size = normalizePageSize(pageSize);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("records", records == null ? List.of() : records);
        body.put("total", total);
        body.put("current", current);
        body.put("size", size);
        body.put("pages", pages(total, size));
        return body;
    }
}
