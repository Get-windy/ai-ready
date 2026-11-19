package cn.aiedge.dashboard.controller;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.base.vo.Result;
import cn.aiedge.dashboard.mapper.DashboardMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import cn.aiedge.erp.stock.service.StockService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 仪表盘控制器 —— 工作台首页的 KPI、趋势、待办与库存预警。
 *
 * <h3>2026-10-02 整改（Layer 3）：三处口径 bug + 排行能力</h3>
 * <p>改造前的三处硬伤（都能在代码里指出行号）：</p>
 * <ol>
 *   <li><b>「昨日销售额」算的是"本月除今日"</b> ——
 *       {@code yesterdaySales = 本月销售额 − 今日销售额}，再拿它当"昨天"去算环比，
 *       得出的 trend 是没有业务含义的数；</li>
 *   <li><b>「今日采购额」用的是本月区间</b> ——
 *       {@code monthStart..月末} 的总额贴上了 "todayPurchase" 的标签；</li>
 *   <li><b>采购 trend 恒为 0</b> —— 直接写死 {@code "trend": 0.0}，图表看着有、其实是常数。</li>
 * </ol>
 * <p>同批还发现 {@code /trend} 的"采购额"是**把 7 天总额平摊到每一天**
 * （{@code dailyAvg = totalAmt / 7.0} 然后铺满）—— 那是伪造的日粒度数据，
 * 与本项目"不许伪造精确值"的口径冲突，已换成真实的按日聚合。</p>
 *
 * <p><b>口径来源</b>：全部下沉到 {@link DashboardMapper} 的注释里（金额列、时间轴、
 * 状态过滤各只写一次）。这里只负责组装响应，不再各写各的 SQL。</p>
 *
 * <p><b>兼容性</b>：{@code todaySales}/{@code todayPurchase}/{@code pendingApprovals}/
 * {@code stockAlerts} 四个键及 {@code {value, trend, trendType}} 形状保持不变
 * （mobile-admin 工作台与 pc-admin 都在消费）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/dashboard")
@SaCheckLogin
@RequiredArgsConstructor
@Tag(name = "仪表盘", description = "工作台首页数据接口")
public class DashboardController {

    /** 趋势环比：昨日为 0 时不给百分比（避免"除零→0%"这种假数）。 */
    private static final double NO_TREND = 0.0;

    /**
     * 工作台「经营汇总」字段的查看权限。
     *
     * <p>工作台是**所有登录用户**的首页，而收入 / 成本 / 费用 / 毛利 / 纯利属于财务经营数据：
     * 销售员、客服、仓管等角色没有 {@code finance:report:view}，此前也能从 {@code /stats}、
     * {@code /trend}、{@code /rankings} 直接拿到全租户的月度经营数字（含成本与利润）。</p>
     *
     * <p>这里做**字段级**过滤而不是给整个 Controller 加 {@code @SaCheckPermission}：
     * 同一个响应里还有待发货、库存预警、待审批等业务指标，那些是普通职员正常需要的。</p>
     */
    private static final String FINANCIAL_VIEW_PERMISSION = "finance:report:view";

    private final DashboardMapper dashboardMapper;
    private final SaleOrderMapper saleOrderMapper;
    private final StockService stockService;

    /**
     * 工作台聚合结果缓存：同一租户（且同一财务权限口径）30 秒内复用。
     *
     * <p>{@code /stats} 要做 10+ 条跨表汇总，首屏每次都全量重算是主要耗时来源。
     * 工作台指标容忍几十秒的陈旧；写操作后的即时变化由用户手动刷新感知。
     * 本地缓存不引入外部依赖，多实例下最坏也只是各自多算一次。</p>
     */
    private static final long STATS_CACHE_TTL_MS = 30_000L;
    private static final java.util.Map<String, CachedStats> STATS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record CachedStats(Map<String, Object> data, long cachedAt) {
    }

    // ══════════════════════ KPI ══════════════════════

