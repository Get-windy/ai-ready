package cn.aiedge.mall.job;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.erp.b2b.model.MallSubscription;
import cn.aiedge.erp.b2b.service.MallSubscriptionService;
import cn.aiedge.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 商城订阅到期提醒（站内信）。
 *
 * <p>提醒节奏：到期前 30 / 15 / 7 天各一次，最后 7 天每天一次；
 * 用 {@code last_reminder_date} 去重，一天最多一条。
 * 企业版（无到期）不参与。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MallSubscriptionReminderJob {

    private final MallSubscriptionService subscriptionService;
    private final TenantMapper tenantMapper;
    private final NotificationService notificationService;

    @Scheduled(cron = "0 0 9 * * ?")
    public void remindExpiring() {
        LocalDate today = LocalDate.now();
        List<MallSubscription> expiring;
        try {
            expiring = subscriptionService.listExpiring(30);
        } catch (Exception e) {
            log.warn("商城订阅到期提醒：读取待提醒订阅失败: {}", e.getMessage());
            return;
        }
        for (MallSubscription sub : expiring) {
            try {
                if (sub.getExpireTime() == null) {
                    continue;
                }
                if (today.equals(sub.getLastReminderDate())) {
                    continue;
                }
                long days = ChronoUnit.DAYS.between(today, sub.getExpireTime().toLocalDate());
                if (days < 0) {
                    continue; // 已过期的由商城许可闸门拦截，不再每天提醒
                }
                boolean remind = days <= 7 || days == 30 || days == 15;
                if (!remind) {
                    continue;
                }
                SysTenant tenant = tenantMapper.selectById(sub.getTenantId());
                if (tenant == null || tenant.getAdminUserId() == null) {
                    continue;
                }
                String title = days == 0 ? "商城订阅今天到期" : "商城订阅将在 " + days + " 天后到期";
                String content = "您的商城订阅将于 " + sub.getExpireTime().toLocalDate()
                        + " 到期。请在「交易 → 商城管理 → 商城订阅」完成续订或购买，"
                        + "到期后商城将暂停使用。";
                notificationService.sendSiteMessage(tenant.getAdminUserId(), title, content);
                subscriptionService.markReminded(sub.getId(), today);
                log.info("商城订阅到期提醒已发送: tenantId={}, days={}", sub.getTenantId(), days);
            } catch (Exception e) {
                log.warn("商城订阅到期提醒失败: subscriptionId={}, {}", sub.getId(), e.getMessage());
            }
        }
    }
}
