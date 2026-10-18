package cn.aiedge.dashboard.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 工作台（仪表盘）的聚合查询。
 *
 * <h3>为什么单独一个 Mapper 而不是散落在各业务模块</h3>
 * <p>工作台要的是**跨模块的同口径对照**（销售额 vs 采购额 vs 毛利）。分散定义时
 * 四处查询的时间口径、状态过滤、金额列各写各的，KPI 之间就不可比 ——
 * 这正是改造前的现状（今日销售额按销售订单算、采购额按"本月"算、利润硬编码）。
 * 集中在这里，口径只写一次、一处可审。</p>
 *
 * <h3>三条口径（都是刻意的，改之前先看这里）</h3>
 * <ol>
 *   <li><b>销售额/毛利取「销售出库」，不取销售订单</b>：本项目的毛利就落在
 *       {@code erp_sale_outbound_item.gross_profit} 上（审计 A3 修的就是它），
 *       收入与毛利同源才可比；销售订单只有"下单额"，没有成本。
 *       收入列取 {@code line_amount}（与 T4 实跑验证过的
 *       {@code gross_profit = line_amount − cost_amount} 一致）。</li>
 *   <li><b>时间轴一律用各表的<u>业务日期</u>列，不用 {@code create_time}</b>（2026-10-05 纠正）：
 *       {@code create_time} 是"这行数据写进我们库的时间"，而本系统有**外链同步**批量导入历史单据 ——
 *       导入那一刻 {@code create_time} 全变成"今天"，于是「今日销售额」会把**全部历史**统计进来
 *       （实测 4000 多万，而真实值应接近 0）。
 *       <p>⚠️ 本条曾**相反**：原注释以"同步进来的业务日期落在 2022~2023，按今日筛会恒为空"为由
 *       改用 {@code create_time}。那是**用导入时间掩盖"当天确实没有销售"** —— 恒为空才是正确答案。
 *       各表的业务日期列：{@code erp_sale_outbound→outbound_date}、{@code erp_sale_order→order_date}、
 *       {@code erp_purchase_order→order_date}、{@code erp_sale_return_doc→order_date}、
 *       {@code erp_receipt→receipt_date}。</li>
 *   <li><b>采购额口径与采购分析页保持一致</b>：{@code total_amount} 列、{@code deleted=0} + 业务日期区间。</li>
 * </ol>
 *
 * <p><b>状态过滤（2026-10-19 修正）</b>：销售出库只算**已发货(10) / 已完成(11)**；
 * 源端 ql361 的「已记账」经同步映射到 11，本地 WMS 流程在 10 时已扣库存并记账。
 * 此前只排除 {@code status = 12}，于是 0=草稿、1=审核中 的单据也被算进收入/成本/毛利，
 * 导致工作台纯利虚高（2026-10 实测：草稿 33 张 14,345.50、审核中 10 张 4,441.50，
 * 毛利虚增 3,217.33）。</p>
 * <p>采购订单不额外过滤状态 —— 与采购统计页口径一致。</p>
 */
@Mapper
public interface DashboardMapper {

    // ══════════════════ 汇总 ══════════════════

