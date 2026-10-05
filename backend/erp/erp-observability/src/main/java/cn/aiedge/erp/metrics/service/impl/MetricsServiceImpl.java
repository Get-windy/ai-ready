package cn.aiedge.erp.metrics.service.impl;

import cn.aiedge.erp.metrics.dto.*;
import cn.aiedge.erp.metrics.entity.BusinessMetric;
import cn.aiedge.erp.metrics.enums.MetricType;
import cn.aiedge.erp.metrics.repository.BusinessMetricRepository;
import cn.aiedge.erp.metrics.service.MetricsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务指标服务实现。
 *
 * <p><b>2026-10-02 收敛（第三批整改指令 T1 / 拍板 D3）</b>：本类此前从两处取数 ——
 * 指标**定义**读 {@code erp_metric_def}（JPA，{@code BusinessMetricRepository}），
 * 指标**值**读 {@code erp_metric_data}（JPA，{@code MetricDataRepository}），
 * 而采集侧另有一套 {@code erp.monitor} 把值写进 {@code erp_business_metric}
 * ⇒ <b>同一个指标有两份值</b>（双事实源）。且 {@code erp_metric_data} 没有
 * {@code tenant_id}、没有来源标记，17,187,700 行全是合成数据。</p>
 *
 * <p>现在：**值的唯一事实源 = {@code erp_business_metric}**（有 {@code tenant_id}、
 * 有 {@code source/calc_version/calc_batch}，由 {@code MetricCollectorService} 每分钟写入）；
 * 本类只做「读值 + 组装 DTO」，<b>不再自己写指标</b> —— 手动刷新委托给采集器
 * {@code batchCollectAndSave}，保证"唯一写入口"。指标**定义/阈值**（{@code erp_metric_def}）
 * 仍是独立关注点，留给 {@code MetricsAlertServiceImpl} 使用。</p>
 *
 * <p>所有跨表读都显式带 {@code tenant_id} 与 {@code deleted = 0}：走 {@code JdbcTemplate}
 * 不受 MyBatis 租户插件兜底，条件必须自己写全（本仓既有教训）。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MetricsServiceImpl implements MetricsService {

    /** 指标值表（唯一事实源）。 */
    private static final String METRIC_TABLE = "erp_business_metric";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 指标定义/阈值仓储（{@code erp_metric_def}）。
     * 仅用于「所有活跃指标」这类定义清单；值一律不从这里取。
     */
    private final BusinessMetricRepository metricRepository;

    /**
     * 唯一写入口：指标采集器（{@code erp.monitor}）。
     */
    private final cn.aiedge.erp.monitor.service.MetricCollectorService metricCollectorService;

    /**
     * 本次查询所属租户：调度/会话上下文必须存在，**取不到就显式失败，不回落到任何默认租户**。
     *
     * <p><b>2026-10-02 口径返工（第二批整改指令 T1.1-4 / T2.3）</b>：此前无上下文时回落 {@code 1L}。
     * 看板是**面向当前登录用户**的查询，会话里必然有租户；一旦解析不出（旧 token、登录链路漏存
     * tenantId），回落 1 就等于把租户 1 的经营数据展示给另一个租户的用户。宁可报"请重新登录"。</p>
     */
    private long currentTenantId() {
        Long tid = cn.aiedge.base.config.MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tid == null) {
            throw new cn.aiedge.common.exception.BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return tid;
    }

    /** 某个指标在指定时点之前的最新一行（值/名称/单位/时间）。 */
    private MetricRow latestRow(long tenantId, String metricCode, LocalDateTime before) {
        String sql = "SELECT metric_code, metric_name, metric_value, unit, period, stat_time "
                + "FROM " + METRIC_TABLE + " WHERE tenant_id = ? AND metric_code = ? AND deleted = 0 "
                + (before != null ? "AND stat_time < ? " : "")
                + "ORDER BY stat_time DESC LIMIT 1";
        List<MetricRow> rows = jdbcTemplate.query(sql, (rs, i) -> new MetricRow(
                        rs.getString("metric_code"),
                        rs.getString("metric_name"),
                        rs.getBigDecimal("metric_value"),
                        rs.getString("unit"),
                        rs.getString("period"),
                        rs.getTimestamp("stat_time") != null
                                ? rs.getTimestamp("stat_time").toLocalDateTime() : null),
                before != null ? new Object[]{tenantId, metricCode, before} : new Object[]{tenantId, metricCode});
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public DashboardMetricsDTO getDashboardMetrics() {
        return getDashboardMetrics(null, null);
    }

    @Override
    public DashboardMetricsDTO getDashboardMetrics(LocalDate startDate, LocalDate endDate) {
        long tenantId = currentTenantId();
        log.info("Getting dashboard metrics for tenant {}, dateRange={}~{}", tenantId, startDate, endDate);

        DashboardMetricsDTO dashboard = new DashboardMetricsDTO();
        dashboard.setUpdateTime(LocalDateTime.now());

        // 卡片码必须落在采集器**真实产出**的码集合内，否则恒为 0（本批同时修掉 4 个对不上的旧码）
        List<DashboardMetricsDTO.MetricCardDTO> cards = new ArrayList<>();
        cards.add(createMetricCard(tenantId, "order_today_count", "今日订单总数"));
        cards.add(createMetricCard(tenantId, "order_today_amount", "今日订单金额"));
        cards.add(createMetricCard(tenantId, "order_pending_count", "待处理订单"));
        cards.add(createMetricCard(tenantId, "inventory_total_value", "库存总价值"));
        cards.add(createMetricCard(tenantId, "inventory_low_stock_count", "低库存商品数"));
        cards.add(createMetricCard(tenantId, "user_active_today", "今日活跃用户"));
        cards.add(createMetricCard(tenantId, "user_new_today", "今日新增用户"));
        cards.add(createMetricCard(tenantId, "sales_today_amount", "今日销售收入"));
        dashboard.setCards(cards);

        List<DashboardMetricsDTO.MetricChartDTO> charts = new ArrayList<>();
        charts.add(createOrderTrendChart(tenantId, startDate, endDate));
        charts.add(createSalesDistributionChart(tenantId, startDate, endDate));
        dashboard.setCharts(charts);

        return dashboard;
    }

    private DashboardMetricsDTO.MetricCardDTO createMetricCard(long tenantId, String metricCode, String defaultName) {
        DashboardMetricsDTO.MetricCardDTO card = new DashboardMetricsDTO.MetricCardDTO();
        card.setMetricCode(metricCode);

        MetricRow current = latestRow(tenantId, metricCode, null);
        if (current != null) {
            card.setMetricName(current.metricName() != null ? current.metricName() : defaultName);
            card.setUnit(current.unit());
            card.setCurrentValue(current.value());
        } else {
            card.setMetricName(defaultName);
            card.setCurrentValue(BigDecimal.ZERO);
        }

        // 与前一日对比：取「今天 00:00 之前」的最新一行作为上期值
        MetricRow previous = latestRow(tenantId, metricCode, LocalDate.now().atStartOfDay());
        BigDecimal prev = previous != null && previous.value() != null ? previous.value() : BigDecimal.ZERO;
        card.setPreviousValue(prev);

        BigDecimal cur = card.getCurrentValue() != null ? card.getCurrentValue() : BigDecimal.ZERO;
        if (prev.compareTo(BigDecimal.ZERO) == 0) {
            card.setChangePercent(BigDecimal.ZERO);
            card.setTrend(cur.compareTo(BigDecimal.ZERO) > 0 ? "UP" : "FLAT");
        } else {
            BigDecimal pct = cur.subtract(prev)
                    .multiply(BigDecimal.valueOf(100))
                    .divide(prev.abs(), 2, RoundingMode.HALF_UP);
            card.setChangePercent(pct);
            card.setTrend(pct.compareTo(BigDecimal.ZERO) > 0 ? "UP"
                    : pct.compareTo(BigDecimal.ZERO) < 0 ? "DOWN" : "FLAT");
        }
        return card;
    }

    private DashboardMetricsDTO.MetricChartDTO createOrderTrendChart(long tenantId, LocalDate startDate, LocalDate endDate) {
        DashboardMetricsDTO.MetricChartDTO chart = new DashboardMetricsDTO.MetricChartDTO();
        chart.setChartType("line");

        // 真实数据：erp_sale_order 按 order_date（单据日期）逐日统计（deleted=0，本租户）
        // ⚠️ 不能用 create_time：外链同步批量导入时它等于导入时刻，趋势会全堆到导入那一天（2026-10-05 修）
        // 日期区间由销售报表透传；未传时回落近 7 天
        LocalDate to = endDate != null ? endDate : LocalDate.now();
        LocalDate from = startDate != null ? startDate : to.minusDays(6);
        if (from.isAfter(to)) {
            LocalDate tmp = from;
            from = to;
            to = tmp;
        }
        // 区间过大时逐日补点会生成过多 label，收敛为最近一年
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) >= 366) {
            from = to.minusDays(365);
        }
        chart.setTitle("订单趋势");

        Map<LocalDate, Long> byDay = new HashMap<>();
        try {
            String sql = "SELECT CAST(order_date AS date) AS d, COUNT(*) AS c "
                    + "FROM erp_sale_order WHERE deleted = 0 AND tenant_id = ? "
                    + "AND order_date >= ? AND order_date <= ? "
                    + "GROUP BY CAST(order_date AS date)";
            jdbcTemplate.query(sql, rs -> {
                byDay.put(rs.getDate("d").toLocalDate(), rs.getLong("c"));
            }, tenantId, from, to);
        } catch (Exception e) {
            log.warn("查询订单趋势失败，返回空序列: {}", e.getMessage());
        }

        List<String> labels = new ArrayList<>();
        List<BigDecimal> data = new ArrayList<>();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd");
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            labels.add(d.format(fmt));
            data.add(BigDecimal.valueOf(byDay.getOrDefault(d, 0L)));
        }
        chart.setLabels(labels);

        DashboardMetricsDTO.ChartSeriesDTO series = new DashboardMetricsDTO.ChartSeriesDTO();
        series.setName("订单数");
        series.setData(data);

        chart.setSeries(List.of(series));
        return chart;
    }

    private DashboardMetricsDTO.MetricChartDTO createSalesDistributionChart(long tenantId, LocalDate startDate, LocalDate endDate) {
        DashboardMetricsDTO.MetricChartDTO chart = new DashboardMetricsDTO.MetricChartDTO();
        chart.setChartType("pie");

        // 真实数据：erp_sale_order_item 关联 erp_product 按类目汇总销售额（仅交易完成订单）
        // 日期用 order_date（业务单据日期），不用 create_time（外链导入时它是导入时刻）
        LocalDate to = endDate != null ? endDate : LocalDate.now();
        LocalDate from = startDate != null ? startDate : to.minusDays(30);
        if (from.isAfter(to)) {
            LocalDate tmp = from;
            from = to;
            to = tmp;
        }
        chart.setTitle("销售分布（按商品类目）");

        List<String> labels = new ArrayList<>();
        List<BigDecimal> data = new ArrayList<>();
        try {
            String sql = "SELECT COALESCE(NULLIF(p.category, ''), '未分类') AS cat, SUM(i.amount) AS amt "
                    + "FROM erp_sale_order_item i "
                    + "JOIN erp_sale_order o ON o.id = i.order_id "
                    + "LEFT JOIN erp_product p ON p.id = i.product_id "
                    + "WHERE o.deleted = 0 AND o.tenant_id = ? AND o.status = 5 "
                    + "AND o.order_date >= ? AND o.order_date <= ? "
                    + "GROUP BY COALESCE(NULLIF(p.category, ''), '未分类') ORDER BY amt DESC NULLS LAST LIMIT 10";
            jdbcTemplate.query(sql, rs -> {
                labels.add(rs.getString("cat"));
                data.add(rs.getBigDecimal("amt") != null ? rs.getBigDecimal("amt") : BigDecimal.ZERO);
            }, tenantId, from, to);
        } catch (Exception e) {
            log.warn("查询销售分布失败，返回空序列: {}", e.getMessage());
        }

        chart.setLabels(labels);

        DashboardMetricsDTO.ChartSeriesDTO series = new DashboardMetricsDTO.ChartSeriesDTO();
        series.setName("销售额");
        series.setData(data);

        chart.setSeries(List.of(series));
        return chart;
    }

    @Override
    public List<MetricValueDTO> getMetricsByType(MetricType type) {
        return getMetricsByType(type, null, null);
    }

    @Override
    public List<MetricValueDTO> getMetricsByType(MetricType type, LocalDate startDate, LocalDate endDate) {
        long tenantId = currentTenantId();
        log.info("Getting metrics by type: {}, dateRange={}~{} for tenant {}", type, startDate, endDate, tenantId);

        // 以**实际有值的指标**为准（定义表 erp_metric_def 目前为空，不能作为驱动集）
        // 日期按业务列 stat_time（指标统计时间）过滤，不用 create_time（外链导入时它是导入时刻）
        StringBuilder sql = new StringBuilder(
                "SELECT DISTINCT ON (metric_code) metric_code, metric_name, metric_value, unit, period, stat_time "
                + "FROM " + METRIC_TABLE + " WHERE tenant_id = ? AND metric_type = ? AND deleted = 0 ");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(type.getCode());
        if (startDate != null) {
            sql.append("AND stat_time >= ? ");
            args.add(startDate.atStartOfDay());
        }
        if (endDate != null) {
            sql.append("AND stat_time <= ? ");
            args.add(endDate.atTime(java.time.LocalTime.MAX));
        }
        sql.append("ORDER BY metric_code, stat_time DESC");

        List<MetricValueDTO> result = new ArrayList<>();
        try {
            jdbcTemplate.query(sql.toString(), rs -> {
                MetricValueDTO dto = new MetricValueDTO();
                dto.setMetricCode(rs.getString("metric_code"));
                dto.setMetricName(rs.getString("metric_name"));
                dto.setUnit(rs.getString("unit"));
                dto.setPeriod(rs.getString("period"));
                dto.setValue(rs.getBigDecimal("metric_value"));
                if (rs.getTimestamp("stat_time") != null) {
                    dto.setTimestamp(rs.getTimestamp("stat_time").toLocalDateTime());
                }
                result.add(dto);
            }, args.toArray());
        } catch (Exception e) {
            log.warn("按类型查询指标失败: type={}, error={}", type, e.getMessage());
        }
        return result;
    }

    @Override
    public MetricHistoryDTO getMetricHistory(MetricQueryRequest request) {
        long tenantId = currentTenantId();
        log.info("Getting metric history for: {}", request.getMetricCode());

        LocalDateTime startTime = request.getStartTime() != null
                ? request.getStartTime() : LocalDateTime.now().minusDays(7);
        LocalDateTime endTime = request.getEndTime() != null
                ? request.getEndTime() : LocalDateTime.now();
        String period = request.getPeriod() != null ? request.getPeriod() : "1h";

        MetricHistoryDTO history = new MetricHistoryDTO();
        history.setMetricCode(request.getMetricCode());
        history.setPeriod(period);

        List<MetricHistoryDTO.MetricDataPoint> dataPoints = new ArrayList<>();
        try {
            String sql = "SELECT metric_name, unit, stat_time, metric_value FROM " + METRIC_TABLE
                    + " WHERE tenant_id = ? AND metric_code = ? AND deleted = 0 "
                    + "AND stat_time >= ? AND stat_time <= ? ORDER BY stat_time ASC";
            jdbcTemplate.query(sql, rs -> {
                history.setMetricName(rs.getString("metric_name"));
                history.setUnit(rs.getString("unit"));
                dataPoints.add(MetricHistoryDTO.MetricDataPoint.builder()
                        .timestamp(rs.getTimestamp("stat_time") != null
                                ? rs.getTimestamp("stat_time").toLocalDateTime() : null)
                        .value(rs.getBigDecimal("metric_value"))
                        .build());
            }, tenantId, request.getMetricCode(), startTime, endTime);
        } catch (Exception e) {
            log.warn("查询指标历史失败: code={}, error={}", request.getMetricCode(), e.getMessage());
        }

        history.setDataPoints(dataPoints);
        return history;
    }

    @Override
    public MetricValueDTO getCurrentMetric(String metricCode) {
        long tenantId = currentTenantId();
        log.info("Getting current metric: {}", metricCode);

        MetricRow row = latestRow(tenantId, metricCode, null);
        if (row == null) {
            throw new IllegalArgumentException("Metric not found: " + metricCode);
        }
        MetricValueDTO dto = new MetricValueDTO();
        dto.setMetricCode(row.metricCode());
        dto.setMetricName(row.metricName());
        dto.setUnit(row.unit());
        dto.setPeriod(row.period());
        dto.setValue(row.value());
        dto.setTimestamp(row.statTime());
        return dto;
    }

    @Override
    public List<MetricValueDTO> getCurrentMetrics(List<String> metricCodes) {
        log.info("Getting current metrics: {}", metricCodes);
        List<MetricValueDTO> result = new ArrayList<>();
        for (String code : metricCodes) {
            try {
                result.add(getCurrentMetric(code));
            } catch (IllegalArgumentException e) {
                log.debug("指标 {} 无数据，跳过", code);
            }
        }
        return result;
    }

    @Override
    public List<BusinessMetric> getAllActiveMetrics() {
        // 定义清单仍来自 erp_metric_def（阈值告警需要 threshold_* 列）；值为空表时返回空列表
        return metricRepository.findAllActiveMetrics();
    }

    @Override
    public void refreshMetrics() {
        long tenantId = currentTenantId();
        log.info("Refreshing all metrics for tenant {} via the single collector", tenantId);

        // 唯一写入口：不再自己拼 SQL 写第二张值表
        List<String> types = new ArrayList<>();
        for (MetricType type : MetricType.values()) {
            types.add(type.getCode());
        }
        int count = metricCollectorService.batchCollectAndSave(tenantId, types);
        log.info("Metrics refresh completed: {} metrics collected for tenant {}", count, tenantId);
    }

    /** 指标值行（只读投影）。 */
    private record MetricRow(String metricCode, String metricName, BigDecimal value,
                             String unit, String period, LocalDateTime statTime) {
    }
}
