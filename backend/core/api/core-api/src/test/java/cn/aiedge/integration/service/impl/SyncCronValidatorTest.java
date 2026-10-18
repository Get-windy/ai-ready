package cn.aiedge.integration.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * cron 校验与引擎口径一致性测试。
 *
 * <p>背景（2026-10-18 用户实报）：保存同步配置时 500，真实原因是拿 Spring 的
 * {@code CronExpression}（6 段）去解析引擎的 5 段 crontab，把合法的
 * {@code 0 2 * * *} 判成非法。这里锁住"5 段 + APScheduler 可接受语法"的口径。</p>
 */
class SyncCronValidatorTest {

    @Test
    @DisplayName("标准 5 段 crontab：* / 列表 / 区间 / 步长 / 月份与星期别名")
    void acceptsStandardFiveFieldCrontabs() {
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * * *"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("*/30 * * * *"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 0 1,15 * *"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * * 1-5"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * JAN *"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * * MON"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * * 0"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("0 2 * * SUN"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("5/10 * * * *"));
        assertTrue(SyncConfigServiceImpl.isValidCrontab5("  0 2 * * *  "));
    }

    @Test
    @DisplayName("Spring 的 6 段格式必须拒绝（引擎只认 5 段）")
    void rejectsSpringSixFieldCrontab() {
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 0 2 * * *"));
    }

    @Test
    @DisplayName("非法值：空、段数不对、Quartz ?、越界、步长为 0、非数字")
    void rejectsInvalidFields() {
        assertFalse(SyncConfigServiceImpl.isValidCrontab5(null));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5(""));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 2 * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 2 ? * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 24 * * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("60 2 * * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 2 0 * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 2 * 13 *"));
        // APScheduler 的星期最大是 6，7 会被引擎拒绝
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("0 2 * * 7"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("*/0 * * * *"));
        assertFalse(SyncConfigServiceImpl.isValidCrontab5("a b c d e"));
    }
}