    /**
     * 一次扫描算出「今日 / 昨日 / 本月」的销售额与毛利（5 个值）。
     *
     * <p><b>为什么合并</b>：此前由「查 3 次区间销售 + 查 2 次区间毛利」共 5 次独立往返完成，
     * 而这 5 条 SQL 的 FROM / JOIN / WHERE 谓词**逐字相同**，只有聚合列与区间不同 ——
     * 等于把同一张出库明细（dev 库 34.6 万行）反复 JOIN 了 5 遍。工作台首屏
     * {@code /api/dashboard/stats} 因此在 2026-10-05 的日志里稳定 2.8~5.5s。
     * 合并后是 1 次扫描 + 条件聚合，其余口径不变。</p>
     *
     * <p><b>为什么外层 WHERE 的下界要取 monthStart 与 yesterdayStart 的更早者</b>：
     * 三个区间有 3 个不同下界，外层只能用一个下界兜住。若图省事直接写 {@code monthStart}，
     * 那么每月 1 号（昨日落在上月）的「昨日销售额」会先被外层条件滤掉、恒为 0 ——
     * 这正是合并这类条件聚合时最容易踩的错。故由调用方传入 {@code rangeStart = min(monthStart, yesterdayStart)}，
     * 该跨月边界已用真实库逐值对账验证（2026-10-14）。</p>
     *
     * <p>用 {@code SUM(...) FILTER (WHERE ...)} 而非 {@code SUM(CASE WHEN ...)}：不匹配的行不进聚合、
     * 结果为 NULL，语义更直白，也省掉 {@code ELSE 0}。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todaySales\", "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{yesterdayStart} AND o.outbound_date < #{todayStart}),     0) AS \"yesterdaySales\", "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthSales\", "
            + " COALESCE(SUM(i.gross_profit) FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todayProfit\", "
            + " COALESCE(SUM(i.gross_profit) FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthProfit\", "
            // 营业成本与毛利（会计口径）：毛利 = 收入 − 成本，逐行相减后汇总，
            // 保证「收入 − 支出 = 纯利」这条恒等式在页面上严格成立。
            // 不用 SUM(gross_profit) 是因为该列按单价四舍五入落库（本月 83 行与
            // line_amount−cost_amount 差几分钱，合计差 92.22），用它做毛利会让卡片对不上账。
            + " COALESCE(SUM(i.cost_amount) FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todayCost\", "
            + " COALESCE(SUM(i.cost_amount) FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthCost\", "
            + " COALESCE(SUM(i.line_amount - COALESCE(i.cost_amount, 0)) FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todayGrossProfit\", "
            + " COALESCE(SUM(i.line_amount - COALESCE(i.cost_amount, 0)) FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthGrossProfit\" "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (10, 11) "
            + "  AND o.outbound_date >= #{rangeStart} AND o.outbound_date < #{tomorrowStart}")
    Map<String, Object> sumSalesSnapshot(@Param("tenantId") Long tenantId,
                                         @Param("rangeStart") LocalDateTime rangeStart,
                                         @Param("todayStart") LocalDateTime todayStart,
                                         @Param("yesterdayStart") LocalDateTime yesterdayStart,
                                         @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                         @Param("monthStart") LocalDateTime monthStart);

    /**
     * 一次扫描算出「今日 / 昨日 / 本月」的采购额。
     *
     * <p><b>口径（2026-10-17 修正）</b>：与**采购分析页**一致，取
     * {@code erp_purchase_inbound}（采购入库）而非 {@code erp_purchase_order}。</p>
     *
     * <p>为什么必须改：本租户源端「采购订单」只有 10 条（504 同步结果 10/10），
     * 真实采购全部体现为**采购入库单**（5,213 条）；此前工作台按订单口径统计，
     * 于是「本月采购额 / 每日采购额」恒为 0，与实际严重不符（2026-10-17 用户实报）。
     * 状态口径沿用采购分析页的 {@code status IN (4,5,6,7,8,9)}（已审批及之后）。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{todayStart}     AND o.inbound_date < #{tomorrowStart}), 0) AS \"todayPurchase\", "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{yesterdayStart} AND o.inbound_date < #{todayStart}),     0) AS \"yesterdayPurchase\", "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{monthStart}     AND o.inbound_date < #{tomorrowStart}), 0) AS \"monthPurchase\" "
            + "FROM erp_purchase_inbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (4, 5, 6, 7, 8, 9) "
            + "  AND o.inbound_date >= #{rangeStart} AND o.inbound_date < #{tomorrowStart}")
    Map<String, Object> sumPurchaseSnapshot(@Param("tenantId") Long tenantId,
                                            @Param("rangeStart") LocalDateTime rangeStart,
                                            @Param("todayStart") LocalDateTime todayStart,
                                            @Param("yesterdayStart") LocalDateTime yesterdayStart,
                                            @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                            @Param("monthStart") LocalDateTime monthStart);

    /**
     * 费用单（{@code erp_expense_doc} + 明细）按**会计科目大类**归集今日/本月金额。
     *
     * <h3>为什么按明细的科目代码分类，而不是只看单据头</h3>
     * <p>利润表要区分「期间费用」「税金及附加」「营业外支出」「所得税费用」——
     * 这些是四行不同的报表项目，不能合成一个"费用"。费用单的明细行带着
     * {@code expense_code}（科目代码，如 6602 管理费用、6601 销售费用、6711 营业外支出），
     * 按前缀归集就能直接映射到利润表。{@code expense_code} 为空时按管理费用兜底，
     * 与 {@code ExpenseDocServiceImpl} 记账时的兜底科目（6602）保持一致。</p>
     *
     * <p><b>状态口径</b>：只算 {@code status = 1}（已记账）——草稿和已取消不进利润表。
     * 这与费用统计页「排除已取消」的默认口径一致，且已记账才是总账的来源。</p>
     *
     * <p><b>明细与单头金额已核对</b>（2026-10-18，dev 库本月）：明细合计 58,657.34 = 单头
     * {@code total_amount} 合计 58,657.34，用明细不会漏也不会重。</p>
     */
    @Select("SELECT "
            // 期间费用 = 销售费用 6601 + 管理费用 6602 + 财务费用 6603 + 研发费用 6604
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6601%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todaySellingExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6602%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayAdminExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6603%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayFinanceExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6604%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayResearchExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6601%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthSellingExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6602%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthAdminExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6603%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthFinanceExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6604%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthResearchExpense\", "
            // 税金及附加 6403 / 营业外支出 6711 / 所得税费用 6801
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6403%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayTaxSurcharge\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6403%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthTaxSurcharge\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6711%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayNonOperatingExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6711%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthNonOperatingExpense\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6801%' "
            + "   AND h.doc_date >= #{todayStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"todayIncomeTax\", "
            + " COALESCE(SUM(i.amount) FILTER (WHERE COALESCE(NULLIF(i.expense_code, ''), '6602') LIKE '6801%' "
            + "   AND h.doc_date >= #{monthStart} AND h.doc_date < #{tomorrowStart}), 0) AS \"monthIncomeTax\" "
            + "FROM erp_expense_item i "
            + "JOIN erp_expense_doc h ON h.id = i.expense_doc_id AND h.deleted = 0 "
            + "WHERE i.tenant_id = #{tenantId} AND i.deleted = 0 AND h.status = 1 "
            + "  AND h.doc_date >= #{rangeStart} AND h.doc_date < #{tomorrowStart}")
    Map<String, Object> sumExpenseSnapshot(@Param("tenantId") Long tenantId,
                                           @Param("rangeStart") LocalDateTime rangeStart,
                                           @Param("todayStart") LocalDateTime todayStart,
                                           @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                           @Param("monthStart") LocalDateTime monthStart);

