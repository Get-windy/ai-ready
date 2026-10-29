package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.erp.finance.dto.BusinessAnalysisRowDTO;
import cn.aiedge.erp.finance.service.BusinessAnalysisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 经营分析按日 / 周 / 月粒度取数实现。
 *
 * <p><b>数据源</b>：{@code finance_voucher}（已过账）⨝ {@code finance_voucher_item} ⨝
 * {@code finance_account_subject}，按 {@code voucher_date} 落在查询区间内过滤，
 * 再按 {@code date_trunc('day'|'week'|'month', voucher_date)} 分组。</p>
 *
 * <p><b>口径</b>：收入类取「贷方 − 借方」，成本费用类取「借方 − 贷方」，金额 COALESCE 后补 0；
 * 科目按编码前缀匹配，不依赖 direction（外链租户 direction 存在 0/1/2 三种历史值）。</p>
 *
 * <p><b>多租户</b>：JdbcTemplate 手写 SQL 不经过 MyBatis 租户拦截器，凭证侧显式带
 * {@code tenant_id = SecurityUtils.getCurrentTenantId()}；明细通过 {@code voucher_id}
 * 与凭证一一关联，不会跨租户串数。</p>
 *
 * <p><b>期间补齐</b>：先用纯函数生成区间与自然日 / 自然周 / 自然月的交集序列，
 * SQL 结果按自然桶起始日回填；没有发生额的期间返回 0 行，保证图表时间轴连续。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, rollbackFor = Exception.class)
public class BusinessAnalysisServiceImpl implements BusinessAnalysisService {

    static final String GRANULARITY_DAY = "day";
    static final String GRANULARITY_WEEK = "week";
    static final String GRANULARITY_MONTH = "month";

    /** day 粒度允许的最大区间天数，避免一次生成过多行 */
    static final int MAX_DAY_RANGE_DAYS = 366;

    private static final DateTimeFormatter MONTH_KEY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final String WEEK_LABEL_SEPARATOR = " ~ ";

    private final JdbcTemplate jdbcTemplate;

    @Override
    public List<BusinessAnalysisRowDTO> query(LocalDate startDate, LocalDate endDate, String granularity) {
        String normalized = normalizeGranularity(granularity);
        validate(startDate, endDate, normalized);

        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("无法获取当前租户，禁止跨租户查询经营分析");
        }

        List<PeriodRange> periods = buildPeriodRanges(startDate, endDate, normalized);
        Map<LocalDate, Amounts> amountsByBucket = loadAmounts(tenantId, startDate, endDate, normalized);

        List<BusinessAnalysisRowDTO> rows = new ArrayList<>(periods.size());
        for (PeriodRange period : periods) {
            Amounts amount = amountsByBucket.getOrDefault(period.bucketStart, new Amounts());
            rows.add(toRow(period, amount));
        }