    /**
     * KPI 统计（今日 / 昨日 / 本月 三个区间 × 销售 / 采购 / 毛利 三个口径）。
     *
     * <p>同时给出两层形状：<b>对象形状</b>（{@code todaySales:{value,trend,trendType}}）供
     * mobile-admin 与旧前端；<b>扁平数字</b>（{@code todayIncome}/{@code monthlyIncome}…）
     * 供 pc-admin 的「实时数据」卡片与 KPI 指标条直接取用 —— 后者此前是**硬编码的六个假数</b>。</p>
     */
    @GetMapping("/stats")
    @Operation(summary = "获取KPI统计数据")
    public Result<Map<String, Object>> getStats() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        Map<String, Object> stats = new LinkedHashMap<>();
        boolean showFinancials = canViewFinancials();

        String cacheKey = tenantId + ":" + showFinancials;
        CachedStats cached = STATS_CACHE.get(cacheKey);
        if (cached != null && System.currentTimeMillis() - cached.cachedAt() < STATS_CACHE_TTL_MS) {
            return Result.ok(new LinkedHashMap<>(cached.data()));
        }

        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime tomorrowStart = today.plusDays(1).atStartOfDay();
        LocalDateTime yesterdayStart = today.minusDays(1).atStartOfDay();
        LocalDateTime monthStart = today.withDayOfMonth(1).atStartOfDay();

        // ── 销售 / 采购 / 毛利：各 1 次扫描取回「今日 / 昨日 / 本月」──
        // 此前是 5 次（销售 3 + 毛利 2）+ 3 次（采购）共 8 次独立往返，而这 8 条的谓词逐字相同、
        // 只有聚合列和区间不同 —— 同一张出库明细被反复 JOIN。合并后 8 次 → 2 次（见 Mapper 注释）。
        // 外层下界必须取两者更早的：每月 1 号昨日落在上月，直接用 monthStart 会把「昨日」滤成 0。
        LocalDateTime rangeStart = monthStart.isBefore(yesterdayStart) ? monthStart : yesterdayStart;
        Map<String, Object> sales = safeMap(() -> dashboardMapper.sumSalesSnapshot(
                tenantId, rangeStart, todayStart, yesterdayStart, tomorrowStart, monthStart));
        Map<String, Object> purchase = safeMap(() -> dashboardMapper.sumPurchaseSnapshot(
                tenantId, rangeStart, todayStart, yesterdayStart, tomorrowStart, monthStart));
        // ── 已审核退货：收入与成本都按净额口径扣减（与 ql361《销售分析》一致）──
        Map<String, Object> returns = safeMap(() -> dashboardMapper.sumReturnSnapshot(
                tenantId, rangeStart, todayStart, yesterdayStart, tomorrowStart, monthStart));
        BigDecimal todayReturnAmount = decimal(returns, "todayReturnAmount");
        BigDecimal yesterdayReturnAmount = decimal(returns, "yesterdayReturnAmount");
        BigDecimal monthReturnAmount = decimal(returns, "monthReturnAmount");
        BigDecimal todayReturnCost = decimal(returns, "todayReturnCost");
        BigDecimal monthReturnCost = decimal(returns, "monthReturnCost");

        // ── 销售（净额口径：已发货/已完成的出库 − 已审核退货）──
        BigDecimal todaySales = decimal(sales, "todaySales").subtract(todayReturnAmount);
        BigDecimal yesterdaySales = decimal(sales, "yesterdaySales").subtract(yesterdayReturnAmount);
        BigDecimal monthSales = decimal(sales, "monthSales").subtract(monthReturnAmount);

        // ── 采购（**入库口径**：erp_purchase_inbound.total_amount + inbound_date，
        //    与采购分析页一致。别再改回采购订单：本租户源端订单只有 10 条，会恒为 0）──
        BigDecimal todayPurchase = decimal(purchase, "todayPurchase");
        BigDecimal yesterdayPurchase = decimal(purchase, "yesterdayPurchase");
        BigDecimal monthPurchase = decimal(purchase, "monthPurchase");

        // ── 成本 / 毛利（会计口径：毛利 = 营业收入 − 营业成本）──
        BigDecimal todayCost = decimal(sales, "todayCost").subtract(todayReturnCost);
        BigDecimal monthCost = decimal(sales, "monthCost").subtract(monthReturnCost);
        // 毛利 = (出库收入 − 退货额) − (出库成本 − 退货成本)
        BigDecimal todayGrossProfit = decimal(sales, "todayGrossProfit")
                .subtract(todayReturnAmount).add(todayReturnCost);
        BigDecimal monthGrossProfit = decimal(sales, "monthGrossProfit")
                .subtract(monthReturnAmount).add(monthReturnCost);

