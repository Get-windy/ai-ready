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

    private final DashboardMapper dashboardMapper;
    private final SaleOrderMapper saleOrderMapper;
    private final StockService stockService;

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

        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime tomorrowStart = today.plusDays(1).atStartOfDay();
        LocalDateTime yesterdayStart = today.minusDays(1).atStartOfDay();
        LocalDateTime monthStart = today.withDayOfMonth(1).atStartOfDay();

        // ── 销售（发货口径：erp_sale_outbound + 明细 line_amount）──
        BigDecimal todaySales = safe(() -> dashboardMapper.sumSalesAmount(tenantId, todayStart, tomorrowStart));
        BigDecimal yesterdaySales = safe(() -> dashboardMapper.sumSalesAmount(tenantId, yesterdayStart, todayStart));
        BigDecimal monthSales = safe(() -> dashboardMapper.sumSalesAmount(tenantId, monthStart, tomorrowStart));

        // ── 采购（订单口径：erp_purchase_order.total_amount，与采购分析页一致）──
        BigDecimal todayPurchase = safe(() -> dashboardMapper.sumPurchaseAmount(tenantId, todayStart, tomorrowStart));
        BigDecimal yesterdayPurchase = safe(() -> dashboardMapper.sumPurchaseAmount(tenantId, yesterdayStart, todayStart));
        BigDecimal monthPurchase = safe(() -> dashboardMapper.sumPurchaseAmount(tenantId, monthStart, tomorrowStart));

        // ── 毛利（出库明细 gross_profit 合计；收入与毛利同源才可比）──
        BigDecimal todayProfit = safe(() -> dashboardMapper.sumSalesGrossProfit(tenantId, todayStart, tomorrowStart));
        BigDecimal monthProfit = safe(() -> dashboardMapper.sumSalesGrossProfit(tenantId, monthStart, tomorrowStart));

        stats.put("todaySales", metric(todaySales, trendPct(todaySales, yesterdaySales)));
        stats.put("yesterdaySales", metric(yesterdaySales, NO_TREND));
        stats.put("monthSales", metric(monthSales, NO_TREND));
        stats.put("todayPurchase", metric(todayPurchase, trendPct(todayPurchase, yesterdayPurchase)));
        stats.put("yesterdayPurchase", metric(yesterdayPurchase, NO_TREND));
        stats.put("monthPurchase", metric(monthPurchase, NO_TREND));

        // ── pc-admin「实时数据」卡片 + KPI 指标条消费的扁平字段 ──
        stats.put("todayIncome", num(todaySales));
        stats.put("monthlyIncome", num(monthSales));
        stats.put("todayExpense", num(todayPurchase));
        stats.put("monthlyExpense", num(monthPurchase));
        stats.put("todayProfit", num(todayProfit));
        stats.put("monthlyProfit", num(monthProfit));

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
            int alertCount = stockService.checkStockAlert().size();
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

        List<BigDecimal> sales = fillDaily(categories, from, safeList(() -> dashboardMapper.selectDailySales(tenantId, start, end)), fmt);
        List<BigDecimal> purchase = fillDaily(categories, from, safeList(() -> dashboardMapper.selectDailyPurchase(tenantId, start, end)), fmt);
        List<BigDecimal> profit = fillDaily(categories, from, safeList(() -> dashboardMapper.selectDailyGrossProfit(tenantId, start, end)), fmt);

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
                Object amount = row.get("amount");
                data.set((int) idx, amount == null ? BigDecimal.ZERO : (BigDecimal) amount);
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
