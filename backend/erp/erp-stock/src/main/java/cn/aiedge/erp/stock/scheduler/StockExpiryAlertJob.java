package cn.aiedge.erp.stock.scheduler;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.stock.entity.StockAlertConfig;
import cn.aiedge.erp.stock.service.StockAlertConfigService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 批次临期/过期预警定时任务。
 *
 * <p><b>接入方式</b>：复用 core-api 既有的 {@code @EnableScheduling}（{@code SchedulerConfig}）
 * 与 core-base 的 {@code ScheduledLockAspect}（多实例互斥），不引入新调度框架。
 * cron 来自配置 {@code erp.stock.expiry-alert-cron}，默认每天 08:00 执行一次；
 * 不在方法上硬编码 cron。</p>
 *
 * <p><b>租户与开关</b>：逐租户设置临时租户上下文后读取 {@code erp_stock_alert_config}，
 * 只有存在 {@code active=true AND enable_expiry_alert=true} 的配置才执行；
 * 没有配置、批次表为空或查询无结果都会安全空跑。</p>
 *
 * <p><b>告警范围</b>：只对「至少有一条效期预警配置」的商品告警；某商品配置了
 * {@code expiry_alert_days} 时按该天数判定临期，未配置天数时默认 30 天。
 * 已过期批次只要求该商品有启用的效期配置。</p>
 *
 * <p><b>通知通道（当前状态）</b>：本仓暂无「批次效期预警」专用通知通道。
 * core-base 的 {@code MessageService} 站内信在 {@code MessageServiceImpl} 中固定写入
 * {@code tenant_id=1}，跨租户调用会把消息记到错误租户，因此本任务先输出
 * <b>结构化 warn 日志</b>（租户/新增临期数/新增过期数/最近到期日）；
 * 待租户安全的通知通道就绪后在此处补发即可，查询与去重逻辑无需改动。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StockExpiryAlertJob {

    /** config.expiry_alert_days 未配置时的默认临期天数 */
    private static final int DEFAULT_EXPIRY_ALERT_DAYS = 30;

    private final JdbcTemplate jdbcTemplate;
    private final BatchNumberMapper batchNumberMapper;
    private final StockAlertConfigService stockAlertConfigService;
    private final ExpiryAlertDedup dedup;

    /**
     * 每天扫描一次各租户的临期/过期批次。
     *
     * <p>cron 通过配置注入；默认每天 08:00。允许用环境变量/启动参数覆盖：
     * {@code --erp.stock.expiry-alert-cron="0 30 7 * * ?"}。</p>
     */
    @Scheduled(cron = "${erp.stock.expiry-alert-cron:0 0 8 * * ?}")
    public void scheduledExpiryAlert() {
        LocalDate today = LocalDate.now();
        // 只保留近两天的去重记录，避免集合随批次数量无限增长
        dedup.pruneBefore(today.minusDays(2));

        List<Long> tenantIds;
        try {
            tenantIds = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_tenant WHERE deleted = 0 AND status = 1 ORDER BY id", Long.class);
        } catch (Exception e) {
            log.warn("读取启用租户失败，本轮跳过批次效期预警: {}", e.getMessage());
            return;
        }

        for (Long tenantId : tenantIds) {
            try {
                MyBatisPlusConfig.setTempTenantId(tenantId);
                runForTenant(tenantId, today);
            } catch (Exception e) {
                log.error("租户 {} 批次效期预警执行失败: {}", tenantId, e.getMessage(), e);
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }

    /**
     * 单租户告警（调用方必须已设置临时租户上下文）。
     */
    void runForTenant(Long tenantId, LocalDate today) {
        List<StockAlertConfig> configs = stockAlertConfigService.list(
                new LambdaQueryWrapper<StockAlertConfig>()
                        .eq(StockAlertConfig::getActive, true)
                        .eq(StockAlertConfig::getEnableExpiryAlert, true)
                        .eq(StockAlertConfig::getDeleted, 0));
        if (configs.isEmpty()) {
            return;
        }

        // 商品 → 临期天数；productId 为空视为租户级配置
        Map<Long, Integer> daysByProduct = new HashMap<>();
        boolean hasTenantWide = false;
        int tenantWideDays = 0;
        for (StockAlertConfig config : configs) {
            int days = expiryDaysOf(config);
            if (config.getProductId() == null) {
                hasTenantWide = true;
                tenantWideDays = Math.max(tenantWideDays, days);
            } else {
                daysByProduct.merge(config.getProductId(), days, Math::max);
            }
        }

        Date now = java.sql.Date.valueOf(today);
        Map<Long, BatchNumber> expiring = new LinkedHashMap<>();
        Set<Integer> candidateDays = new TreeSet<>(daysByProduct.values());
        if (hasTenantWide) {
            candidateDays.add(tenantWideDays);
        }
        for (Integer days : candidateDays) {
            List<BatchNumber> rows;
            try {
                rows = batchNumberMapper.selectExpiringBatches(days, now);
            } catch (Exception e) {
                log.warn("查询临期批次失败: tenant={}, days={}, error={}", tenantId, days, e.getMessage());
                continue;
            }
            for (BatchNumber batch : rows) {
                if (!inScope(batch, daysByProduct, hasTenantWide, tenantWideDays, today)) {
                    continue;
                }
                expiring.putIfAbsent(batch.getId(), batch);
            }
        }

        List<BatchNumber> expiredRows;
        try {
            expiredRows = batchNumberMapper.selectExpiredBatches(now);
        } catch (Exception e) {
            log.warn("查询过期批次失败: tenant={}, error={}", tenantId, e.getMessage());
            expiredRows = new ArrayList<>();
        }
        Map<Long, BatchNumber> expired = new LinkedHashMap<>();
        for (BatchNumber batch : expiredRows) {
            if (batch == null || batch.getId() == null) {
                continue;
            }
            // 过期告警只要求该商品/租户启用了效期提示，不再受临期天数限制
            if (!hasTenantWide && !daysByProduct.containsKey(batch.getProductId())) {
                continue;
            }
            expired.putIfAbsent(batch.getId(), batch);
        }

        List<BatchNumber> newExpiring = new ArrayList<>();
        for (BatchNumber batch : expiring.values()) {
            if (dedup.markIfFirst(tenantId, batch.getId(),
                    ExpiryAlertDedup.TYPE_EXPIRING, today)) {
                newExpiring.add(batch);
            }
        }
        List<BatchNumber> newExpired = new ArrayList<>();
        for (BatchNumber batch : expired.values()) {
            if (dedup.markIfFirst(tenantId, batch.getId(),
                    ExpiryAlertDedup.TYPE_EXPIRED, today)) {
                newExpired.add(batch);
            }
        }
        if (newExpiring.isEmpty() && newExpired.isEmpty()) {
            return;
        }

        LocalDate nearestExpiry = nearestExpiry(newExpiring, newExpired);
        // 结构化摘要：租户 / 批次数 / 最近到期日。暂无通知通道，见类注释。
        log.warn("[批次效期预警] tenant={} 新增临期批次={} 新增过期批次={} 最近到期日={}",
                tenantId, newExpiring.size(), newExpired.size(), nearestExpiry);
        if (log.isDebugEnabled()) {
            for (BatchNumber batch : newExpiring) {
                log.debug("[批次效期预警] tenant={} 临期 batchId={} batchNo={} product={} 到期日={}",
                        tenantId, batch.getId(), batch.getBatchNo(), batch.getProductName(),
                        batch.getExpirationDate());
            }
            for (BatchNumber batch : newExpired) {
                log.debug("[批次效期预警] tenant={} 过期 batchId={} batchNo={} product={} 到期日={}",
                        tenantId, batch.getId(), batch.getBatchNo(), batch.getProductName(),
                        batch.getExpirationDate());
            }
        }
    }

    /** 配置的临期天数；空值/非正数按默认 30 天处理。 */
    private static int expiryDaysOf(StockAlertConfig config) {
        Integer days = config.getExpiryAlertDays();
        return days != null && days > 0 ? days : DEFAULT_EXPIRY_ALERT_DAYS;
    }

    /** 批次是否在配置范围内（商品级优先，其次租户级），且未超过该商品自己的预警天数。 */
    private static boolean inScope(BatchNumber batch, Map<Long, Integer> daysByProduct,
                                   boolean hasTenantWide, int tenantWideDays, LocalDate today) {
        if (batch == null || batch.getId() == null || batch.getExpirationDate() == null) {
            return false;
        }
        Integer allowedDays = daysByProduct.get(batch.getProductId());
        if (allowedDays == null) {
            if (!hasTenantWide) {
                return false;
            }
            allowedDays = tenantWideDays;
        }
        return !batch.getExpirationDate().isAfter(today.plusDays(allowedDays));
    }

    private static LocalDate nearestExpiry(List<BatchNumber> expiring, List<BatchNumber> expired) {
        LocalDate nearest = null;
        for (BatchNumber batch : expiring) {
            nearest = earlier(nearest, batch.getExpirationDate());
        }
        for (BatchNumber batch : expired) {
            nearest = earlier(nearest, batch.getExpirationDate());
        }
        return nearest;
    }

    private static LocalDate earlier(LocalDate current, LocalDate candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isBefore(current) ? candidate : current;
    }
}