    /**
     * 其他收入单（{@code fin_other_income_doc}）—— 利润表的「营业外收入」。
     *
     * <p>按 904 其他收入单的记账口径（贷 6301 营业外收入），它是营业外收入而非营业收入，
     * 因此不能并入「本月收入」，只能加在营业利润之后。</p>
     *
     * <p>状态口径：{@code status = 1}（已审批/已记账），排除已删除与红冲。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(o.amount) FILTER (WHERE o.income_date >= #{todayStart} AND o.income_date < #{tomorrowStart}), 0) AS \"todayNonOperatingIncome\", "
            + " COALESCE(SUM(o.amount) FILTER (WHERE o.income_date >= #{monthStart} AND o.income_date < #{tomorrowStart}), 0) AS \"monthNonOperatingIncome\" "
            + "FROM fin_other_income_doc o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status = 1 "
            + "  AND COALESCE(o.is_reversed, 0) = 0 "
            + "  AND o.income_date >= #{rangeStart} AND o.income_date < #{tomorrowStart}")
    Map<String, Object> sumOtherIncomeSnapshot(@Param("tenantId") Long tenantId,
                                               @Param("rangeStart") LocalDateTime rangeStart,
                                               @Param("todayStart") LocalDateTime todayStart,
                                               @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                               @Param("monthStart") LocalDateTime monthStart);

    /**
     * 销售退货（已审核 status=2）的今日/本月金额与成本，用于把收入/成本还原成**净额**。
     *
     * <p>ql361 的「销售收入」是净销售口径（销售额 − 退货额，见《销售分析开发文档》），
     * 工作台此前只看出库，退货既没减收入也没冲成本，纯利因此偏高
     * （2026-10 实测：本月退货 22 张 4,973.99，成本 4,076.20）。</p>
     *
     * <p>按明细取数而不是 {@code total_amount}：明细行也带 {@code ref_cost_amount}，
     * 一次往返就能同时拿到净收入与净成本，且不会因头/明细行数不同而重复计数。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(i.line_amount) FILTER (WHERE d.order_date >= #{todayStart}     AND d.order_date < #{tomorrowStart}), 0) AS \"todayReturnAmount\", "
            + " COALESCE(SUM(i.line_amount) FILTER (WHERE d.order_date >= #{yesterdayStart} AND d.order_date < #{todayStart}), 0) AS \"yesterdayReturnAmount\", "
            + " COALESCE(SUM(i.line_amount) FILTER (WHERE d.order_date >= #{monthStart}     AND d.order_date < #{tomorrowStart}), 0) AS \"monthReturnAmount\", "
            + " COALESCE(SUM(COALESCE(i.ref_cost_amount, 0)) FILTER (WHERE d.order_date >= #{todayStart}     AND d.order_date < #{tomorrowStart}), 0) AS \"todayReturnCost\", "
            + " COALESCE(SUM(COALESCE(i.ref_cost_amount, 0)) FILTER (WHERE d.order_date >= #{monthStart}     AND d.order_date < #{tomorrowStart}), 0) AS \"monthReturnCost\" "
            + "FROM erp_sale_return_doc d "
            + "JOIN erp_sale_return_doc_item i ON i.return_doc_id = d.id AND i.deleted = 0 "
            + "WHERE d.tenant_id = #{tenantId} AND d.deleted = 0 AND d.status = 2 "
            + "  AND COALESCE(d.is_reversed, 0) = 0 "
            + "  AND d.order_date >= #{rangeStart} AND d.order_date < #{tomorrowStart}")
    Map<String, Object> sumReturnSnapshot(@Param("tenantId") Long tenantId,
                                          @Param("rangeStart") LocalDateTime rangeStart,
                                          @Param("todayStart") LocalDateTime todayStart,
                                          @Param("yesterdayStart") LocalDateTime yesterdayStart,
                                          @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                          @Param("monthStart") LocalDateTime monthStart);

    /**
     * 存货报损 / 报溢 / 盘点的今日与本月金额（只取已过账单据）。
     *
     * <h3>会计口径（《企业会计准则第 1 号——存货》）</h3>
     * <ul>
     *   <li><b>报溢（盘盈）</b>：按重置成本入账，批准后<b>冲减管理费用</b>；</li>
     *   <li><b>报损（盘亏）</b>：定额内损耗 / 计量差错 / 管理不善计入<b>管理费用</b>，
     *       自然灾害等非常损失计入<b>营业外支出</b>（本表 {@code damage_cause} 当前为空，
     *       无法区分，暂按一般损失计入管理费用）；</li>
     *   <li><b>盘点差异</b>：正数盘盈、负数盘亏，同样按上述规则处理。</li>
     * </ul>
     *
     * <p>状态口径：报损 {@code status = 1}（已记账）、报溢 {@code status = 3}（已执行）、
     * 盘点 {@code status = 2}（已盘点）。草稿一律不计 —— 它们只是暂存，不产生损益。</p>
     *
     * <p>返回的 {@code *TakeDiff} 是<b>带符号</b>的：正数盘盈、负数盘亏。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'damage'   AND d >= #{todayStart} AND d < #{tomorrowStart}), 0) AS \"todayDamage\", "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'damage'   AND d >= #{monthStart} AND d < #{tomorrowStart}), 0) AS \"monthDamage\", "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'overflow' AND d >= #{todayStart} AND d < #{tomorrowStart}), 0) AS \"todayOverflow\", "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'overflow' AND d >= #{monthStart} AND d < #{tomorrowStart}), 0) AS \"monthOverflow\", "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'take'     AND d >= #{todayStart} AND d < #{tomorrowStart}), 0) AS \"todayTakeDiff\", "
            + " COALESCE(SUM(amount) FILTER (WHERE kind = 'take'     AND d >= #{monthStart} AND d < #{tomorrowStart}), 0) AS \"monthTakeDiff\" "
            + "FROM ("
            + "  SELECT 'damage' AS kind, damage_date AS d, total_amount AS amount"
            + "    FROM erp_stock_damage"
            + "   WHERE tenant_id = #{tenantId} AND deleted = 0 AND status = 1"
            + "     AND COALESCE(is_reversed, 0) = 0"
            + "     AND damage_date >= #{rangeStart} AND damage_date < #{tomorrowStart}"
            + "  UNION ALL"
            + "  SELECT 'overflow', overflow_date, total_amount"
            + "    FROM erp_stock_overflow"
            + "   WHERE tenant_id = #{tenantId} AND deleted = 0 AND status = 3"
            + "     AND COALESCE(is_reversed, 0) = 0"
            + "     AND overflow_date >= #{rangeStart} AND overflow_date < #{tomorrowStart}"
            + "  UNION ALL"
            + "  SELECT 'take', stock_take_date, total_diff_amount"
            + "    FROM erp_stock_take"
            + "   WHERE tenant_id = #{tenantId} AND deleted = 0 AND status = 2"
            + "     AND COALESCE(is_reversed, 0) = 0"
            + "     AND stock_take_date >= #{rangeStart} AND stock_take_date < #{tomorrowStart}"
            + ") t")
    Map<String, Object> sumInventoryGainLossSnapshot(@Param("tenantId") Long tenantId,
                                                     @Param("rangeStart") LocalDateTime rangeStart,
                                                     @Param("todayStart") LocalDateTime todayStart,
                                                     @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                                     @Param("monthStart") LocalDateTime monthStart);

    /**
     * 区间内销售订单额（下单口径，用于「实订金额」指标；与"实销"是两回事）。
     *
     * <p>草稿(0)与审核中(1)只是暂存，不构成"已订"；已取消(6)同样剔除。</p>
     */
    @Select("SELECT COALESCE(SUM(o.total_amount), 0) FROM erp_sale_order o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND o.status >= 2 AND o.status <> 6 "
            + "  AND o.order_date >= #{start} AND o.order_date < #{end}")
    BigDecimal sumSaleOrderAmount(@Param("tenantId") Long tenantId,
                                  @Param("start") LocalDateTime start,
                                  @Param("end") LocalDateTime end);

