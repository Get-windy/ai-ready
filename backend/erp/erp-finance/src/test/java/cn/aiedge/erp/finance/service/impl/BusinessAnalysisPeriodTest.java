package cn.aiedge.erp.finance.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 经营分析期间序列纯函数测试（不依赖数据库）。
 *
 * <p>钉死三件事：① 日 / 周 / 月粒度的期间数量；② 区间裁剪后的起止日；
 * ③ 展示标签（整月只显示 yyyy-MM，部分月显示裁剪区间）。
 * 这些是前端时间轴与后端聚合结果对齐的基础，口径错了会静默错位。</p>
 */
class BusinessAnalysisPeriodTest {

    @Test
    @DisplayName("day：区间内每天一行，键与标签均为 yyyy-MM-dd")
    void shouldBuildDailyPeriods() {
        List<BusinessAnalysisServiceImpl.PeriodRange> periods = BusinessAnalysisServiceImpl.buildPeriodRanges(
                LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 7), "day");

        assertEquals(3, periods.size());
        assertPeriod(periods.get(0), LocalDate.of(2026, 10, 5),
                LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 5),
                "2026-10-05", "2026-10-05");
        assertPeriod(periods.get(2), LocalDate.of(2026, 10, 7),
                LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 7),
                "2026-10-07", "2026-10-07");
    }

    @Test
    @DisplayName("week：按周一至周日切分，首尾周用查询区间裁剪")
    void shouldClipWeeksToRange() {
        // 2026-10-01 是周四，2026-10-15 也是周四
        List<BusinessAnalysisServiceImpl.PeriodRange> periods = BusinessAnalysisServiceImpl.buildPeriodRanges(
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 15), "week");

        assertEquals(3, periods.size());
        // 自然周起点 09-28，实际从 10-01 开始
        assertPeriod(periods.get(0), LocalDate.of(2026, 9, 28),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 4),
                "2026-09-28", "2026-10-01 ~ 2026-10-04");
        assertPeriod(periods.get(1), LocalDate.of(2026, 10, 5),
                LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 11),
                "2026-10-05", "2026-10-05 ~ 2026-10-11");
        // 自然周终点 10-18，实际到 10-15 结束
        assertPeriod(periods.get(2), LocalDate.of(2026, 10, 12),
                LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 15),
                "2026-10-12", "2026-10-12 ~ 2026-10-15");
    }

    @Test
    @DisplayName("month：选 10-05~10-15 只出一行部分月，标签为裁剪区间")
    void shouldClipPartialMonth() {
        List<BusinessAnalysisServiceImpl.PeriodRange> periods = BusinessAnalysisServiceImpl.buildPeriodRanges(
                LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 15), "month");

        assertEquals(1, periods.size());
        assertPeriod(periods.get(0), LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 15),
                "2026-10", "2026-10-05 ~ 2026-10-15");
    }

    @Test
    @DisplayName("month：跨月时整月显示 yyyy-MM，首尾部分月显示裁剪区间")
    void shouldBuildCrossMonthPeriods() {
        List<BusinessAnalysisServiceImpl.PeriodRange> periods = BusinessAnalysisServiceImpl.buildPeriodRanges(
                LocalDate.of(2026, 9, 15), LocalDate.of(2026, 11, 20), "month");

        assertEquals(3, periods.size());
        assertPeriod(periods.get(0), LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 15), LocalDate.of(2026, 9, 30),
                "2026-09", "2026-09-15 ~ 2026-09-30");
        assertPeriod(periods.get(1), LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31),
                "2026-10", "2026-10");
        assertPeriod(periods.get(2), LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 20),
                "2026-11", "2026-11-01 ~ 2026-11-20");
    }

    @Test
    @DisplayName("periodStart 严格升序且期间连续无缝")
    void shouldKeepPeriodsOrderedAndContiguous() {
        List<BusinessAnalysisServiceImpl.PeriodRange> periods = BusinessAnalysisServiceImpl.buildPeriodRanges(
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31), "week");

        for (int i = 1; i < periods.size(); i++) {
            assertEquals(periods.get(i - 1).periodEnd.plusDays(1), periods.get(i).periodStart,
                    "第 " + i + " 个期间应与上一期间首尾相接");
        }
    }

    @Test
    @DisplayName("参数校验：起止倒置、day 超 366 天、非法粒度均拒绝")
    void shouldRejectInvalidParams() {
        assertThrows(IllegalArgumentException.class, () -> BusinessAnalysisServiceImpl.validate(
                LocalDate.of(2026, 10, 15), LocalDate.of(2026, 10, 5), "day"));

        // 2026-01-01 ~ 2027-01-02 含首尾共 367 天
        assertThrows(IllegalArgumentException.class, () -> BusinessAnalysisServiceImpl.validate(
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 2), "day"));

        // 366 天是允许的上限（2026-01-01 ~ 2027-01-01 含首尾共 366 天）
        BusinessAnalysisServiceImpl.validate(
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), "day");

        assertThrows(IllegalArgumentException.class,
                () -> BusinessAnalysisServiceImpl.normalizeGranularity("quarter"));
    }

    @Test
    @DisplayName("粒度缺省为 month，大小写与空白可容忍")
    void shouldNormalizeGranularity() {
        assertEquals("month", BusinessAnalysisServiceImpl.normalizeGranularity(null));
        assertEquals("month", BusinessAnalysisServiceImpl.normalizeGranularity(" "));
        assertEquals("week", BusinessAnalysisServiceImpl.normalizeGranularity(" WEEK "));
    }

    private void assertPeriod(BusinessAnalysisServiceImpl.PeriodRange period, LocalDate bucketStart,
                              LocalDate periodStart, LocalDate periodEnd, String key, String label) {
        assertEquals(bucketStart, period.bucketStart, "自然桶起点");
        assertEquals(periodStart, period.periodStart, "期间实际开始日");
        assertEquals(periodEnd, period.periodEnd, "期间实际结束日");
        assertEquals(key, period.periodKey, "期间唯一键");
        assertEquals(label, period.periodLabel, "期间标签");
    }
}