        // ── 费用 / 营业外收支（费用单按科目大类归集 + 其他收入单）──
        Map<String, Object> expense = safeMap(() -> dashboardMapper.sumExpenseSnapshot(
                tenantId, rangeStart, todayStart, tomorrowStart, monthStart));
        Map<String, Object> otherIncome = safeMap(() -> dashboardMapper.sumOtherIncomeSnapshot(
                tenantId, rangeStart, todayStart, tomorrowStart, monthStart));

        BigDecimal todaySellingExpense = decimal(expense, "todaySellingExpense");
        BigDecimal todayAdminExpense = decimal(expense, "todayAdminExpense");
        BigDecimal todayFinanceExpense = decimal(expense, "todayFinanceExpense");
        BigDecimal todayResearchExpense = decimal(expense, "todayResearchExpense");
        BigDecimal monthSellingExpense = decimal(expense, "monthSellingExpense");
        BigDecimal monthAdminExpense = decimal(expense, "monthAdminExpense");
        BigDecimal monthFinanceExpense = decimal(expense, "monthFinanceExpense");
        BigDecimal monthResearchExpense = decimal(expense, "monthResearchExpense");

        BigDecimal todayPeriodExpense = todaySellingExpense.add(todayAdminExpense)
                .add(todayFinanceExpense).add(todayResearchExpense);
        BigDecimal monthPeriodExpense = monthSellingExpense.add(monthAdminExpense)
                .add(monthFinanceExpense).add(monthResearchExpense);

        // ── 报损 / 报溢 / 盘点差异（只取已过账单据）──
        // 企业会计准则：报溢冲减管理费用；报损/盘亏计入管理费用（异常损失才走营业外支出）。
        // 净调整额 = 报损 − 报溢 − 盘点差异（盘点差异正数盘盈、负数盘亏）。
        Map<String, Object> inventoryGainLoss = safeMap(() -> dashboardMapper.sumInventoryGainLossSnapshot(
                tenantId, rangeStart, todayStart, tomorrowStart, monthStart));
        BigDecimal todayInventoryAdjustment = decimal(inventoryGainLoss, "todayDamage")
                .subtract(decimal(inventoryGainLoss, "todayOverflow"))
                .subtract(decimal(inventoryGainLoss, "todayTakeDiff"));
        BigDecimal monthInventoryAdjustment = decimal(inventoryGainLoss, "monthDamage")
                .subtract(decimal(inventoryGainLoss, "monthOverflow"))
                .subtract(decimal(inventoryGainLoss, "monthTakeDiff"));
        todayPeriodExpense = todayPeriodExpense.add(todayInventoryAdjustment);
        monthPeriodExpense = monthPeriodExpense.add(monthInventoryAdjustment);

        BigDecimal todayTaxSurcharge = decimal(expense, "todayTaxSurcharge");
        BigDecimal monthTaxSurcharge = decimal(expense, "monthTaxSurcharge");
        BigDecimal todayNonOperatingExpense = decimal(expense, "todayNonOperatingExpense");
        BigDecimal monthNonOperatingExpense = decimal(expense, "monthNonOperatingExpense");
        BigDecimal todayIncomeTax = decimal(expense, "todayIncomeTax");
        BigDecimal monthIncomeTax = decimal(expense, "monthIncomeTax");
        BigDecimal todayNonOperatingIncome = decimal(otherIncome, "todayNonOperatingIncome");
        BigDecimal monthNonOperatingIncome = decimal(otherIncome, "monthNonOperatingIncome");

