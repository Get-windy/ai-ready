package cn.aiedge.erp.stock.scheduler;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次效期告警去重的纯逻辑测试（不连库）。
 */
class ExpiryAlertDedupTest {

    private static final LocalDate DAY_1 = LocalDate.of(2026, 10, 16);
    private static final LocalDate DAY_2 = DAY_1.plusDays(1);

    @Test
    void sameBatchSameDayShouldAlertOnlyOnce() {
        ExpiryAlertDedup dedup = new ExpiryAlertDedup();

        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
        assertFalse(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
    }

    @Test
    void sameBatchShouldAlertAgainOnNextDay() {
        ExpiryAlertDedup dedup = new ExpiryAlertDedup();

        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_2));
        assertFalse(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_2));
    }

    @Test
    void tenantTypeAndBatchShouldBeIsolated() {
        ExpiryAlertDedup dedup = new ExpiryAlertDedup();

        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
        // 不同租户
        assertTrue(dedup.markIfFirst(2L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
        // 不同告警类型
        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRED, DAY_1));
        // 不同批次
        assertTrue(dedup.markIfFirst(1L, 101L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
    }

    @Test
    void pruneShouldDropOldRecords() {
        ExpiryAlertDedup dedup = new ExpiryAlertDedup();

        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
        assertEquals(1, dedup.size());

        dedup.pruneBefore(DAY_2);
        assertEquals(0, dedup.size());

        // 清理后同一天再次标记会重新告警（仅影响进程内已释放的记录）
        assertTrue(dedup.markIfFirst(1L, 100L, ExpiryAlertDedup.TYPE_EXPIRING, DAY_1));
    }
}
