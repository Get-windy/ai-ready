package cn.aiedge.common.utils;

import cn.aiedge.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 主表 id 批处理工具。
 *
 * <p>背景：PostgreSQL 的 PreparedStatement 参数上限是 65535，把上万主表 id 一次性拼进
 * {@code IN (?, ?, ...)} 会抛
 * {@code PSQLException: PreparedStatement can have at most 65,535 parameters}
 * （2026-10-05 销售明细查询实测到单次 112,051 个参数，接口直接 400 + 耗时 22 秒）。
 * 本工具把 id 集合切成多批，调用方逐批查询后自行合并结果。</p>
 *
 * <p>入参允许为 null、含 null 元素或重复 id：会先过滤 null 并去重（保留首次出现顺序）。</p>
 */
public final class BatchIds {

    /** 默认每批 id 数。单批远小于 PG 的 65535 参数上限，同时避免 SQL 过长 */
    public static final int DEFAULT_BATCH_SIZE = 5000;

    /** 单次 IN 的主表 id 上限。PG 上限 65535，留出余量取 50000 */
    public static final int MAX_IN_SIZE = 50000;

    private BatchIds() {
    }

    /** 过滤 null 并去重，保留首次出现顺序 */
    public static <T> List<T> normalize(Collection<T> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<T> distinct = new LinkedHashSet<>(ids.size());
        for (T id : ids) {
            if (id != null) {
                distinct.add(id);
            }
        }
        return new ArrayList<>(distinct);
    }

    /** 按默认批大小（{@link #DEFAULT_BATCH_SIZE}）切分 */
    public static <T> List<List<T>> partition(Collection<T> ids) {
        return partition(ids, DEFAULT_BATCH_SIZE);
    }

    /** 切分为多批；{@code batchSize <= 0} 时回退默认批大小 */
    public static <T> List<List<T>> partition(Collection<T> ids, int batchSize) {
        List<T> normalized = normalize(ids);
        if (normalized.isEmpty()) {
            return List.of();
        }
        int size = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
        List<List<T>> batches = new ArrayList<>((normalized.size() + size - 1) / size);
        for (int i = 0; i < normalized.size(); i += size) {
            batches.add(new ArrayList<>(normalized.subList(i, Math.min(i + size, normalized.size()))));
        }
        return batches;
    }

    /** 按默认批大小逐批执行 */
    public static <T> void forEachBatch(Collection<T> ids, Consumer<List<T>> action) {
        forEachBatch(ids, DEFAULT_BATCH_SIZE, action);
    }

    /**
     * 逐批执行。边界：ids 为 null / 空时不执行任何动作；null 元素与重复 id 会被剔除。
     *
     * @param action 对每一批 id 执行的操作（如一次 {@code IN} 查询）
     */
    public static <T> void forEachBatch(Collection<T> ids, int batchSize, Consumer<List<T>> action) {
        Objects.requireNonNull(action, "action 不能为空");
        for (List<T> batch : partition(ids, batchSize)) {
            action.accept(batch);
        }
    }

    /**
     * 命中主表 id 数超限直接拒绝。
     *
     * <p>适用于「先把 id 集合拼进一次 IN，再交给数据库分页」的场景：这种分页语义无法拆批，
     * 只能在上限内保证不触发 PG 参数上限；超限时提示用户缩小范围。</p>
     */
    public static void requireInLimit(int size) {
        if (size > MAX_IN_SIZE) {
            throw BusinessException.badRequest("命中单据过多（" + size + " 条，上限 " + MAX_IN_SIZE
                    + "），请先缩小查询范围");
        }
    }
}