    /** 区间内销售退货额（退货单已审核=status 2 才算，草稿/待审不占用指标）。 */
    @Select("SELECT COALESCE(SUM(o.total_amount), 0) FROM erp_sale_return_doc o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status = 2 "
            + "  AND o.order_date >= #{start} AND o.order_date < #{end}")
    BigDecimal sumReturnAmount(@Param("tenantId") Long tenantId,
                               @Param("start") LocalDateTime start,
                               @Param("end") LocalDateTime end);

    /**
     * 区间内回款额（收款单金额）。
     *
     * <p>只算已审批及之后（{@code status >= 2}），剔除已拒绝(3)与已取消(8)；
     * 草稿(0)/待审批(1)是暂存，不能计入回款。</p>
     */
    @Select("SELECT COALESCE(SUM(o.receipt_amount), 0) FROM erp_receipt o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND o.status >= 2 AND o.status <> 3 AND o.status <> 8 "
            + "  AND o.receipt_date >= #{start} AND o.receipt_date < #{end}")
    BigDecimal sumReceiptAmount(@Param("tenantId") Long tenantId,
                                @Param("start") LocalDateTime start,
                                @Param("end") LocalDateTime end);

    // ══════════════════ 计数 ══════════════════

    /** 客户总数（往来单位中带 CUSTOMER 角色的行；roles 是多值列，用 LIKE 命中）。 */
    @Select("SELECT COUNT(*) FROM biz_party p "
            + "WHERE p.tenant_id = #{tenantId} AND p.deleted = 0 AND p.roles LIKE '%CUSTOMER%'")
    long countCustomers(@Param("tenantId") Long tenantId);