        // ── 利润表逐级计算（《企业会计准则》口径）──
        // 营业利润   = 毛利 − 税金及附加 − 期间费用（销售/管理/研发/财务）
        // 利润总额   = 营业利润 + 营业外收入 − 营业外支出
        // 净利润     = 利润总额 − 所得税费用
        BigDecimal todayOperatingProfit = todayGrossProfit.subtract(todayTaxSurcharge)
                .subtract(todayPeriodExpense);
        BigDecimal monthOperatingProfit = monthGrossProfit.subtract(monthTaxSurcharge)
                .subtract(monthPeriodExpense);
        BigDecimal todayTotalProfit = todayOperatingProfit.add(todayNonOperatingIncome)
                .subtract(todayNonOperatingExpense);
        BigDecimal monthTotalProfit = monthOperatingProfit.add(monthNonOperatingIncome)
                .subtract(monthNonOperatingExpense);
        BigDecimal todayNetProfit = todayTotalProfit.subtract(todayIncomeTax);
        BigDecimal monthNetProfit = monthTotalProfit.subtract(monthIncomeTax);

        // 支出合计（管理口径）= 营业成本 + 期间费用 + 税金及附加 + 营业外支出 + 所得税费用
        // ⇒ 营业收入 + 营业外收入 − 支出合计 = 净利润，页面上的四个数可逐项勾稽。
        BigDecimal todayExpenseTotal = todayCost.add(todayPeriodExpense).add(todayTaxSurcharge)
                .add(todayNonOperatingExpense).add(todayIncomeTax);
        BigDecimal monthExpenseTotal = monthCost.add(monthPeriodExpense).add(monthTaxSurcharge)
                .add(monthNonOperatingExpense).add(monthIncomeTax);

        stats.put("todaySales", metric(todaySales, trendPct(todaySales, yesterdaySales)));
        stats.put("yesterdaySales", metric(yesterdaySales, NO_TREND));
        stats.put("todayPurchase", metric(todayPurchase, trendPct(todayPurchase, yesterdayPurchase)));
        stats.put("yesterdayPurchase", metric(yesterdayPurchase, NO_TREND));
        // 月度口径是经营汇总，只有财务权限可见（今日口径保留：移动端工作台的「今日销售额」在用）
        if (showFinancials) {
            stats.put("monthSales", metric(monthSales, NO_TREND));
            stats.put("monthPurchase", metric(monthPurchase, NO_TREND));
        }

        // ── pc-admin「实时数据」卡片 + KPI 指标条消费的扁平字段 ──
        // 整组财务字段（收入 / 支出 / 成本 / 费用 / 毛利 / 纯利）需要 finance:report:view：
        // 无权限时**不下发键**，前端据此隐藏整块并显示 `—`，而不是收到 0 被误读成"统计到了"。
        if (showFinancials) {
            stats.put("todayIncome", num(todaySales));
            stats.put("monthlyIncome", num(monthSales));
            stats.put("todayExpense", num(todayExpenseTotal));
            stats.put("monthlyExpense", num(monthExpenseTotal));
            // 兼容旧字段：todayProfit/monthlyProfit 自 2026-10-18 起语义为**毛利**
            //（此前直接取 gross_profit 列，页面却标成"营业利润"）。
            stats.put("todayProfit", num(todayGrossProfit));
            stats.put("monthlyProfit", num(monthGrossProfit));

            // 会计口径明细（前端卡片与后续报表按需取用）
            stats.put("todayCost", num(todayCost));
            stats.put("monthlyCost", num(monthCost));
            stats.put("todayGrossProfit", num(todayGrossProfit));
            stats.put("monthlyGrossProfit", num(monthGrossProfit));
            stats.put("todayPeriodExpense", num(todayPeriodExpense));
            stats.put("monthlyPeriodExpense", num(monthPeriodExpense));
            stats.put("todayTaxSurcharge", num(todayTaxSurcharge));
            stats.put("monthlyTaxSurcharge", num(monthTaxSurcharge));
            stats.put("todayNonOperatingIncome", num(todayNonOperatingIncome));
            stats.put("monthlyNonOperatingIncome", num(monthNonOperatingIncome));
            stats.put("todayNonOperatingExpense", num(todayNonOperatingExpense));
            stats.put("monthlyNonOperatingExpense", num(monthNonOperatingExpense));
            stats.put("todayOperatingProfit", num(todayOperatingProfit));
            stats.put("monthlyOperatingProfit", num(monthOperatingProfit));
            stats.put("todayTotalProfit", num(todayTotalProfit));
            stats.put("monthlyTotalProfit", num(monthTotalProfit));
            stats.put("todayIncomeTax", num(todayIncomeTax));
            stats.put("monthlyIncomeTax", num(monthIncomeTax));
            stats.put("todayNetProfit", num(todayNetProfit));
            stats.put("monthlyNetProfit", num(monthNetProfit));
        }

