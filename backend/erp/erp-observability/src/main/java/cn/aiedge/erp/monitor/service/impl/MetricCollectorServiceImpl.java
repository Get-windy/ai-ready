package cn.aiedge.erp.monitor.service.impl;

import cn.aiedge.erp.monitor.entity.BusinessMetric;
import cn.aiedge.erp.monitor.enums.MetricStatus;
import cn.aiedge.erp.monitor.enums.MetricType;
import cn.aiedge.erp.monitor.mapper.MonitorBusinessMetricMapper;
import cn.aiedge.erp.monitor.service.MetricCollectorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 指标采集服务实现
 *
 * <p><b>2026-10-01 修复</b>：订单/库存/用户/销售/采购五类指标此前**全部是
 * {@code generateRandomValue(...)} 造的随机数**（当时仅财务指标已是真实取数），
 * 导致巡观测看板展示的经营数据与实际业务毫无关系，会误导经营决策。现全部改为按真实表取数。</p>
 *
 * <p>取数统一口径：所有业务表 SQL 强制带 {@code tenant_id = ?} 与 {@code deleted = 0}
 * （系统表 {@code sys_login_log} 无 deleted 列，仅按租户过滤）；「今日/本月/本年」的时间边界
 * 一律由入参 {@code statTime} 推导，不再调用 {@code LocalDateTime.now()}，便于回补历史数据与测试。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MetricCollectorServiceImpl implements MetricCollectorService {

    private final MonitorBusinessMetricMapper businessMetricMapper;
    /** 用于各业务指标的**真实取数**（本模块只依赖 core-base，故直查业务表；同模块 MetricsCalculationServiceImpl 亦是此做法）。 */
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    /**
     * 订单指标（源表 {@code erp_sale_order}，status：0=草稿 1=待审核 2=待发货 3=部分发货
     * 4=发货完成 5=交易完成 6=已取消）。
     *
     * <p>口径说明：</p>
     * <ul>
     *   <li>「今日」按 {@code order_date}（下单日期）当天，而非 create_time —— 业务上按单据日期统计更贴近看板语义；</li>
     *   <li>今日订单数/金额**不过滤已取消**：与取消率（分子取今日 status=6、分母取今日全部单）保持同口径，避免看板数字互相对不上；</li>
     *   <li>待处理订单 = 待审核(1)/待发货(2)/部分发货(3)，即「未完成且未取消」的在途单；</li>
     *   <li>已完成订单 = 交易完成(5)，为全量累计值（看板语义为累计已完成单数）；</li>
     *   <li>环比 = (今日 − 昨日) ÷ 昨日 × 100，昨日为 0 时无法计算，按 0 处理（见 {@link #chainRatio}）。</li>
     * </ul>
     */
    @Override
    public List<BusinessMetric> collectOrderMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        LocalDate today = statTime.toLocalDate();
        LocalDate yesterday = today.minusDays(1);

        // 今日订单数 / 金额
        BigDecimal todayCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, today);
        BigDecimal todayAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, today);
        // 昨日订单数 / 金额（仅用于环比）
        BigDecimal yesterdayCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, yesterday);
        BigDecimal yesterdayAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, yesterday);
        // 待处理订单数（在途：待审核/待发货/部分发货）
        BigDecimal pendingCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND status IN (1, 2, 3)", tenantId);
        // 已完成订单数（累计）
        BigDecimal completedCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND status = 5", tenantId);
        // 今日取消订单数（取消率的分子，同时供业务指标服务组装 cancelledCount）
        BigDecimal todayCancelledCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND status = 6 AND order_date::date = ?", tenantId, today);

        // 今日取消率(%)：分母为今日全部订单，为 0 时置 0
        BigDecimal cancelRate = todayCount.signum() == 0
                ? BigDecimal.ZERO
                : todayCancelledCount.multiply(BigDecimal.valueOf(100))
                        .divide(todayCount, 2, RoundingMode.HALF_UP);
        // 今日客单价：分母为今日订单数，为 0 时置 0
        BigDecimal avgAmount = todayCount.signum() == 0
                ? BigDecimal.ZERO
                : todayAmount.divide(todayCount, 2, RoundingMode.HALF_UP);

        metrics.add(createMetric(tenantId, "order_today_count", "今日订单数",
                MetricType.ORDER.getCode(), todayCount, "笔", "realtime", statTime,
                "erp_sale_order.order_date=当日 COUNT(*)"));
        metrics.add(createMetric(tenantId, "order_today_amount", "今日订单金额",
                MetricType.ORDER.getCode(), todayAmount, "元", "realtime", statTime,
                "erp_sale_order.total_amount 当日 SUM"));
        metrics.add(createMetric(tenantId, "order_pending_count", "待处理订单数",
                MetricType.ORDER.getCode(), pendingCount, "笔", "realtime", statTime,
                "erp_sale_order.status IN(1,2,3) COUNT(*)"));
        metrics.add(createMetric(tenantId, "order_completed_count", "已完成订单数",
                MetricType.ORDER.getCode(), completedCount, "笔", "realtime", statTime,
                "erp_sale_order.status=5 COUNT(*)"));
        metrics.add(createMetric(tenantId, "order_today_cancelled_count", "今日取消订单数",
                MetricType.ORDER.getCode(), todayCancelledCount, "笔", "realtime", statTime,
                "erp_sale_order.status=6 且 order_date=当日 COUNT(*)"));
        metrics.add(createMetric(tenantId, "order_cancel_rate", "订单取消率",
                MetricType.ORDER.getCode(), cancelRate, "%", "realtime", statTime,
                "erp_sale_order 当日取消数/当日总数*100"));
        metrics.add(createMetric(tenantId, "order_avg_amount", "平均订单金额",
                MetricType.ORDER.getCode(), avgAmount, "元", "realtime", statTime,
                "erp_sale_order 当日总额/当日单数"));
        metrics.add(createMetric(tenantId, "order_today_count_chain_ratio", "今日订单数环比",
                MetricType.ORDER.getCode(), chainRatio(todayCount, yesterdayCount), "%", "realtime", statTime,
                "erp_sale_order 当日单数 环比(今日-昨日)/昨日*100"));
        metrics.add(createMetric(tenantId, "order_today_amount_chain_ratio", "今日订单金额环比",
                MetricType.ORDER.getCode(), chainRatio(todayAmount, yesterdayAmount), "%", "realtime", statTime,
                "erp_sale_order 当日金额 环比(今日-昨日)/昨日*100"));

        return metrics;
    }

    /**
     * 库存指标（源表 {@code erp_stock}）。
     *
     * <p>口径说明：</p>
     * <ul>
     *   <li>库存总量 = SUM(quantity)，库存总价值 = SUM(quantity × unit_price)（库存表自带单价列，
     *       不关联商品成本价，避免与业务系统的成本口径打架）；</li>
     *   <li>低库存 = available_quantity ≤ COALESCE(safety_stock, min_stock, 0) 且安全/最低库存 > 0，
     *       **未设安全库存的商品不计入**（否则会把「没配阈值」误报成低库存）；</li>
     *   <li>缺货 = available_quantity ≤ 0；可用量为 NULL 时按 0 计（保守认为无货）；</li>
     *   <li>库存周转率(次/年) = 本年销货成本 ÷ 期末库存金额，其中销货成本取
     *       {@code erp_sale_outbound_item.cost_amount}（出库单已带成本金额），
     *       期末库存金额取当前库存总价值；分母为 0 时置 0。</li>
     * </ul>
     */
    @Override
    public List<BusinessMetric> collectInventoryMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        int year = statTime.getYear();

        BigDecimal totalQuantity = queryDecimal(
                "SELECT COALESCE(SUM(quantity), 0) FROM erp_stock " +
                "WHERE deleted = 0 AND tenant_id = ?", tenantId);
        BigDecimal totalValue = queryDecimal(
                "SELECT COALESCE(SUM(quantity * COALESCE(unit_price, 0)), 0) FROM erp_stock " +
                "WHERE deleted = 0 AND tenant_id = ?", tenantId);
        BigDecimal skuCount = queryCount(
                "SELECT COUNT(DISTINCT product_id) FROM erp_stock " +
                "WHERE deleted = 0 AND tenant_id = ?", tenantId);
        // 低库存：仅统计已配置安全库存（safety_stock 或 min_stock > 0）且可用量已达阈值的记录
        BigDecimal lowStockCount = queryCount(
                "SELECT COUNT(*) FROM erp_stock " +
                "WHERE deleted = 0 AND tenant_id = ? " +
                "  AND COALESCE(available_quantity, 0) <= COALESCE(safety_stock, min_stock, 0) " +
                "  AND COALESCE(safety_stock, min_stock, 0) > 0", tenantId);
        BigDecimal outOfStockCount = queryCount(
                "SELECT COUNT(*) FROM erp_stock " +
                "WHERE deleted = 0 AND tenant_id = ? AND COALESCE(available_quantity, 0) <= 0", tenantId);
        // 本年销货成本：出库明细的成本金额合计（出库单主表过滤租户/未删除，明细表过滤未删除）
        BigDecimal yearCost = queryDecimal(
                "SELECT COALESCE(SUM(i.cost_amount), 0) " +
                "FROM erp_sale_outbound_item i " +
                "JOIN erp_sale_outbound o ON o.id = i.outbound_id " +
                "WHERE i.deleted = 0 AND o.deleted = 0 AND o.tenant_id = ? " +
                "  AND EXTRACT(YEAR FROM o.outbound_date) = ?", tenantId, year);
        BigDecimal turnoverRate = totalValue.signum() == 0
                ? BigDecimal.ZERO
                : yearCost.divide(totalValue, 2, RoundingMode.HALF_UP);

        metrics.add(createMetric(tenantId, "inventory_total_quantity", "库存总量",
                MetricType.INVENTORY.getCode(), totalQuantity, "件", "realtime", statTime,
                "erp_stock.quantity SUM"));
        metrics.add(createMetric(tenantId, "inventory_total_value", "库存总价值",
                MetricType.INVENTORY.getCode(), totalValue, "元", "realtime", statTime,
                "erp_stock.quantity*unit_price SUM"));
        metrics.add(createMetric(tenantId, "inventory_sku_count", "SKU数量",
                MetricType.INVENTORY.getCode(), skuCount, "个", "realtime", statTime,
                "erp_stock.product_id COUNT(DISTINCT)"));
        metrics.add(createMetric(tenantId, "inventory_low_stock_count", "低库存商品数",
                MetricType.INVENTORY.getCode(), lowStockCount, "个", "realtime", statTime,
                "erp_stock.available_quantity<=COALESCE(safety_stock,min_stock,0) 且阈值>0"));
        metrics.add(createMetric(tenantId, "inventory_out_of_stock_count", "缺货商品数",
                MetricType.INVENTORY.getCode(), outOfStockCount, "个", "realtime", statTime,
                "erp_stock.available_quantity<=0"));
        metrics.add(createMetric(tenantId, "inventory_turnover_rate", "库存周转率",
                MetricType.INVENTORY.getCode(), turnoverRate, "次/年", "realtime", statTime,
                "erp_sale_outbound_item.cost_amount 本年/erp_stock 库存价值"));

        return metrics;
    }

    /**
     * 用户指标（源表 {@code sys_user} / {@code sys_login_log}）。
     *
     * <p>口径说明：</p>
     * <ul>
     *   <li>用户总数 = sys_user 未删除(tenant_id 过滤)，**不按 status 过滤**：看板要的是「有多少账号」，
     *       停用账号也应计入（活跃率的分母同理）；</li>
     *   <li>今日活跃 = sys_login_log 中今日登录成功(login_result = 0)的去重用户数。
     *       语义已核实：{@code SysLoginLogServiceImpl} 写入时 {@code loginResult == 0 ? "成功" : "失败"}，
     *       且现网数据只有 0/1、无 NULL，故按 login_result = 0 过滤，避免把登录失败也当成活跃；</li>
     *   <li>在线用户数 = 最近 30 分钟内登录成功的去重用户数，是**近似口径**（真实在线应取
     *       Sa-Token 会话，系统无会话表，故用登录日志近似）；</li>
     *   <li>日活跃率 = 今日活跃 ÷ 用户总数 × 100，分母为 0 时置 0；</li>
     *   <li>新增/活跃环比 = (今日 − 昨日) ÷ 昨日 × 100，昨日为 0 时按 0 处理。</li>
     * </ul>
     */
    @Override
    public List<BusinessMetric> collectUserMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        LocalDate today = statTime.toLocalDate();
        LocalDate yesterday = today.minusDays(1);

        BigDecimal totalCount = queryCount(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND tenant_id = ?", tenantId);
        BigDecimal newToday = queryCount(
                "SELECT COUNT(*) FROM sys_user " +
                "WHERE deleted = 0 AND tenant_id = ? AND create_time::date = ?", tenantId, today);
        BigDecimal newYesterday = queryCount(
                "SELECT COUNT(*) FROM sys_user " +
                "WHERE deleted = 0 AND tenant_id = ? AND create_time::date = ?", tenantId, yesterday);
        // sys_login_log 无 deleted 列，只按租户 + 日期过滤
        BigDecimal activeToday = queryCount(
                "SELECT COUNT(DISTINCT user_id) FROM sys_login_log " +
                "WHERE tenant_id = ? AND login_time::date = ? AND login_result = 0", tenantId, today);
        BigDecimal activeYesterday = queryCount(
                "SELECT COUNT(DISTINCT user_id) FROM sys_login_log " +
                "WHERE tenant_id = ? AND login_time::date = ? AND login_result = 0", tenantId, yesterday);
        // 在线数近似口径：近 30 分钟内有成功登录的去重用户（真实在线需 Sa-Token 会话支撑）
        BigDecimal onlineCount = queryCount(
                "SELECT COUNT(DISTINCT user_id) FROM sys_login_log " +
                "WHERE tenant_id = ? AND login_result = 0 " +
                "  AND login_time >= NOW() - INTERVAL '30 minutes'", tenantId);

        BigDecimal dailyActiveRate = totalCount.signum() == 0
                ? BigDecimal.ZERO
                : activeToday.multiply(BigDecimal.valueOf(100))
                        .divide(totalCount, 2, RoundingMode.HALF_UP);

        metrics.add(createMetric(tenantId, "user_total_count", "用户总数",
                MetricType.USER.getCode(), totalCount, "人", "realtime", statTime,
                "sys_user COUNT(*)"));
        metrics.add(createMetric(tenantId, "user_new_today", "今日新增用户",
                MetricType.USER.getCode(), newToday, "人", "realtime", statTime,
                "sys_user.create_time=当日 COUNT(*)"));
        metrics.add(createMetric(tenantId, "user_active_today", "今日活跃用户",
                MetricType.USER.getCode(), activeToday, "人", "realtime", statTime,
                "sys_login_log.login_time=当日 且 login_result=0 COUNT(DISTINCT user_id)"));
        metrics.add(createMetric(tenantId, "user_online_count", "在线用户数",
                MetricType.USER.getCode(), onlineCount, "人", "realtime", statTime,
                "sys_login_log.login_time>=NOW()-30min COUNT(DISTINCT user_id)"));
        metrics.add(createMetric(tenantId, "user_daily_active_rate", "用户日活跃率",
                MetricType.USER.getCode(), dailyActiveRate, "%", "realtime", statTime,
                "sys_login_log 当日活跃/sys_user 总数*100"));
        metrics.add(createMetric(tenantId, "user_new_today_chain_ratio", "今日新增用户环比",
                MetricType.USER.getCode(), chainRatio(newToday, newYesterday), "%", "realtime", statTime,
                "sys_user 当日新增 环比(今日-昨日)/昨日*100"));
        metrics.add(createMetric(tenantId, "user_active_today_chain_ratio", "今日活跃用户环比",
                MetricType.USER.getCode(), chainRatio(activeToday, activeYesterday), "%", "realtime", statTime,
                "sys_login_log 当日活跃 环比(今日-昨日)/昨日*100"));

        return metrics;
    }

    /**
     * 销售指标（源表 {@code erp_sale_order}）。
     *
     * <p>口径说明：</p>
     * <ul>
     *   <li>今日/本月/本年销售额 = 对应时间范围内 {@code SUM(total_amount)}，**未按 status 过滤**，
     *       与订单指标保持同口径（净销售额是否需剔除已取消/未完成单，需业务确认，见类注释留痕）；</li>
     *   <li>本月按 {@code date_trunc('month', order_date)} 与 statTime 所在月比较，不依赖 CURRENT_DATE；</li>
     *   <li>客单价 = 今日金额 ÷ 今日单数，分母为 0 时置 0；</li>
     *   <li><b>sales_target_completion（销售目标完成率）已下线</b>：全仓不存在销售目标表，
     *       无法真实计算，故删除该指标，不再用 0 或随机数冒充；待销售目标表落地后再恢复。</li>
     * </ul>
     */
    @Override
    public List<BusinessMetric> collectSalesMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        LocalDate today = statTime.toLocalDate();
        int year = statTime.getYear();

        BigDecimal todayAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, today);
        BigDecimal todayCount = queryCount(
                "SELECT COUNT(*) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, today);
        BigDecimal monthAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? " +
                "  AND date_trunc('month', order_date) = date_trunc('month', ?::timestamp)", tenantId, statTime);
        BigDecimal yearAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_sale_order " +
                "WHERE deleted = 0 AND tenant_id = ? " +
                "  AND EXTRACT(YEAR FROM order_date) = ?", tenantId, year);
        BigDecimal avgOrderValue = todayCount.signum() == 0
                ? BigDecimal.ZERO
                : todayAmount.divide(todayCount, 2, RoundingMode.HALF_UP);

        metrics.add(createMetric(tenantId, "sales_today_amount", "今日销售额",
                MetricType.SALES.getCode(), todayAmount, "元", "realtime", statTime,
                "erp_sale_order.total_amount 当日 SUM"));
        metrics.add(createMetric(tenantId, "sales_month_amount", "本月销售额",
                MetricType.SALES.getCode(), monthAmount, "元", "realtime", statTime,
                "erp_sale_order.total_amount 本月 SUM"));
        metrics.add(createMetric(tenantId, "sales_year_amount", "本年销售额",
                MetricType.SALES.getCode(), yearAmount, "元", "realtime", statTime,
                "erp_sale_order.total_amount 本年 SUM"));
        metrics.add(createMetric(tenantId, "sales_avg_order_value", "客单价",
                MetricType.SALES.getCode(), avgOrderValue, "元", "realtime", statTime,
                "erp_sale_order 当日总额/当日单数"));

        return metrics;
    }

    /**
     * 采购指标（源表 {@code erp_purchase_order}，status：0=草稿 1=待审批 2=已审批 3=已下达
     * 4=执行中 5=部分入库 6=已完成 7=已取消）。
     *
     * <p>口径说明：</p>
     * <ul>
     *   <li>今日/本月采购金额 = 对应时间范围内 {@code SUM(total_amount)}；</li>
     *   <li>待入库采购单数 = 已审批(2)/已下达(3)/执行中(4)/部分入库(5)，即「已进入履约、尚未入库完成」的在途单。</li>
     * </ul>
     */
    @Override
    public List<BusinessMetric> collectPurchaseMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        LocalDate today = statTime.toLocalDate();

        BigDecimal todayAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_purchase_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND order_date::date = ?", tenantId, today);
        BigDecimal monthAmount = queryDecimal(
                "SELECT COALESCE(SUM(total_amount), 0) FROM erp_purchase_order " +
                "WHERE deleted = 0 AND tenant_id = ? " +
                "  AND date_trunc('month', order_date) = date_trunc('month', ?::timestamp)", tenantId, statTime);
        BigDecimal pendingCount = queryCount(
                "SELECT COUNT(*) FROM erp_purchase_order " +
                "WHERE deleted = 0 AND tenant_id = ? AND status IN (2, 3, 4, 5)", tenantId);

        metrics.add(createMetric(tenantId, "purchase_today_amount", "今日采购金额",
                MetricType.PURCHASE.getCode(), todayAmount, "元", "realtime", statTime,
                "erp_purchase_order.total_amount 当日 SUM"));
        metrics.add(createMetric(tenantId, "purchase_month_amount", "本月采购金额",
                MetricType.PURCHASE.getCode(), monthAmount, "元", "realtime", statTime,
                "erp_purchase_order.total_amount 本月 SUM"));
        metrics.add(createMetric(tenantId, "purchase_pending_count", "待入库采购单数",
                MetricType.PURCHASE.getCode(), pendingCount, "笔", "realtime", statTime,
                "erp_purchase_order.status IN(2,3,4,5) COUNT(*)"));

        return metrics;
    }

    /**
     * 财务指标采集（**真实取数**）。
     *
     * <p><b>2026-09-26 修复</b>：本方法原先 5 个指标**全部是 {@code generateRandomValue(...)} 随机数**
     * （见 FINANCE_MODULE_AUDIT §3.11）——经营看板/监控大屏上显示的「今日收入/支出/应收/应付/毛利率」
     * 与实际账务毫无关系，会误导经营决策。现改为按真实数据取数。</p>
     *
     * <p><b>取数口径</b>（按会计科目属性判定，不用硬编码科目编码前缀）：</p>
     * <ul>
     *   <li>收入类科目 = {@code finance_account_subject.subject_type = 5 AND direction = 2}（损益类·贷方）</li>
     *   <li>费用类科目 = {@code subject_type = 5 AND direction = 1}（损益类·借方）</li>
     *   <li>成本类科目 = {@code subject_type = 4}</li>
     *   <li>今日收入/支出 = 凭证日期为当日的**已过账**凭证分录净额（收入取贷方净额、支出取借方净额）</li>
     *   <li>应收/应付账款 = {@code finance_receivable} / {@code finance_payable} 的
     *       {@code remaining_amount} 合计（未结清部分，排除已取消 status='cancelled'）</li>
     *   <li>毛利率 = (本年累计收入 − 本年累计成本) ÷ 本年累计收入 × 100，收入为 0 时置 0</li>
     * </ul>
     * <p>⚠️ 口径如需调整（例如「今日」改按记账日期而非凭证日期），改本方法的 SQL 即可；
     * 各指标取数失败时降级为 0 并记日志，不阻断其它指标。</p>
     */
    @Override
    public List<BusinessMetric> collectFinanceMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> metrics = new ArrayList<>();
        java.time.LocalDate today = statTime.toLocalDate();
        int year = today.getYear();

        // 今日收入：当日已过账凭证中，收入类科目的贷方净额
        BigDecimal todayRevenue = queryDecimal(
                "SELECT COALESCE(SUM(i.credit_amount - i.debit_amount), 0) " +
                "FROM finance_voucher_item i " +
                "JOIN finance_voucher v ON v.id = i.voucher_id " +
                "JOIN finance_account_subject s ON s.id = i.subject_id " +
                "WHERE v.status = 'posted' AND v.deleted_flag = 0 AND i.deleted_flag = 0 " +
                "  AND s.subject_type = 5 AND s.direction = 2 " +
                "  AND v.voucher_date = ? AND v.tenant_id = ?", today, tenantId);

        // 今日支出：当日已过账凭证中，费用类科目的借方净额
        BigDecimal todayExpense = queryDecimal(
                "SELECT COALESCE(SUM(i.debit_amount - i.credit_amount), 0) " +
                "FROM finance_voucher_item i " +
                "JOIN finance_voucher v ON v.id = i.voucher_id " +
                "JOIN finance_account_subject s ON s.id = i.subject_id " +
                "WHERE v.status = 'posted' AND v.deleted_flag = 0 AND i.deleted_flag = 0 " +
                "  AND s.subject_type = 5 AND s.direction = 1 " +
                "  AND v.voucher_date = ? AND v.tenant_id = ?", today, tenantId);

        // 应收账款余额（未结清）
        BigDecimal receivable = queryDecimal(
                "SELECT COALESCE(SUM(remaining_amount), 0) FROM finance_receivable " +
                "WHERE deleted_flag = 0 AND tenant_id = ? AND COALESCE(status, 'normal') <> 'cancelled'", tenantId);

        // 应付账款余额（未结清）
        BigDecimal payable = queryDecimal(
                "SELECT COALESCE(SUM(remaining_amount), 0) FROM finance_payable " +
                "WHERE deleted_flag = 0 AND tenant_id = ? AND COALESCE(status, 'normal') <> 'cancelled'", tenantId);

        // 毛利率：本年累计（收入 − 成本）÷ 收入 × 100
        BigDecimal yearRevenue = queryDecimal(
                "SELECT COALESCE(SUM(i.credit_amount - i.debit_amount), 0) " +
                "FROM finance_voucher_item i " +
                "JOIN finance_voucher v ON v.id = i.voucher_id " +
                "JOIN finance_account_subject s ON s.id = i.subject_id " +
                "WHERE v.status = 'posted' AND v.deleted_flag = 0 AND i.deleted_flag = 0 " +
                "  AND s.subject_type = 5 AND s.direction = 2 " +
                "  AND v.fiscal_year = ? AND v.tenant_id = ?", year, tenantId);
        BigDecimal yearCost = queryDecimal(
                "SELECT COALESCE(SUM(i.debit_amount - i.credit_amount), 0) " +
                "FROM finance_voucher_item i " +
                "JOIN finance_voucher v ON v.id = i.voucher_id " +
                "JOIN finance_account_subject s ON s.id = i.subject_id " +
                "WHERE v.status = 'posted' AND v.deleted_flag = 0 AND i.deleted_flag = 0 " +
                "  AND s.subject_type = 4 " +
                "  AND v.fiscal_year = ? AND v.tenant_id = ?", year, tenantId);
        BigDecimal grossMargin = yearRevenue.signum() == 0
                ? BigDecimal.ZERO
                : yearRevenue.subtract(yearCost)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(yearRevenue, 2, RoundingMode.HALF_UP);

        metrics.add(createMetric(tenantId, "finance_today_revenue", "今日收入",
                MetricType.FINANCE.getCode(), todayRevenue, "元", "realtime", statTime,
                "finance_voucher_item.credit-debit 当日已过账(收入类科目)"));
        metrics.add(createMetric(tenantId, "finance_today_expense", "今日支出",
                MetricType.FINANCE.getCode(), todayExpense, "元", "realtime", statTime,
                "finance_voucher_item.debit-credit 当日已过账(费用类科目)"));
        metrics.add(createMetric(tenantId, "finance_receivable", "应收账款",
                MetricType.FINANCE.getCode(), receivable, "元", "realtime", statTime,
                "finance_receivable.remaining_amount SUM(未结清)"));
        metrics.add(createMetric(tenantId, "finance_payable", "应付账款",
                MetricType.FINANCE.getCode(), payable, "元", "realtime", statTime,
                "finance_payable.remaining_amount SUM(未结清)"));
        metrics.add(createMetric(tenantId, "finance_gross_margin", "毛利率",
                MetricType.FINANCE.getCode(), grossMargin, "%", "realtime", statTime,
                "(finance_voucher_item 本年收入-本年成本)/本年收入*100"));

        return metrics;
    }

    /**
     * 数值类取数兜底：查询异常时记日志并返回 0，避免单个指标取数失败影响其它指标。
     * （注意：返回 0 与「真实值为 0」不可区分，故异常必须留日志。）
     */
    private BigDecimal queryDecimal(String sql, Object... args) {
        try {
            BigDecimal value = jdbcTemplate.queryForObject(sql, BigDecimal.class, args);
            return value != null ? value : BigDecimal.ZERO;
        } catch (Exception e) {
            log.warn("[指标采集] 取数失败，本次按 0 处理: {}", e.getMessage());
            return BigDecimal.ZERO;
        }
    }

    /**
     * 计数类取数兜底：COUNT(*) 先按 Long 取回再转 BigDecimal，
     * 避免不同驱动对 bigint → BigDecimal 隐式转换的差异；异常处理同 {@link #queryDecimal}。
     */
    private BigDecimal queryCount(String sql, Object... args) {
        try {
            Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
            return value != null ? BigDecimal.valueOf(value) : BigDecimal.ZERO;
        } catch (Exception e) {
            log.warn("[指标采集] 计数取数失败，本次按 0 处理: {}", e.getMessage());
            return BigDecimal.ZERO;
        }
    }

    /**
     * 环比计算：{@code (本期 − 上期) ÷ 上期 × 100}。
     * 上期为 0（或缺失）时环比在数学上无定义，按 0 处理并记 debug 日志，不用 100%/随机数冒充。
     */
    private BigDecimal chainRatio(BigDecimal current, BigDecimal previous) {
        if (current == null || previous == null || previous.signum() == 0) {
            log.debug("[指标采集] 环比基数缺失（上期为 0），环比按 0 处理");
            return BigDecimal.ZERO;
        }
        return current.subtract(previous)
                .multiply(BigDecimal.valueOf(100))
                .divide(previous, 2, RoundingMode.HALF_UP);
    }

    @Override
    public List<BusinessMetric> collectAllMetrics(Long tenantId, LocalDateTime statTime) {
        List<BusinessMetric> allMetrics = new ArrayList<>();

        allMetrics.addAll(collectOrderMetrics(tenantId, statTime));
        allMetrics.addAll(collectInventoryMetrics(tenantId, statTime));
        allMetrics.addAll(collectUserMetrics(tenantId, statTime));
        allMetrics.addAll(collectSalesMetrics(tenantId, statTime));
        allMetrics.addAll(collectPurchaseMetrics(tenantId, statTime));
        allMetrics.addAll(collectFinanceMetrics(tenantId, statTime));

        return allMetrics;
    }

    /**
     * 实时计算单个指标。
     *
     * <p><b>2026-10-01 修复</b>：原先直接返回 {@code generateRandomValue(100, 1000)} 随机数，
     * 前端按需拉取的实时值全是假的。现改为按 metric_code 前缀路由到对应采集方法取真实值。</p>
     *
     * <p>取不到时 metricValue 置 {@code null} 并记 warn（由上层决定如何展示），
     * **绝不返回 0 或随机数冒充真实值**；status 统一保持 NORMAL（未知指标不代表业务异常）。</p>
     */
    @Override
    public BusinessMetric calculateRealTimeMetric(String metricCode, Long tenantId) {
        LocalDateTime statTime = LocalDateTime.now();

        BusinessMetric metric = new BusinessMetric();
        metric.setTenantId(tenantId);
        metric.setMetricCode(metricCode);
        metric.setPeriod("realtime");
        metric.setStatTime(statTime);
        metric.setStatus(MetricStatus.NORMAL.getCode());

        BigDecimal value = collectValueByCode(metricCode, tenantId, statTime);
        if (value == null) {
            log.warn("[实时指标] 未识别的 metric_code 或该指标已下线，metricValue 置空: {}", metricCode);
        }
        metric.setMetricValue(value);
        return metric;
    }

    /**
     * 按 metric_code 前缀路由到对应的采集方法，再按 code 精确匹配取值。
     * 未识别的 code 或已下线指标返回 {@code null}，由调用方决定如何提示。
     */
    private BigDecimal collectValueByCode(String metricCode, Long tenantId, LocalDateTime statTime) {
        if (metricCode == null) {
            return null;
        }
        List<BusinessMetric> candidates;
        if (metricCode.startsWith("order_")) {
            candidates = collectOrderMetrics(tenantId, statTime);
        } else if (metricCode.startsWith("inventory_")) {
            candidates = collectInventoryMetrics(tenantId, statTime);
        } else if (metricCode.startsWith("user_")) {
            candidates = collectUserMetrics(tenantId, statTime);
        } else if (metricCode.startsWith("sales_")) {
            candidates = collectSalesMetrics(tenantId, statTime);
        } else if (metricCode.startsWith("purchase_")) {
            candidates = collectPurchaseMetrics(tenantId, statTime);
        } else if (metricCode.startsWith("finance_")) {
            candidates = collectFinanceMetrics(tenantId, statTime);
        } else {
            return null;
        }
        return candidates.stream()
                .filter(m -> metricCode.equals(m.getMetricCode()))
                .map(BusinessMetric::getMetricValue)
                .findFirst()
                .orElse(null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchCollectAndSave(Long tenantId, List<String> metricTypes) {
        LocalDateTime statTime = LocalDateTime.now();
        List<BusinessMetric> allMetrics = new ArrayList<>();

        for (String type : metricTypes) {
            switch (type) {
                case "order":
                    allMetrics.addAll(collectOrderMetrics(tenantId, statTime));
                    break;
                case "inventory":
                    allMetrics.addAll(collectInventoryMetrics(tenantId, statTime));
                    break;
                case "user":
                    allMetrics.addAll(collectUserMetrics(tenantId, statTime));
                    break;
                case "sales":
                    allMetrics.addAll(collectSalesMetrics(tenantId, statTime));
                    break;
                case "purchase":
                    allMetrics.addAll(collectPurchaseMetrics(tenantId, statTime));
                    break;
                case "finance":
                    allMetrics.addAll(collectFinanceMetrics(tenantId, statTime));
                    break;
                default:
                    log.warn("Unknown metric type: {}", type);
            }
        }

        // 口径可追溯（T1.1-3）：同一次采集任务的所有指标共用一个批次标识（按采集日），
        // 便于日后识别"哪些行属于哪一批口径"。source/calc_version 已在 createMetric 中写入。
        String calcBatch = "collect-" + statTime.toLocalDate().toString().replace("-", "");
        for (BusinessMetric metric : allMetrics) {
            metric.setCalcBatch(calcBatch);
        }

        // 批量保存
        if (!allMetrics.isEmpty()) {
            return businessMetricMapper.batchInsertOrUpdate(allMetrics);
        }

        return 0;
    }

    /**
     * 构造一条待落库的指标，并写入口径可追溯标记（T1.1-3）。
     *
     * @param source 该指标的实际取数来源（表/公式标识，必须与方法内的 SQL 一致，不得臆造）；
     *               {@code calc_version} 统一为 {@code v1}（口径变更时递增），
     *               {@code calc_batch} 由 {@link #batchCollectAndSave} 按采集批次统一回填。
     */
    private BusinessMetric createMetric(Long tenantId, String code, String name,
                                         String type, BigDecimal value, String unit,
                                         String period, LocalDateTime statTime, String source) {
        BusinessMetric metric = new BusinessMetric();
        metric.setTenantId(tenantId);
        metric.setMetricCode(code);
        metric.setMetricName(name);
        metric.setMetricType(type);
        metric.setMetricValue(value);
        metric.setUnit(unit);
        metric.setPeriod(period);
        metric.setStatTime(statTime);
        metric.setStatus(MetricStatus.NORMAL.getCode());
        metric.setSource(source);
        metric.setCalcVersion("v1");
        return metric;
    }
}