    /**
     * 待发货单数（销售出库已审批但未发货：状态 3~9，见 {@code OutboundStatus}）。
     * 不含 0/1/2（还没审批完）与 10/11（已发货/已完成）。
     */
    @Select("SELECT COUNT(*) FROM erp_sale_outbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status BETWEEN 3 AND 9")
    long countPendingShip(@Param("tenantId") Long tenantId);

    /** 待收货单数（采购订单未收满；草稿/待审批/已取消不算）。 */
    @Select("SELECT COUNT(*) FROM erp_purchase_order o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND o.status >= 2 AND o.status <> 4 "
            + "  AND COALESCE(o.received_quantity, 0) < COALESCE(o.total_quantity, 0)")
    long countPendingReceive(@Param("tenantId") Long tenantId);

    // ══════════════════ 每日趋势 ══════════════════

    /**
     * 每日销售额 + 毛利；返回 [{day: LocalDate, amount: BigDecimal, profit: BigDecimal}]。
     *
     * <p>合并理由：销售额与毛利的 FROM / JOIN / WHERE / GROUP BY / ORDER BY **逐字相同**，
     * 只有聚合列不同 —— 此前是两次独立往返，把同一段出库明细扫两遍
     * （{@code /api/dashboard/trend} 在 2026-10-05 的日志里 1.6s）。</p>
     */
    @Select("SELECT DATE(o.outbound_date) AS day, "
            + "       COALESCE(SUM(i.line_amount), 0)  AS amount, "
            + "       COALESCE(SUM(i.gross_profit), 0) AS profit "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (10, 11) "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "GROUP BY DATE(o.outbound_date) ORDER BY day")
    List<Map<String, Object>> selectDailySalesAndProfit(@Param("tenantId") Long tenantId,
                                                        @Param("start") LocalDateTime start,
                                                        @Param("end") LocalDateTime end);

    /**
     * 每日采购额；返回 [{day, amount}]。
     *
     * <p>与 KPI 及采购分析页同源：{@code erp_purchase_inbound} + {@code inbound_date}
     * + {@code status IN (4,5,6,7,8,9)}。不要改回 {@code erp_purchase_order} ——
     * 本租户源端的采购订单只有 10 条，会得到一条恒为 0 的曲线。</p>
     */
    @Select("SELECT DATE(o.inbound_date) AS day, COALESCE(SUM(o.total_amount), 0) AS amount "
            + "FROM erp_purchase_inbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (4, 5, 6, 7, 8, 9) "
            + "  AND o.inbound_date >= #{start} AND o.inbound_date < #{end} "
            + "GROUP BY DATE(o.inbound_date) ORDER BY day")
    List<Map<String, Object>> selectDailyPurchase(@Param("tenantId") Long tenantId,
                                                  @Param("start") LocalDateTime start,
                                                  @Param("end") LocalDateTime end);

    // ══════════════════ 排行（分析能力） ══════════════════
    // 三个排行同源同口径：销售出库明细 + 区间 outbound_date + 排除已取消。

    /** 商品销售排行：金额降序。 */
    @Select("SELECT i.product_id AS id, i.product_code AS code, i.product_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COALESCE(SUM(i.outbound_quantity), 0) AS quantity "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (10, 11) "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "GROUP BY i.product_id, i.product_code, i.product_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankProducts(@Param("tenantId") Long tenantId,
                                           @Param("start") LocalDateTime start,
                                           @Param("end") LocalDateTime end,
                                           @Param("limit") int limit);

    /** 客户销售排行：金额降序。 */
    @Select("SELECT o.customer_id AS id, o.customer_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COUNT(DISTINCT o.id) AS orders "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (10, 11) "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "  AND o.customer_id IS NOT NULL "
            + "GROUP BY o.customer_id, o.customer_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankCustomers(@Param("tenantId") Long tenantId,
                                            @Param("start") LocalDateTime start,
                                            @Param("end") LocalDateTime end,
                                            @Param("limit") int limit);

    /**
     * 员工业绩排行：金额降序。
     *
     * <p>取 {@code sales_person_id/name}（出库单上的业务员快照）。若该列为空则不出现在排行里
     * —— 不按 {@code create_by} 兜底：那会把"谁录入的"当成"谁做的业绩"，是两回事。</p>
     */
    @Select("SELECT o.sales_person_id AS id, o.sales_person_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COUNT(DISTINCT o.id) AS orders "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (10, 11) "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "  AND o.sales_person_id IS NOT NULL "
            + "GROUP BY o.sales_person_id, o.sales_person_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankEmployees(@Param("tenantId") Long tenantId,
                                            @Param("start") LocalDateTime start,
                                            @Param("end") LocalDateTime end,
                                            @Param("limit") int limit);
}
