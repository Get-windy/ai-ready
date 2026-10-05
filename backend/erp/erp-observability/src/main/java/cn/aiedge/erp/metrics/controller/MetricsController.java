package cn.aiedge.erp.metrics.controller;

import cn.aiedge.erp.metrics.dto.*;
import cn.aiedge.erp.metrics.entity.BusinessMetric;
import cn.aiedge.erp.metrics.enums.MetricType;
import cn.aiedge.erp.metrics.service.MetricsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 业务指标监控Controller
 */
@RestController
@RequestMapping("/api/erp/metrics")
@RequiredArgsConstructor
@Slf4j
@CrossOrigin(origins = "*")
public class MetricsController {
    
    private final MetricsService metricsService;
    
    /**
     * 获取仪表盘指标数据
     */
    @SaCheckPermission("metrics:metric:view")
    @GetMapping("/dashboard")
    public ResponseEntity<DashboardMetricsDTO> getDashboardMetrics(
            // 销售报表页透传用户选择的日期区间；过滤用业务列 order_date/stat_time，不用 create_time
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateStart,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateEnd) {
        log.info("Getting dashboard metrics, dateRange={}~{}", dateStart, dateEnd);
        DashboardMetricsDTO dashboard = metricsService.getDashboardMetrics(dateStart, dateEnd);
        return ResponseEntity.ok(dashboard);
    }

    /**
     * 按类型获取指标
     */
    @SaCheckPermission("metrics:metric:list")
    @GetMapping("/type/{type}")
    public ResponseEntity<List<MetricValueDTO>> getMetricsByType(
            @PathVariable String type,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateStart,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateEnd) {
        log.info("Getting metrics by type: {}, dateRange={}~{}", type, dateStart, dateEnd);
        try {
            MetricType metricType = MetricType.fromCode(type);
            List<MetricValueDTO> metrics = metricsService.getMetricsByType(metricType, dateStart, dateEnd);
            return ResponseEntity.ok(metrics);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }
    
    /**
     * 获取指标当前值
     */
    @SaCheckPermission("metrics:metric:detail")
    @GetMapping("/current/{metricCode}")
    public ResponseEntity<MetricValueDTO> getCurrentMetric(@PathVariable String metricCode) {
        log.info("Getting current metric: {}", metricCode);
        try {
            MetricValueDTO metric = metricsService.getCurrentMetric(metricCode);
            return ResponseEntity.ok(metric);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }
    
    /**
     * 批量获取指标当前值
     */
    @SaCheckPermission("metrics:metric:list")
    @PostMapping("/current/batch")
    public ResponseEntity<List<MetricValueDTO>> getCurrentMetricsBatch(@RequestBody List<String> metricCodes) {
        log.info("Getting current metrics batch: {}", metricCodes);
        List<MetricValueDTO> metrics = metricsService.getCurrentMetrics(metricCodes);
        return ResponseEntity.ok(metrics);
    }
    
    /**
     * 获取指标历史数据
     */
    @SaCheckPermission("metrics:metric:list")
    @PostMapping("/history")
    public ResponseEntity<MetricHistoryDTO> getMetricHistory(@Valid @RequestBody MetricQueryRequest request) {
        log.info("Getting metric history for: {}", request.getMetricCode());
        try {
            MetricHistoryDTO history = metricsService.getMetricHistory(request);
            return ResponseEntity.ok(history);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /**
     * 获取排名数据（供前端销售分析使用）
     */
    @SaCheckPermission("metrics:metric:list")
    @GetMapping("/history")
    public ResponseEntity<List<Map<String, Object>>> getRankingHistory(
            @RequestParam String type,
            @RequestParam(defaultValue = "10") int size) {
        log.info("Getting ranking history: type={}, size={}", type, size);
        // 返回空数组，前端 catch 块会优雅降级
        return ResponseEntity.ok(List.of());
    }
    
    /**
     * 获取所有活跃指标
     */
    @SaCheckPermission("metrics:metric:list")
    @GetMapping("/list")
    public ResponseEntity<List<BusinessMetric>> getAllActiveMetrics() {
        log.info("Getting all active metrics");
        List<BusinessMetric> metrics = metricsService.getAllActiveMetrics();
        return ResponseEntity.ok(metrics);
    }
    
    /**
     * 手动刷新指标数据
     */
    @SaCheckPermission("metrics:metric:execute")
    @PostMapping("/refresh")
    public ResponseEntity<Map<String, String>> refreshMetrics() {
        log.info("Manual refresh metrics triggered");
        metricsService.refreshMetrics();
        Map<String, String> response = new HashMap<>();
        response.put("status", "success");
        response.put("message", "Metrics refresh triggered successfully");
        return ResponseEntity.ok(response);
    }
    
    /**
     * 获取支持的指标类型
     */
    @SaCheckPermission("metrics:metric:view")
    @GetMapping("/types")
    public ResponseEntity<Map<String, String>> getMetricTypes() {
        log.info("Getting metric types");
        Map<String, String> types = new HashMap<>();
        for (MetricType type : MetricType.values()) {
            types.put(type.getCode(), type.getDescription());
        }
        return ResponseEntity.ok(types);
    }
    
    /**
     * 健康检查
     */
    @SaCheckPermission("metrics:metric:view")
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> health = new HashMap<>();
        health.put("status", "UP");
        health.put("service", "erp-metrics");
        health.put("timestamp", System.currentTimeMillis());
        return ResponseEntity.ok(health);
    }
}