        log.info("经营分析取数: tenant={}, {}~{} , 粒度={}, 行数={}",
                tenantId, startDate, endDate, normalized, rows.size());
        return rows;
    }

    // ════════════════════════════════════════════════════════════════
    //  SQL 取数与组装
    // ════════════════════════════════════════════════════════════════

    /**
     * 按自然桶聚合凭证分录。
     *
     * <p>日期截断单位来自白名单枚举，直接内联进 SQL；时间区间与租户走占位符。</p>
     */
    private Map<LocalDate, Amounts> loadAmounts(Long tenantId, LocalDate startDate, LocalDate endDate,
                                                String granularity) {
        String sql = buildAggregateSql(granularity);
        Map<LocalDate, Amounts> result = new HashMap<>();
        jdbcTemplate.query(sql, rs -> {
            LocalDate bucketStart = rs.getObject("periodStart", LocalDate.class);
            Amounts amount = new Amounts();
            amount.saleRevenue = nz(rs.getBigDecimal("saleRevenue"));
            amount.otherBizRevenue = nz(rs.getBigDecimal("otherBizRevenue"));
            amount.otherRevenue = nz(rs.getBigDecimal("otherRevenue"));
            amount.investmentIncome = nz(rs.getBigDecimal("investmentIncome"));
            amount.nonOperatingIncome = nz(rs.getBigDecimal("nonOperatingIncome"));
            amount.saleCost = nz(rs.getBigDecimal("saleCost"));
            amount.otherBizCost = nz(rs.getBigDecimal("otherBizCost"));
            amount.nonOperatingExpense = nz(rs.getBigDecimal("nonOperatingExpense"));
            amount.saleExpense = nz(rs.getBigDecimal("saleExpense"));
            amount.manageExpense = nz(rs.getBigDecimal("manageExpense"));
            amount.financeExpense = nz(rs.getBigDecimal("financeExpense"));
            amount.otherExpense = nz(rs.getBigDecimal("otherExpense"));
            if (bucketStart != null) {
                result.put(bucketStart, amount);
            }
        }, tenantId, startDate, endDate);
        return result;
    }

    private static String buildAggregateSql(String granularity) {
        String truncUnit = switch (granularity) {
            case GRANULARITY_DAY -> "day";
            case GRANULARITY_WEEK -> "week";
            default -> "month";
        };
        return "SELECT date_trunc('" + truncUnit + "', v.voucher_date)::date AS \"periodStart\","
                // 收入类：贷 − 借
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6001%'"
                + "   THEN COALESCE(i.credit_amount,0) - COALESCE(i.debit_amount,0) ELSE 0 END),0) AS \"saleRevenue\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6051%'"
                + "   THEN COALESCE(i.credit_amount,0) - COALESCE(i.debit_amount,0) ELSE 0 END),0) AS \"otherBizRevenue\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6101%' OR s.subject_code LIKE '6902%'"
                + "   THEN COALESCE(i.credit_amount,0) - COALESCE(i.debit_amount,0) ELSE 0 END),0) AS \"otherRevenue\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6111%'"
                + "   THEN COALESCE(i.credit_amount,0) - COALESCE(i.debit_amount,0) ELSE 0 END),0) AS \"investmentIncome\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6301%'"
                + "   THEN COALESCE(i.credit_amount,0) - COALESCE(i.debit_amount,0) ELSE 0 END),0) AS \"nonOperatingIncome\","
                // 成本费用类：借 − 贷
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6401%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"saleCost\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6402%' OR s.subject_code LIKE '6403%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"otherBizCost\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6711%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"nonOperatingExpense\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6601%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"saleExpense\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6602%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"manageExpense\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6603%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"financeExpense\","
                + " COALESCE(SUM(CASE WHEN s.subject_code LIKE '6604%' OR s.subject_code LIKE '6701%'"
                + "   THEN COALESCE(i.debit_amount,0) - COALESCE(i.credit_amount,0) ELSE 0 END),0) AS \"otherExpense\""
                + " FROM finance_voucher v"
                + " JOIN finance_voucher_item i ON i.voucher_id = v.id AND i.deleted_flag = 0"
                + " JOIN finance_account_subject s ON s.id = i.subject_id"
                + " WHERE v.tenant_id = ? AND v.status = 'posted' AND v.deleted_flag = 0"
                + "   AND v.voucher_date >= ?::date AND v.voucher_date <= ?::date"
                + " GROUP BY 1 ORDER BY 1";
    }

    private static BusinessAnalysisRowDTO toRow(PeriodRange period, Amounts amount) {
        BusinessAnalysisRowDTO row = new BusinessAnalysisRowDTO();
        row.setPeriodKey(period.periodKey);
        row.setPeriodStart(period.periodStart);
        row.setPeriodEnd(period.periodEnd);
        row.setPeriodLabel(period.periodLabel);

        row.setSaleRevenue(money(amount.saleRevenue));
        row.setOtherBizRevenue(money(amount.otherBizRevenue));
        row.setOtherRevenue(money(amount.otherRevenue));
        row.setInvestmentIncome(money(amount.investmentIncome));
        row.setNonOperatingIncome(money(amount.nonOperatingIncome));

        row.setSaleCost(money(amount.saleCost));
        row.setOtherBizCost(money(amount.otherBizCost));
        row.setNonOperatingExpense(money(amount.nonOperatingExpense));
        row.setSaleExpense(money(amount.saleExpense));
        row.setManageExpense(money(amount.manageExpense));
        row.setFinanceExpense(money(amount.financeExpense));
        row.setOtherExpense(money(amount.otherExpense));

        BigDecimal revenueTotal = amount.saleRevenue
                .add(amount.otherBizRevenue)
                .add(amount.otherRevenue)
                .add(amount.investmentIncome)
                .add(amount.nonOperatingIncome);
        BigDecimal expenseTotal = amount.saleCost
                .add(amount.otherBizCost)
                .add(amount.nonOperatingExpense)
                .add(amount.saleExpense)
                .add(amount.manageExpense)
                .add(amount.financeExpense)
                .add(amount.otherExpense);
        // 营业利润保持现有口径：不含营业外收入 / 营业外支出 / 所得税
        BigDecimal operatingProfit = amount.saleRevenue
                .add(amount.otherBizRevenue)
                .add(amount.otherRevenue)
                .add(amount.investmentIncome)
                .subtract(amount.saleCost)
                .subtract(amount.otherBizCost)
                .subtract(amount.saleExpense)
                .subtract(amount.manageExpense)
                .subtract(amount.financeExpense)
                .subtract(amount.otherExpense);

        row.setRevenueTotal(money(revenueTotal));
        row.setExpenseTotal(money(expenseTotal));
        row.setOperatingProfit(money(operatingProfit));
        return row;
    }

    private static BigDecimal money(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    // ════════════════════════════════════════════════════════════════
    //  期间序列（纯函数，便于单测）
    // ════════════════════════════════════════════════════════════════

    /** 粒度归一化：缺省 month，仅接受 day / week / month */
    static String normalizeGranularity(String granularity) {
        String g = granularity == null || granularity.isBlank()
                ? GRANULARITY_MONTH
                : granularity.trim().toLowerCase(Locale.ROOT);
        if (!GRANULARITY_DAY.equals(g) && !GRANULARITY_WEEK.equals(g) && !GRANULARITY_MONTH.equals(g)) {
            throw new IllegalArgumentException("granularity 仅支持 day / week / month");
        }
        return g;
    }

    /** 参数校验：起止有序；day 粒度区间不超过 366 天 */
    static void validate(LocalDate startDate, LocalDate endDate, String granularity) {
        if (startDate == null || endDate == null) {
            throw new IllegalArgumentException("startDate 与 endDate 均为必填");
        }
        if (startDate.isAfter(endDate)) {
            throw new IllegalArgumentException("startDate 不能晚于 endDate");
        }
        if (GRANULARITY_DAY.equals(granularity)
                && ChronoUnit.DAYS.between(startDate, endDate) + 1 > MAX_DAY_RANGE_DAYS) {
            throw new IllegalArgumentException("day 粒度查询区间不能超过 " + MAX_DAY_RANGE_DAYS + " 天");
        }
    }

    /**
     * 生成查询区间与自然日 / 自然周 / 自然月的交集序列，按 periodStart 升序。
     *
     * <p>周为周一至周日；月为自然月。{@code bucketStart} 是该期间在 SQL
     * {@code date_trunc} 结果中的自然起点（日 = 当天、周 = 周一、月 = 1 日），
     * 用于把聚合结果回填到裁剪后的期间上。</p>
     */
    static List<PeriodRange> buildPeriodRanges(LocalDate startDate, LocalDate endDate, String granularity) {
        String g = normalizeGranularity(granularity);
        validate(startDate, endDate, g);

        List<PeriodRange> periods = new ArrayList<>();
        if (GRANULARITY_DAY.equals(g)) {
            for (LocalDate cursor = startDate; !cursor.isAfter(endDate); cursor = cursor.plusDays(1)) {
                periods.add(new PeriodRange(cursor, cursor, cursor, cursor.toString(), cursor.toString()));
            }
            return periods;
        }

        if (GRANULARITY_WEEK.equals(g)) {
            LocalDate monday = startDate.minusDays(startDate.getDayOfWeek().getValue() - 1L);
            while (!monday.isAfter(endDate)) {
                LocalDate sunday = monday.plusDays(6);
                LocalDate clippedStart = monday.isBefore(startDate) ? startDate : monday;
                LocalDate clippedEnd = sunday.isAfter(endDate) ? endDate : sunday;
                String label = clippedStart + WEEK_LABEL_SEPARATOR + clippedEnd;
                periods.add(new PeriodRange(monday, clippedStart, clippedEnd, monday.toString(), label));
                monday = monday.plusWeeks(1);
            }
            return periods;
        }

        LocalDate monthStart = startDate.withDayOfMonth(1);
        while (!monthStart.isAfter(endDate)) {
            LocalDate monthEnd = monthStart.with(TemporalAdjusters.lastDayOfMonth());
            LocalDate clippedStart = monthStart.isBefore(startDate) ? startDate : monthStart;
            LocalDate clippedEnd = monthEnd.isAfter(endDate) ? endDate : monthEnd;
            String key = monthStart.format(MONTH_KEY_FORMAT);
            String label = clippedStart.equals(monthStart) && clippedEnd.equals(monthEnd)
                    ? key
                    : clippedStart + WEEK_LABEL_SEPARATOR + clippedEnd;
            periods.add(new PeriodRange(monthStart, clippedStart, clippedEnd, key, label));
            monthStart = monthStart.plusMonths(1);
        }
        return periods;
    }

    /** 一个统计期间：自然桶起点 + 与查询区间求交后的实际起止 + 唯一键/标签 */
    static final class PeriodRange {
        final LocalDate bucketStart;
        final LocalDate periodStart;
        final LocalDate periodEnd;
        final String periodKey;
        final String periodLabel;

        PeriodRange(LocalDate bucketStart, LocalDate periodStart, LocalDate periodEnd,
                    String periodKey, String periodLabel) {
            this.bucketStart = bucketStart;
            this.periodStart = periodStart;
            this.periodEnd = periodEnd;
            this.periodKey = periodKey;
            this.periodLabel = periodLabel;
        }
    }

    /** SQL 单期间聚合结果（未补 0、未舍入） */
    private static final class Amounts {
        BigDecimal saleRevenue = BigDecimal.ZERO;
        BigDecimal otherBizRevenue = BigDecimal.ZERO;
        BigDecimal otherRevenue = BigDecimal.ZERO;
        BigDecimal investmentIncome = BigDecimal.ZERO;
        BigDecimal nonOperatingIncome = BigDecimal.ZERO;
        BigDecimal saleCost = BigDecimal.ZERO;
        BigDecimal otherBizCost = BigDecimal.ZERO;
        BigDecimal nonOperatingExpense = BigDecimal.ZERO;
        BigDecimal saleExpense = BigDecimal.ZERO;
        BigDecimal manageExpense = BigDecimal.ZERO;
        BigDecimal financeExpense = BigDecimal.ZERO;
        BigDecimal otherExpense = BigDecimal.ZERO;
    }
}
