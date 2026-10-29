package cn.aiedge.erp.finance.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 经营分析行（按日 / 周 / 月粒度）
 *
 * <p>每个期间一行，期间由查询区间与自然日 / 自然周（周一至周日）/ 自然月的交集确定，
 * 区间内没有发生额的期间也会返回 0 行，保证前端图表连续。</p>
 *
 * <p>金额口径：收入类 = 贷方 − 借方；成本费用类 = 借方 − 贷方；
 * 营业利润不含营业外收支与所得税，保持现有利润表「营业利润」口径。</p>
 */
@Data
public class BusinessAnalysisRowDTO {

    /** 期间唯一键：日 = yyyy-MM-dd；周 = 所在自然周的周一 yyyy-MM-dd；月 = yyyy-MM */
    private String periodKey;

    /** 期间实际开始日（区间裁剪后） */
    private LocalDate periodStart;

    /** 期间实际结束日（区间裁剪后） */
    private LocalDate periodEnd;

    /** 期间展示标签 */
    private String periodLabel;

    /** 主营业务收入（6001） */
    private BigDecimal saleRevenue = BigDecimal.ZERO;

    /** 其他业务收入（6051） */
    private BigDecimal otherBizRevenue = BigDecimal.ZERO;

    /** 其他收入（6101、6902） */
    private BigDecimal otherRevenue = BigDecimal.ZERO;

    /** 投资收益（6111） */
    private BigDecimal investmentIncome = BigDecimal.ZERO;

    /** 营业外收入（6301） */
    private BigDecimal nonOperatingIncome = BigDecimal.ZERO;

    /** 收入合计（以上五项之和） */
    private BigDecimal revenueTotal = BigDecimal.ZERO;

    /** 主营业务成本（6401） */
    private BigDecimal saleCost = BigDecimal.ZERO;

    /** 其他业务成本（6402、6403） */
    private BigDecimal otherBizCost = BigDecimal.ZERO;

    /** 营业外支出（6711） */
    private BigDecimal nonOperatingExpense = BigDecimal.ZERO;

    /** 销售费用（6601） */
    private BigDecimal saleExpense = BigDecimal.ZERO;

    /** 管理费用（6602） */
    private BigDecimal manageExpense = BigDecimal.ZERO;

    /** 财务费用（6603） */
    private BigDecimal financeExpense = BigDecimal.ZERO;

    /** 其他费用（6604、6701） */
    private BigDecimal otherExpense = BigDecimal.ZERO;

    /** 成本费用合计（以上七项之和） */
    private BigDecimal expenseTotal = BigDecimal.ZERO;

    /** 营业利润：收入（不含营业外收入）− 成本 − 期间费用 */
    private BigDecimal operatingProfit = BigDecimal.ZERO;
}