        // ── 其余 KPI 指标条字段（pc-admin 的 dashboardIndicators.apiField 逐个对得上）──
        stats.put("salesAmount", num(todaySales));          // 实销金额
        stats.put("orderAmount", num(safe(() -> dashboardMapper.sumSaleOrderAmount(tenantId, todayStart, tomorrowStart))));   // 实订金额
        stats.put("returnAmount", num(safe(() -> dashboardMapper.sumReturnAmount(tenantId, todayStart, tomorrowStart))));     // 退货金额
        stats.put("paymentAmount", num(safe(() -> dashboardMapper.sumReceiptAmount(tenantId, todayStart, tomorrowStart))));   // 回款金额
        stats.put("customerCount", count(tenantId, dashboardMapper::countCustomers));
        stats.put("pendingShip", count(tenantId, dashboardMapper::countPendingShip));
        stats.put("pendingReceive", count(tenantId, dashboardMapper::countPendingReceive));

        // ── 待审批 / 库存预警（沿用既有实现，形状不变）──
        try {
            int salePending = saleOrderMapper.countPendingApproval(tenantId);
            stats.put("pendingApprovals", Map.of(
                    "value", salePending,
                    "trendType", salePending > 0 ? "warn" : "safe"));
            stats.put("pendingApproval", salePending);
        } catch (Exception e) {
            log.warn("查询待审批数据失败", e);
            stats.put("pendingApprovals", Map.of("value", 0, "trendType", "safe"));
            stats.put("pendingApproval", 0);
        }

        try {
            int alertCount = (int) stockService.countStockAlerts();
            stats.put("stockAlerts", Map.of(
                    "value", alertCount,
                    "trend", 0,
                    "trendType", alertCount > 0 ? "warn" : "safe"));
            stats.put("stockAlert", alertCount);
        } catch (Exception e) {
            log.warn("查询库存预警失败", e);
            stats.put("stockAlerts", Map.of("value", 0, "trend", 0, "trendType", "safe"));
            stats.put("stockAlert", 0);
        }

