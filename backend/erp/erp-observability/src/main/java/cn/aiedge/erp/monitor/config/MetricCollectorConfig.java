package cn.aiedge.erp.monitor.config;

import cn.aiedge.erp.monitor.service.MetricCollectorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 指标采集定时任务配置
 *
 * <p><b>2026-10-01 修复</b>：原先两处定时任务把租户硬编码为 {@code Long tenantId = 1L}，
 * 只给平台租户采集指标，真实客户租户（雪花 ID）永远没有数据、看板长期为空。
 * 现改为每次执行时遍历 {@code sys_tenant} 中 {@code deleted = 0 AND status = 1}（启用未删除）的租户，
 * 每个租户单独 try/catch —— 单个租户取数失败不影响其它租户。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Configuration
@Profile("!local")
@EnableScheduling
@RequiredArgsConstructor
public class MetricCollectorConfig {

    private final MetricCollectorService metricCollectorService;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 每分钟采集一次实时指标（订单/库存/用户/销售）
     */
    @Scheduled(fixedRate = 60000)
    public void collectRealTimeMetrics() {
        log.debug("Starting scheduled metric collection...");
        List<String> metricTypes = Arrays.asList("order", "inventory", "user", "sales");
        for (Long tenantId : listActiveTenantIds()) {
            try {
                int count = metricCollectorService.batchCollectAndSave(tenantId, metricTypes);
                log.debug("Collected and saved {} metrics for tenant {}", count, tenantId);
            } catch (Exception e) {
                // 单租户失败隔离：某租户的脏数据/缺表不应导致其它租户不再采集
                log.error("Failed to collect metrics for tenant {}", tenantId, e);
            }
        }
    }

    /**
     * 每5分钟采集一次详细指标（含采购/财务）
     */
    @Scheduled(fixedRate = 300000)
    public void collectDetailedMetrics() {
        log.debug("Starting detailed metric collection...");
        List<String> metricTypes = Arrays.asList("order", "inventory", "user", "sales", "purchase", "finance");
        for (Long tenantId : listActiveTenantIds()) {
            try {
                int count = metricCollectorService.batchCollectAndSave(tenantId, metricTypes);
                log.debug("Collected and saved {} detailed metrics for tenant {}", count, tenantId);
            } catch (Exception e) {
                log.error("Failed to collect detailed metrics for tenant {}", tenantId, e);
            }
        }
    }

    /**
     * 查询需要采集指标的租户：已启用（status = 1）且未删除（deleted = 0）。
     * 查询本身失败时返回空列表并记 error，避免定时任务整体中断（下次调度会重试）。
     */
    private List<Long> listActiveTenantIds() {
        try {
            List<Long> tenantIds = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_tenant WHERE deleted = 0 AND status = 1", Long.class);
            if (tenantIds.isEmpty()) {
                log.warn("No active tenant found in sys_tenant, skip metric collection this round");
            }
            return tenantIds;
        } catch (Exception e) {
            log.error("Failed to load active tenants, skip metric collection this round", e);
            return Collections.emptyList();
        }
    }
}
