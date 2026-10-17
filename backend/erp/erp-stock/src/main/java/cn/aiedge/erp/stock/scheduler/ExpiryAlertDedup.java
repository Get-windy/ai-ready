package cn.aiedge.erp.stock.scheduler;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 批次效期预警的进程内去重器。
 *
 * <p><b>为什么用内存而不是新表</b>：需求只要求「同一批次同一天只告警一次」，
 * 且明确不为此新建表。定时任务由 core-base 的 {@code ScheduledLockAspect}
 * 保证多实例互斥，因此单实例内的内存集合已足够；进程重启后最多重复推送一次，
 * 不会造成持续刷屏。</p>
 *
 * <p>去重键 = 租户 + 告警类型 + 批次ID；值为最后一次告警日期。
 * 同一天重复调用返回 {@code false}；跨天再次调用返回 {@code true}。</p>
 */
@Component
public class ExpiryAlertDedup {

    /** 告警类型：临期 */
    public static final String TYPE_EXPIRING = "EXPIRING";

    /** 告警类型：已过期 */
    public static final String TYPE_EXPIRED = "EXPIRED";

    /** key = tenantId:type:batchId，value = 最后告警日期 */
    private final Map<String, LocalDate> lastAlerted = new ConcurrentHashMap<>();

    /**
     * 标记一次告警；仅当该批次当天尚未告警时返回 {@code true}。
     *
     * @param tenantId  租户ID
     * @param batchId   批次ID
     * @param alertType 告警类型（临期/过期）
     * @param day       告警日期
     * @return 本次是否应真正发出告警
     */
    public boolean markIfFirst(Long tenantId, Long batchId, String alertType, LocalDate day) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(alertType, "alertType");
        Objects.requireNonNull(day, "day");

        String key = tenantId + ":" + alertType + ":" + batchId;
        LocalDate previous = lastAlerted.putIfAbsent(key, day);
        if (previous == null) {
            return true;
        }
        if (previous.isBefore(day)) {
            // 跨天：原子替换，只有抢到替换的调用方负责告警
            return lastAlerted.replace(key, previous, day);
        }
        return false;
    }

    /**
     * 清理早于 {@code cutoff} 的记录，避免集合随批次数量长期增长。
     */
    public void pruneBefore(LocalDate cutoff) {
        lastAlerted.entrySet().removeIf(entry -> entry.getValue().isBefore(cutoff));
    }

    /** 仅用于测试/观测：当前记录的批次数量。 */
    public int size() {
        return lastAlerted.size();
    }
}