        // 写缓存：深拷贝顶层即可，内层 Map 只读；顺带清理过期键，避免租户切换后无限增长
        STATS_CACHE.put(cacheKey, new CachedStats(new LinkedHashMap<>(stats), System.currentTimeMillis()));
        if (STATS_CACHE.size() > 200) {
            long expireBefore = System.currentTimeMillis() - STATS_CACHE_TTL_MS;
            STATS_CACHE.entrySet().removeIf(entry -> entry.getValue().cachedAt() < expireBefore);
        }
        return Result.ok(stats);
    }

    // ══════════════════════ 趋势 ══════════════════════

    /**
     * 销售 / 采购 / 毛利 的按日趋势。
     *
     * @param days 天数（含今天），默认 7，钳在 1..92 —— pc-admin 的「本月/本周/本季度」切换
     *             通过它表达，不再各自在浏览器里造一条全 0 的日期轴。
     */
    @GetMapping("/trend")
    @Operation(summary = "获取销售趋势图数据")
    public Result<Map<String, Object>> getTrend(
            @Parameter(description = "天数（含今天），1~92，默认 7") @RequestParam(required = false) Integer days) {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        int span = days == null ? 7 : Math.max(1, Math.min(92, days));

        LocalDate today = LocalDate.now();
        LocalDate from = today.minusDays(span - 1L);
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = today.plusDays(1).atStartOfDay();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd");

        List<String> categories = new ArrayList<>(span);
        for (int i = 0; i < span; i++) {
            categories.add(from.plusDays(i).format(fmt));
        }

        // 三条曲线（销售额 / 采购额 / 毛利）都是经营汇总：无财务权限时不查询、不下发数据，
        // 只回日期轴空壳，避免接口被直接调用时仍能拿到全租户营业额与毛利。
        if (!canViewFinancials()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("days", span);
            empty.put("categories", categories);
            empty.put("series", List.of());
            return Result.ok(empty);
        }

        // 销售额与毛利同源同谓词 ⇒ 1 次查询返回两列（此前是两次独立扫描）；
        // 采购额是另一张表，仍需单独一次。合计 3 次 → 2 次。
        List<Map<String, Object>> salesAndProfit =
                safeList(() -> dashboardMapper.selectDailySalesAndProfit(tenantId, start, end));
        List<BigDecimal> sales = fillDaily(categories, from, salesAndProfit, fmt, "amount");
        List<BigDecimal> profit = fillDaily(categories, from, salesAndProfit, fmt, "profit");
        List<BigDecimal> purchase = fillDaily(categories, from, safeList(() -> dashboardMapper.selectDailyPurchase(tenantId, start, end)), fmt);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", span);
        result.put("categories", categories);
        result.put("series", List.of(
                series("销售额", sales),
                series("采购额", purchase),
                series("毛利", profit)));
        return Result.ok(result);
    }

    // ══════════════════════ 排行（分析能力） ══════════════════════

    /**
     * 销售排行：商品 / 客户 / 员工三个维度。
     *
     * <p>数据源与 KPI 同源（{@code erp_sale_outbound} + 明细），保证「销售额 KPI」与
     * 「商品排行合计」能对上账 —— 两个来源的排行在业务上没法解释。</p>
     *
     * @param type  product | customer | employee（默认 product）
     * @param range today | month（默认 month；另接受 week / quarter / year 便于扩展）
     * @param limit 条数，1~50，默认 10
     */
    @GetMapping("/rankings")
    @Operation(summary = "销售排行（商品/客户/员工）")
    public Result<Map<String, Object>> getRankings(
            @Parameter(description = "维度：product | customer | employee") @RequestParam(required = false) String type,
            @Parameter(description = "区间：today | month") @RequestParam(required = false) String range,
            @Parameter(description = "条数 1~50，默认 10") @RequestParam(required = false) Integer limit) {
        Long tenantId = SecurityUtils.getCurrentTenantId();

        String dimension = (type == null || type.isBlank()) ? "product" : type.trim().toLowerCase();
        if (!Set.of("product", "customer", "employee").contains(dimension)) {
            return Result.fail("不支持的排行维度：" + type + "（可选 product / customer / employee）");
        }
        String rangeKey = (range == null || range.isBlank()) ? "month" : range.trim().toLowerCase();
        int topN = limit == null ? 10 : Math.max(1, Math.min(50, limit));

        LocalDate today = LocalDate.now();
        LocalDate from = switch (rangeKey) {
            case "today" -> today;
            case "week" -> today.minusDays(6);
            case "quarter" -> today.withDayOfMonth(1).minusMonths(2);
            case "year" -> today.withDayOfYear(1);
            default -> today.withDayOfMonth(1);
        };
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = today.plusDays(1).atStartOfDay();

        // 三个榜都是「区间销售额」汇总（含全租户客户/商品/员工维度），属经营数据；
        // 无财务权限时返回空榜，防止绕过前端直接调接口拿营业额。
        if (!canViewFinancials()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("type", dimension);
            empty.put("range", rangeKey);
            empty.put("fromDate", from.toString());
            empty.put("toDate", today.toString());
            empty.put("total", 0);
            empty.put("items", List.of());
            return Result.ok(empty);
        }

        List<Map<String, Object>> rows = switch (dimension) {
            case "customer" -> safeList(() -> dashboardMapper.rankCustomers(tenantId, start, end, topN));
            case "employee" -> safeList(() -> dashboardMapper.rankEmployees(tenantId, start, end, topN));
            default -> safeList(() -> dashboardMapper.rankProducts(tenantId, start, end, topN));
        };

        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.get("id"));
            item.put("code", row.get("code"));
            item.put("name", row.get("name"));
            item.put("amount", row.get("amount") == null ? 0 : ((BigDecimal) row.get("amount")).doubleValue());
            if (row.get("quantity") != null) {
                item.put("quantity", ((BigDecimal) row.get("quantity")).doubleValue());
            }
            if (row.get("orders") != null) {
                item.put("orders", ((Number) row.get("orders")).longValue());
            }
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", dimension);
        result.put("range", rangeKey);
        result.put("fromDate", from.toString());
        result.put("toDate", today.toString());
        result.put("total", items.stream()
                .mapToDouble(i -> ((Number) i.get("amount")).doubleValue()).sum());
        result.put("items", items);
        return Result.ok(result);
    }

    // ══════════════════════ 待办 / 预警 ══════════════════════

    /** 待办事项（待审批销售订单 + 库存预警）。 */
    @GetMapping("/todos")
    @Operation(summary = "获取待办事项列表")
    public Result<List<Map<String, Object>>> getTodos() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        List<Map<String, Object>> todos = new ArrayList<>();

        try {
            for (var order : saleOrderMapper.selectPendingOrders(tenantId)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", order.getId());
                item.put("title", "销售订单 " + order.getOrderNo() + " 待审批");
                item.put("time", "待审批");
                item.put("type", "approval");
                todos.add(item);
            }
        } catch (Exception e) {
            log.warn("查询待审批销售订单失败", e);
        }

        try {
            for (var alert : stockService.checkStockAlert()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", alert.getProductId());
                item.put("title", "库存预警：" + alert.getProductName() + " 库存不足（当前:" + alert.getAvailableQuantity() + "）");
                item.put("time", "实时");
                item.put("type", "alert");
                todos.add(item);
            }
        } catch (Exception e) {
            log.warn("查询库存预警失败", e);
        }

        return Result.ok(todos);
    }

    /** 库存预警列表。 */
    @GetMapping("/alerts")
    @Operation(summary = "获取库存预警列表")
    public Result<List<Map<String, Object>>> getAlerts() {
        List<Map<String, Object>> alerts = new ArrayList<>();
        try {
            for (var alert : stockService.checkStockAlert()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", alert.getId());
                item.put("code", alert.getProductCode());
                item.put("name", alert.getProductName());
                item.put("current", alert.getAvailableQuantity());
                item.put("safe", alert.getSafetyStock() != null ? alert.getSafetyStock() : 0);
                BigDecimal half = alert.getSafetyStock() != null
                        ? alert.getSafetyStock().multiply(new BigDecimal("0.5")) : new BigDecimal("10");
                item.put("level", alert.getAvailableQuantity() != null
                        && alert.getAvailableQuantity().compareTo(half) <= 0 ? "high" : "low");
                alerts.add(item);
            }
        } catch (Exception e) {
            log.warn("查询库存预警列表失败", e);
        }
        return Result.ok(alerts);
    }

    // ══════════════════════ 内部工具 ══════════════════════

    /** 当前登录用户是否有权查看工作台的经营 / 财务汇总数据。 */
    private boolean canViewFinancials() {
        return SecurityUtils.hasPermission(FINANCIAL_VIEW_PERMISSION);
    }

    /** 12 个月度 KPI 里任何一个查询失败都不能让整个工作台 500 —— 记 warn、该项记 0。 */
    private BigDecimal safe(java.util.function.Supplier<BigDecimal> query) {
        try {
            BigDecimal v = query.get();
            return v == null ? BigDecimal.ZERO : v;
        } catch (Exception e) {
            log.warn("工作台聚合查询失败，本项按 0 计", e);
            return BigDecimal.ZERO;
        }
    }

    /**
     * 条件聚合快照（多值一次的查询）——失败按空 Map 计，由 {@link #decimal} 逐项回落 0，
     * 保证工作台不会因为一个聚合失败就整体 500。
     */
    private Map<String, Object> safeMap(java.util.function.Supplier<Map<String, Object>> query) {
        try {
            Map<String, Object> v = query.get();
            return v == null ? Map.of() : v;
        } catch (Exception e) {
            log.warn("工作台聚合快照查询失败，本组指标按 0 计", e);
            return Map.of();
        }
    }

    /**
     * 从条件聚合快照里取一项，做类型兜底。
     *
     * <p>注意 {@code COALESCE(..., 0)} 在 PG 里返回 numeric，JDBC 会给 {@code BigDecimal}；
     * 但仍兼容其它 Number 实现，避免换驱动/改 SQL 时在这里 ClassCastException ——
     * 工作台指标不值得为此 500。</p>
     */
    private BigDecimal decimal(Map<String, Object> snapshot, String key) {
        Object v = snapshot.get(key);
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        if (v instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        return BigDecimal.ZERO;
    }

    private long count(Long tenantId, java.util.function.ToLongFunction<Long> query) {
        try {
            return query.applyAsLong(tenantId);
        } catch (Exception e) {
            log.warn("工作台计数查询失败，本项按 0 计", e);
            return 0L;
        }
    }

    private List<Map<String, Object>> safeList(java.util.function.Supplier<List<Map<String, Object>>> query) {
        try {
            List<Map<String, Object>> v = query.get();
            return v == null ? List.of() : v;
        } catch (Exception e) {
            log.warn("工作台趋势/排行查询失败，本项按空计", e);
            return List.of();
        }
    }

    /** 把「按日聚合」的结果铺成与 categories 等长的序列，缺失日补 0。 */
    private List<BigDecimal> fillDaily(List<String> categories, LocalDate from,
                                       List<Map<String, Object>> rows, DateTimeFormatter fmt) {
        return fillDaily(categories, from, rows, fmt, "amount");
    }

    /**
     * 同 {@link #fillDaily(List, LocalDate, List, DateTimeFormatter)}，但取指定列。
     *
     * <p>合并趋势查询后一行里同时带 {@code amount} 与 {@code profit} 两列，需要各取各的。</p>
     */
    private List<BigDecimal> fillDaily(List<String> categories, LocalDate from,
                                       List<Map<String, Object>> rows, DateTimeFormatter fmt, String valueKey) {
        List<BigDecimal> data = new ArrayList<>(Collections.nCopies(categories.size(), BigDecimal.ZERO));
        for (Map<String, Object> row : rows) {
            Object day = row.get("day");
            if (day == null) {
                continue;
            }
            LocalDate d = toLocalDate(day);
            if (d == null) {
                continue;
            }
            long idx = d.toEpochDay() - from.toEpochDay();
            if (idx >= 0 && idx < categories.size()) {
                // 用 decimal() 而不是直接 (BigDecimal) 强转：JDBC 给回来的可能是别的 Number 实现，
                // 强转一旦失配就是 ClassCastException ⇒ 整个趋势接口 500
                data.set((int) idx, decimal(row, valueKey));
            }
            // 落在窗口外的行直接忽略（SQL 已限定区间，这里只是双保险）
        }
        return data;
    }

    /**
     * 把 JDBC 的日期列转成 {@link LocalDate}。
     *
     * <p>PG 的 {@code DATE(...)} 通常映射成 {@link java.sql.Date}，但换成别的驱动/类型时可能是
     * {@link java.time.LocalDateTime} 或 {@link java.sql.Timestamp} —— 直接
     * {@code LocalDate.parse(toString())} 会在 {@code "2026-10-02 00:00:00"} 上抛异常。
     * 这里逐个类型兜住，兜不住就返回 null（该点按 0 计，不让整个趋势图 500）。</p>
     */
    private LocalDate toLocalDate(Object day) {
        if (day == null) {
            return null;
        }
        if (day instanceof java.sql.Date sd) {
            return sd.toLocalDate();
        }
        if (day instanceof LocalDate ld) {
            return ld;
        }
        if (day instanceof LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        if (day instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toLocalDate();
        }
        String s = day.toString().trim();
        try {
            return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
        } catch (Exception e) {
            log.warn("工作台趋势：无法解析日期值 {}", day);
            return null;
        }
    }

    private Map<String, Object> series(String name, List<BigDecimal> data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("data", data.stream().map(BigDecimal::doubleValue).toList());
        return m;
    }

    /** 环比百分比：昨日为 0 时返回 {@link #NO_TREND}（不编造"增长 0%"）。 */
    private double trendPct(BigDecimal current, BigDecimal previous) {
        if (previous == null || previous.compareTo(BigDecimal.ZERO) == 0) {
            return NO_TREND;
        }
        return current.subtract(previous)
                .divide(previous, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .setScale(1, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private Map<String, Object> metric(BigDecimal value, double trend) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", num(value));
        m.put("trend", trend);
        m.put("trendType", trend >= 0 ? "up" : "down");
        return m;
    }

    private double num(BigDecimal v) {
        return v == null ? 0.0 : v.doubleValue();
    }
}
