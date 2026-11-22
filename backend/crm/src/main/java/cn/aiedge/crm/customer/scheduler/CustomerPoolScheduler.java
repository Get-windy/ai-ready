package cn.aiedge.crm.customer.scheduler;

import cn.aiedge.crm.customer.service.CustomerPoolService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 公海客户自动回收定时任务。
 *
 * <p>规则由租户配置 {@code crm.pool.auto-recovery-days} 决定（默认 60 天）：
 * 已分配客户在「最近成交 / 最近跟进 / 建档」中最晚日期超过该天数后自动退回公海。
 * 定时任务没有登录租户上下文，这里逐个租户设置临时租户后再执行，
 * 保证查询与写入都落在正确租户；多实例由全局 ScheduledLockAspect 加锁。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CustomerPoolScheduler {

    private final CustomerPoolService customerPoolService;
    private final JdbcTemplate jdbcTemplate;

    @Scheduled(cron = "0 30 3 * * ?")
    public void autoRecoveryDaily() {
        List<Long> tenantIds = jdbcTemplate.queryForList(
                "SELECT id FROM sys_tenant WHERE deleted = 0 AND status = 1", Long.class);
        for (Long tenantId : tenantIds) {
            cn.aiedge.base.config.MyBatisPlusConfig.setTempTenantId(tenantId);
            try {
                customerPoolService.autoRecovery(null);
            } catch (Exception e) {
                log.warn("租户 {} 公海自动回收失败: {}", tenantId, e.getMessage());
            } finally {
                cn.aiedge.base.config.MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }
}
