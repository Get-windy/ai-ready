package cn.aiedge.erp.monitor.service.impl;

import cn.aiedge.erp.monitor.dto.MetricDashboardDTO;
import cn.aiedge.erp.monitor.dto.MetricQueryDTO;
import cn.aiedge.erp.monitor.dto.MetricRealTimeDTO;
import cn.aiedge.erp.monitor.entity.BusinessMetric;
import cn.aiedge.erp.monitor.entity.MetricDefinition;
import cn.aiedge.erp.monitor.enums.MetricStatus;
import cn.aiedge.erp.monitor.enums.MetricType;
import cn.aiedge.erp.monitor.mapper.MonitorBusinessMetricMapper;
import cn.aiedge.erp.monitor.mapper.MetricDefinitionMapper;
import cn.aiedge.erp.monitor.service.BusinessMetricService;
import cn.aiedge.erp.monitor.service.MetricCollectorService;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 业务指标服务实现
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessMetricServiceImpl implements BusinessMetricService {

    private final MonitorBusinessMetricMapper businessMetricMapper;
    private final MetricDefinitionMapper metricDefinitionMapper;
    private final MetricCollectorService metricCollectorService;

    @Override
    public List<MetricRealTimeDTO> getRealTimeMetrics(Long tenantId, List<String> metricTypes) {
        List<MetricRealTimeDTO> result = new ArrayList<>();
        
        for (String type : metricTypes) {
            List<BusinessMetric> metrics = businessMetricMapper.selectRealTimeMetrics(
                tenantId, type, 10);
            
            for (BusinessMetric metric : metrics) {
                MetricRealTimeDTO dto = convertToRealTimeDTO(metric);
                result.add(dto);
            }
        }
        
        return result;
    }

    @Override
    public MetricDashboardDTO getDashboard(Long tenantId) {
        MetricDashboardDTO dashboard = new MetricDashboardDTO();
        dashboard.setTitle("业务指标监控大盘");
        dashboard.setUpdateTime(LocalDateTime.now());
        
        // 核心指标卡片
        List<MetricDashboardDTO.MetricCardDTO> coreMetrics = new ArrayList<>();
        
        // 订单相关指标
        Map<String, Object> orderMetrics = getOrderMetrics(tenantId, "realtime");
        coreMetrics.add(createMetricCard("order_today", "今日订单数", 
            (BigDecimal) orderMetrics.getOrDefault("todayCount", BigDecimal.ZERO), 
            "笔", (BigDecimal) orderMetrics.getOrDefault("dayChainRatio", BigDecimal.ZERO)));
        
        coreMetrics.add(createMetricCard("order_amount_today", "今日订单金额", 
            (BigDecimal) orderMetrics.getOrDefault("todayAmount", BigDecimal.ZERO), 
            "元", (BigDecimal) orderMetrics.getOrDefault("amountChainRatio", BigDecimal.ZERO)));
        
        // 库存相关指标
        Map<String, Object> inventoryMetrics = getInventoryMetrics(tenantId, "realtime");
        coreMetrics.add(createMetricCard("inventory_total", "库存总量", 
            (BigDecimal) inventoryMetrics.getOrDefault("totalQuantity", BigDecimal.ZERO), 
            "件", BigDecimal.ZERO));
        
        coreMetrics.add(createMetricCard("inventory_value", "库存价值", 
            (BigDecimal) inventoryMetrics.getOrDefault("totalValue", BigDecimal.ZERO), 
            "元", BigDecimal.ZERO));
        
        // 用户相关指标
        Map<String, Object> userMetrics = getUserMetrics(tenantId, "realtime");
        coreMetrics.add(createMetricCard("user_total", "用户总数", 
            (BigDecimal) userMetrics.getOrDefault("totalCount", BigDecimal.ZERO), 
            "人", (BigDecimal) userMetrics.getOrDefault("dayGrowthRate", BigDecimal.ZERO)));
        
        coreMetrics.add(createMetricCard("user_active_today", "今日活跃用户", 
            (BigDecimal) userMetrics.getOrDefault("activeToday", BigDecimal.ZERO), 
            "人", (BigDecimal) userMetrics.getOrDefault("activeChainRatio", BigDecimal.ZERO)));
        
        dashboard.setCoreMetrics(coreMetrics);
        
        // 趋势图表
        // 2026-10-01：原来传的 metricCode 是 "order_trend"/"sales_trend" —— 这两个 code
        // 在指标采集里**根本不存在**，图表只能靠随机数编。改为传真实落库的指标 code
        // （collectOrderMetrics / collectSalesMetrics 产出的那个），图表才有真实历史可取。
        List<MetricDashboardDTO.MetricChartDTO> charts = new ArrayList<>();
        charts.add(createTrendChart(tenantId, "order_today_count", "订单趋势", "line"));
        charts.add(createTrendChart(tenantId, "sales_today_amount", "销售趋势", "line"));
        dashboard.setCharts(charts);
        
        // 告警列表（模拟数据）
        dashboard.setAlerts(new ArrayList<>());
        
        return dashboard;
    }

    private MetricDashboardDTO.MetricCardDTO createMetricCard(String code, String name, 
                                                               BigDecimal value, String unit, 
                                                               BigDecimal chainRatio) {
        MetricDashboardDTO.MetricCardDTO card = new MetricDashboardDTO.MetricCardDTO();
        card.setMetricCode(code);
        card.setMetricName(name);
        card.setCurrentValue(value);
        card.setUnit(unit);
        card.setChainRatio(chainRatio);
        
        // 设置状态
        if (chainRatio.compareTo(new BigDecimal("-20")) < 0) {
            card.setStatus(MetricStatus.CRITICAL.getCode());
        } else if (chainRatio.compareTo(new BigDecimal("-10")) < 0) {
            card.setStatus(MetricStatus.WARNING.getCode());
        } else {
            card.setStatus(MetricStatus.NORMAL.getCode());
        }
        
        // 设置趋势
        if (chainRatio.compareTo(BigDecimal.ZERO) > 0) {
            card.setTrend("up");
        } else if (chainRatio.compareTo(BigDecimal.ZERO) < 0) {
            card.setTrend("down");
        } else {
            card.setTrend("flat");
        }
        
        return card;
    }

    private MetricDashboardDTO.MetricChartDTO createTrendChart(Long tenantId, String metricCode, 
                                                                  String title, String chartType) {
        MetricDashboardDTO.MetricChartDTO chart = new MetricDashboardDTO.MetricChartDTO();
        chart.setTitle(title);
        chart.setChartType(chartType);
        
        // 生成最近7天的X轴数据
        List<String> xAxis = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (int i = 6; i >= 0; i--) {
            xAxis.add(now.minusDays(i).toLocalDate().toString());
        }
        chart.setXAxis(xAxis);
        
        // 真实趋势：近 7 天该指标在 erp_business_metric 里的落库值，每天取当天最后一次采集。
        // 2026-10-01：原先这里用 `new Random().nextInt(100)+50` 编 7 个点 ——
        // 看板上的"订单趋势/销售趋势"折线图与真实经营数据毫无关系（审计 D3）。
        Map<String, BigDecimal> valueByDay = new HashMap<>();
        try {
            List<BusinessMetric> history = businessMetricMapper.selectHistoryMetrics(
                    tenantId, metricCode, "realtime",
                    now.minusDays(6).toLocalDate().atStartOfDay(), now);
            for (BusinessMetric m : history) {
                if (m.getStatTime() == null || m.getMetricValue() == null) {
                    continue;
                }
                // mapper 按 stat_time 升序返回，同一天后写覆盖先写 ⇒ 留当天最后一次采集值
                valueByDay.put(m.getStatTime().toLocalDate().toString(), m.getMetricValue());
            }
        } catch (Exception e) {
            log.warn("趋势图历史取数失败，本次返回空序列: tenantId={}, metricCode={}, err={}",
                    tenantId, metricCode, e.getMessage());
        }

        List<MetricDashboardDTO.MetricSeriesDTO> series = new ArrayList<>();
        MetricDashboardDTO.MetricSeriesDTO seriesData = new MetricDashboardDTO.MetricSeriesDTO();
        seriesData.setName(title);
        List<BigDecimal> data = new ArrayList<>();
        for (String day : xAxis) {
            // 该日无采集记录时补 null（图表上显示断点）—— 不用 0 冒充，
            // 0 会被读成"那天的订单数真的是 0"，与"那天没采集到"是两回事
            data.add(valueByDay.get(day));
        }
        seriesData.setData(data);
        series.add(seriesData);
        chart.setSeries(series);

        return chart;
    }

    @Override
    public IPage<BusinessMetric> queryMetrics(Page<BusinessMetric> page, MetricQueryDTO query) {
        return businessMetricMapper.selectMetricPage(page, query);
    }

    @Override
    public List<BusinessMetric> getHistoryMetrics(Long tenantId, String metricCode, 
                                                   String period, LocalDateTime startTime, 
                                                   LocalDateTime endTime) {
        return businessMetricMapper.selectHistoryMetrics(tenantId, metricCode, period, startTime, endTime);
    }

    @Override
    public Map<String, Object> getMetricTrend(Long tenantId, String metricCode, 
                                               String period, int hours) {
        List<BusinessMetric> metrics = businessMetricMapper.selectMetricTrend(
            tenantId, metricCode, period, hours);
        
        Map<String, Object> result = new HashMap<>();
        result.put("metricCode", metricCode);
        result.put("period", period);
        result.put("hours", hours);
        result.put("data", metrics);
        
        if (!metrics.isEmpty()) {
            BigDecimal avg = metrics.stream()
                .map(BusinessMetric::getMetricValue)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(new BigDecimal(metrics.size()), 2, RoundingMode.HALF_UP);
            result.put("average", avg);
        }
        
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void refreshMetrics(Long tenantId) {
        log.info("Refreshing metrics for tenant: {}", tenantId);
        
        LocalDateTime now = LocalDateTime.now();
        List<String> metricTypes = Arrays.asList(
            MetricType.ORDER.getCode(),
            MetricType.INVENTORY.getCode(),
            MetricType.USER.getCode(),
            MetricType.SALES.getCode()
        );
        
        metricCollectorService.batchCollectAndSave(tenantId, metricTypes);
        
        log.info("Metrics refreshed successfully for tenant: {}", tenantId);
    }

    @Override
    public List<MetricDefinition> getMetricDefinitions(Long tenantId, String metricType) {
        if (metricType != null && !metricType.isEmpty()) {
            return metricDefinitionMapper.selectEnabledByType(tenantId, metricType);
        }
        return metricDefinitionMapper.selectAllEnabled(tenantId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MetricDefinition saveMetricDefinition(MetricDefinition definition) {
        if (definition.getId() == null) {
            metricDefinitionMapper.insert(definition);
        } else {
            metricDefinitionMapper.updateById(definition);
        }
        return definition;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteMetricDefinition(Long id) {
        return metricDefinitionMapper.deleteById(id) > 0;
    }

    @Override
    public Map<String, Object> getCoreBusinessMetrics(Long tenantId) {
        Map<String, Object> result = new HashMap<>();
        
        result.put("order", getOrderMetrics(tenantId, "realtime"));
        result.put("inventory", getInventoryMetrics(tenantId, "realtime"));
        result.put("user", getUserMetrics(tenantId, "realtime"));
        result.put("sales", getSalesMetrics(tenantId, "realtime"));
        
        return result;
    }

    @Override
    public Map<String, Object> getOrderMetrics(Long tenantId, String period) {
        Map<String, Object> metrics = new HashMap<>();
        
        // 真实取数：交由指标采集服务按 tenant_id 查业务表，本方法只负责 metric_code → 前端 key 的映射。
        // period 入参保留仅为兼容接口签名（前端按 realtime 调用），采集侧统一按「今日/累计」口径取值。
        Map<String, BigDecimal> values = toValueMap(
                metricCollectorService.collectOrderMetrics(tenantId, LocalDateTime.now()));
        metrics.put("todayCount", values.getOrDefault("order_today_count", BigDecimal.ZERO));
        metrics.put("todayAmount", values.getOrDefault("order_today_amount", BigDecimal.ZERO));
        metrics.put("dayChainRatio", values.getOrDefault("order_today_count_chain_ratio", BigDecimal.ZERO));
        metrics.put("amountChainRatio", values.getOrDefault("order_today_amount_chain_ratio", BigDecimal.ZERO));
        metrics.put("pendingCount", values.getOrDefault("order_pending_count", BigDecimal.ZERO));
        metrics.put("completedCount", values.getOrDefault("order_completed_count", BigDecimal.ZERO));
        // 取消数由采集侧单独产出 order_today_cancelled_count（原硬编码常量已删除）
        metrics.put("cancelledCount", values.getOrDefault("order_today_cancelled_count", BigDecimal.ZERO));
        
        return metrics;
    }

    @Override
    public Map<String, Object> getInventoryMetrics(Long tenantId, String period) {
        Map<String, Object> metrics = new HashMap<>();
        
        // 真实取数：库存总量/价值/SKU/低库存/缺货/周转率均来自 erp_stock 与出库成本，见采集侧口径
        Map<String, BigDecimal> values = toValueMap(
                metricCollectorService.collectInventoryMetrics(tenantId, LocalDateTime.now()));
        metrics.put("totalQuantity", values.getOrDefault("inventory_total_quantity", BigDecimal.ZERO));
        metrics.put("totalValue", values.getOrDefault("inventory_total_value", BigDecimal.ZERO));
        metrics.put("skuCount", values.getOrDefault("inventory_sku_count", BigDecimal.ZERO));
        metrics.put("lowStockCount", values.getOrDefault("inventory_low_stock_count", BigDecimal.ZERO));
        metrics.put("outOfStockCount", values.getOrDefault("inventory_out_of_stock_count", BigDecimal.ZERO));
        metrics.put("turnoverRate", values.getOrDefault("inventory_turnover_rate", BigDecimal.ZERO));
        
        return metrics;
    }

    @Override
    public Map<String, Object> getUserMetrics(Long tenantId, String period) {
        Map<String, Object> metrics = new HashMap<>();
        
        // 真实取数：来自 sys_user 与 sys_login_log；在线数为「近 30 分钟登录」的近似口径
        Map<String, BigDecimal> values = toValueMap(
                metricCollectorService.collectUserMetrics(tenantId, LocalDateTime.now()));
        metrics.put("totalCount", values.getOrDefault("user_total_count", BigDecimal.ZERO));
        metrics.put("activeToday", values.getOrDefault("user_active_today", BigDecimal.ZERO));
        metrics.put("newToday", values.getOrDefault("user_new_today", BigDecimal.ZERO));
        metrics.put("dayGrowthRate", values.getOrDefault("user_new_today_chain_ratio", BigDecimal.ZERO));
        metrics.put("activeChainRatio", values.getOrDefault("user_active_today_chain_ratio", BigDecimal.ZERO));
        metrics.put("onlineCount", values.getOrDefault("user_online_count", BigDecimal.ZERO));
        
        return metrics;
    }

    @Override
    public Map<String, Object> getSalesMetrics(Long tenantId, String period) {
        Map<String, Object> metrics = new HashMap<>();
        
        // 真实取数：来自 erp_sale_order 的当日/当月/当年金额与客单价
        // 注意：monthTarget（月度目标）与 completionRate（完成率）两个 key 已**删除** ——
        // 全仓不存在销售目标表，无法真实计算，删除而非填 0，待目标表落地后恢复。
        Map<String, BigDecimal> values = toValueMap(
                metricCollectorService.collectSalesMetrics(tenantId, LocalDateTime.now()));
        metrics.put("todaySales", values.getOrDefault("sales_today_amount", BigDecimal.ZERO));
        metrics.put("monthSales", values.getOrDefault("sales_month_amount", BigDecimal.ZERO));
        metrics.put("yearSales", values.getOrDefault("sales_year_amount", BigDecimal.ZERO));
        metrics.put("avgOrderAmount", values.getOrDefault("sales_avg_order_value", BigDecimal.ZERO));
        
        return metrics;
    }

    /**
     * 把采集结果按 {@code metric_code} 拍平成 Map，供上面四个方法按前端 key 取名。
     * 值为 null 的指标不放入 Map，调用方用 {@code getOrDefault(..., ZERO)} 兜底，
     * 避免前端拿到 null 后报错（真实为 0 与取数失败都会呈现 0，故采集侧必须保留 warn 日志）。
     */
    private Map<String, BigDecimal> toValueMap(List<BusinessMetric> metrics) {
        Map<String, BigDecimal> map = new HashMap<>();
        if (metrics == null) {
            return map;
        }
        for (BusinessMetric metric : metrics) {
            if (metric.getMetricCode() != null && metric.getMetricValue() != null) {
                map.put(metric.getMetricCode(), metric.getMetricValue());
            }
        }
        return map;
    }

    private MetricRealTimeDTO convertToRealTimeDTO(BusinessMetric metric) {
        MetricRealTimeDTO dto = new MetricRealTimeDTO();
        dto.setMetricCode(metric.getMetricCode());
        dto.setMetricName(metric.getMetricName());
        dto.setMetricType(metric.getMetricType());
        dto.setCurrentValue(metric.getMetricValue());
        dto.setUnit(metric.getUnit());
        dto.setCollectTime(metric.getStatTime());
        dto.setUpdateTime(metric.getUpdateTime());
        dto.setStatus(metric.getStatus());
        // 2026-10-02：erp_business_metric.chain_ratio 列已随 V11.593.0 删除，
        // 原 dto.setDayChainRatio(metric.getChainRatio()) 恒为 null 且无消费方，已移除该 DTO 字段。
        // 真实环比是独立的指标行（metric_code 形如 *_chain_ratio），前端目前未消费实时接口的环比。
        return dto;
    }
}
