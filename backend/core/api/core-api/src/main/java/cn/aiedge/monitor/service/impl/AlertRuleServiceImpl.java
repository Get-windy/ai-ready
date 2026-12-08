package cn.aiedge.monitor.service.impl;

import cn.aiedge.monitor.mapper.AlertHistoryMapper;
import cn.aiedge.monitor.mapper.AlertRuleMapper;
import cn.aiedge.monitor.model.AlertHistory;
import cn.aiedge.monitor.model.AlertRule;
import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.service.MessageService;
import cn.aiedge.monitor.service.AlertRuleService;
import cn.aiedge.webhook.dto.WebhookPayload;
import cn.aiedge.webhook.entity.Webhook;
import cn.aiedge.webhook.service.WebhookService;
import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AlertRuleServiceImpl implements AlertRuleService {

    /** 平台级告警（无接收人账号、由指标采集线程触发）归属的平台租户。 */
    private static final long PLATFORM_TENANT_ID = 1L;

    private final AlertRuleMapper alertRuleMapper;
    private final AlertHistoryMapper alertHistoryMapper;

    /**
     * 平台消息底座：邮件/短信告警统一走它，而不是在本类里直接连 SMTP 或短信网关。
     * 底座负责落 {@code sys_message} → 由 {@code MessageSendTask} 消费发送，
     * 并统一承担重试与发送状态留痕。core-base 是核心模块，此 bean 必然存在。
     */
    private final MessageService messageService;

    /**
     * 同一指标的告警**静默期**（分钟）。
     *
     * <p>为什么必须有：本类的 {@code checkAndAlert} 由指标采集链路调用（见
     * {@code SystemMonitorServiceImpl#getCurrentMetrics}），而实时指标是**每 30 秒**采一次。
     * 若 CPU 持续 95%，没有静默期就会每 30 秒往 {@code sys_alert_history} 插一条 —— 一天 2880 条，
     * 把告警历史表变成噪声。</p>
     */
    private static final int SILENCE_MINUTES = 5;

    /**
     * 真实的Webhook服务，可选注入。
     * 未加载 core-notification 模块或未配置时该字段为 null，此时退回日志模拟通知。
     */
    @Autowired(required = false)
    private WebhookService webhookService;

    @Override
    public AlertRule createRule(AlertRule rule) {
        LocalDateTime now = LocalDateTime.now();
        rule.setCreateTime(now);
        rule.setUpdateTime(now);
        rule.setEnabled(true);
        rule.setDeleted(0);
        alertRuleMapper.insert(rule);
        log.info("创建告警规则: {}", rule.getRuleName());
        return rule;
    }

    @Override
    public AlertRule updateRule(AlertRule rule) {
        AlertRule existing = alertRuleMapper.selectById(rule.getId());
        if (existing == null) {
            throw new IllegalArgumentException("Rule not found: " + rule.getId());
        }
        rule.setCreateTime(existing.getCreateTime());
        rule.setUpdateTime(LocalDateTime.now());
        rule.setDeleted(existing.getDeleted());
        alertRuleMapper.updateById(rule);
        log.info("更新告警规则: {}", rule.getId());
        return rule;
    }

    @Override
    public boolean deleteRule(Long ruleId) {
        AlertRule rule = alertRuleMapper.selectById(ruleId);
        if (rule != null) {
            rule.setDeleted(1);
            rule.setUpdateTime(LocalDateTime.now());
            alertRuleMapper.updateById(rule);
            log.info("删除告警规则: {}", ruleId);
            return true;
        }
        return false;
    }

    @Override
    public AlertRule getRule(Long ruleId) {
        return alertRuleMapper.selectById(ruleId);
    }

    @Override
    public List<AlertRule> getEnabledRules(Long tenantId) {
        LambdaQueryWrapper<AlertRule> wrapper = new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getDeleted, 0)
                .eq(AlertRule::getEnabled, true)
                .eq(tenantId != null, AlertRule::getTenantId, tenantId);
        return alertRuleMapper.selectList(wrapper);
    }

    /**
     * 指标是否处于静默期：{@code SILENCE_MINUTES} 分钟内已有同指标的告警记录。
     *
     * <p>用 {@code sys_alert_history} 而不是进程内 Map —— 后者在多实例部署下各算各的，
     * 且重启即失效。</p>
     *
     * <p>检查失败时按「不在静默期」处理（宁可多报，不可漏报）。</p>
     */
    private boolean isInSilencePeriod(String metricName) {
        try {
            LocalDateTime since = LocalDateTime.now().minusMinutes(SILENCE_MINUTES);
            Long cnt = alertHistoryMapper.selectCount(new LambdaQueryWrapper<AlertHistory>()
                    .eq(AlertHistory::getMetricName, metricName)
                    .ge(AlertHistory::getAlertTime, since));
            return cnt != null && cnt > 0;
        } catch (Exception e) {
            log.warn("[告警] 静默期检查失败，本次按「不在静默期」处理: metric={}, 原因={}", metricName, e.getMessage());
            return false;
        }
    }

    @Override
    public List<Map<String, Object>> checkAndAlert(String metricName, double value, Long tenantId) {
        List<Map<String, Object>> triggeredAlerts = new ArrayList<>();

        List<AlertRule> rules = getEnabledRules(tenantId).stream()
                .filter(r -> r.getMetricName().equals(metricName))
                .collect(Collectors.toList());

        for (AlertRule rule : rules) {
            if (rule.isTriggered(value)) {
                // 静默期：期内已有同指标告警则跳过，避免实时采集（30s 一次）把历史表刷爆
                if (isInSilencePeriod(metricName)) {
                    log.debug("[告警] 指标 {} 处于静默期（{} 分钟内已有记录），本次跳过", metricName, SILENCE_MINUTES);
                    continue;
                }
                String message = String.format("%s: %s = %.2f (threshold: %s %.2f)",
                        rule.getSeverity(), metricName, value, rule.getOperator(), rule.getThreshold());

                Map<String, Object> alert = new HashMap<>();
                alert.put("ruleId", rule.getId());
                alert.put("ruleName", rule.getRuleName());
                alert.put("metricName", metricName);
                alert.put("value", value);
                alert.put("threshold", rule.getThreshold());
                alert.put("severity", rule.getSeverity());
                alert.put("timestamp", LocalDateTime.now());
                alert.put("message", message);
                triggeredAlerts.add(alert);

                // 保存到数据库
                AlertHistory history = new AlertHistory();
                history.setRuleId(rule.getId());
                history.setRuleName(rule.getRuleName());
                history.setMetricName(metricName);
                history.setMetricValue(value);
                history.setThreshold(rule.getThreshold());
                history.setOperator(rule.getOperator());
                history.setSeverity(rule.getSeverity());
                history.setMessage(message);
                history.setTenantId(tenantId);
                history.setAlertTime(LocalDateTime.now());
                history.setAcknowledged(false);
                history.setResolved(false);
                alertHistoryMapper.insert(history);

                // 模拟发送通知
                sendNotification(rule, alert);
            }
        }

        return triggeredAlerts;
    }

    @Override
    public boolean enableRule(Long ruleId) {
        AlertRule rule = alertRuleMapper.selectById(ruleId);
        if (rule != null) {
            rule.setEnabled(true);
            rule.setUpdateTime(LocalDateTime.now());
            alertRuleMapper.updateById(rule);
            log.info("启用告警规则: {}", ruleId);
            return true;
        }
        return false;
    }

    @Override
    public boolean disableRule(Long ruleId) {
        AlertRule rule = alertRuleMapper.selectById(ruleId);
        if (rule != null) {
            rule.setEnabled(false);
            rule.setUpdateTime(LocalDateTime.now());
            alertRuleMapper.updateById(rule);
            log.info("禁用告警规则: {}", ruleId);
            return true;
        }
        return false;
    }

    @Override
    public List<Map<String, Object>> getAlertHistory(Long tenantId, int hours) {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(hours);

        LambdaQueryWrapper<AlertHistory> wrapper = new LambdaQueryWrapper<AlertHistory>()
                .eq(tenantId != null, AlertHistory::getTenantId, tenantId)
                .ge(AlertHistory::getAlertTime, cutoff)
                .orderByDesc(AlertHistory::getAlertTime);

        List<AlertHistory> histories = alertHistoryMapper.selectList(wrapper);

        return histories.stream().map(h -> {
            Map<String, Object> map = new HashMap<>();
            map.put("ruleId", h.getRuleId());
            map.put("ruleName", h.getRuleName());
            map.put("metricName", h.getMetricName());
            map.put("value", h.getMetricValue());
            map.put("threshold", h.getThreshold());
            map.put("severity", h.getSeverity());
            map.put("timestamp", h.getAlertTime());
            map.put("message", h.getMessage());
            return map;
        }).collect(Collectors.toList());
    }

    private void sendNotification(AlertRule rule, Map<String, Object> alert) {
        String notifyType = rule.getNotifyType();
        if (notifyType == null || notifyType.isEmpty()) {
            return;
        }

        String message = (String) alert.get("message");

        switch (notifyType.toLowerCase()) {
            case "email":
                sendEmailNotification(rule, alert);
                break;
            case "sms":
                sendSmsNotification(rule, alert);
                break;
            case "webhook":
                sendWebhookNotification(rule, alert);
                break;
            default:
                log.warn("[ALERT] 未知通知渠道 {}（规则 {}），本条告警仅落库、未外发",
                        notifyType, rule.getRuleName());
        }
    }

    /**
     * 邮件告警：投递到平台消息底座（落 sys_message，由 MessageSendTask 消费）。
     *
     * <p>2026-09-30 前这里只打一行日志就返回「成功」，规则配了邮件却收不到任何东西。</p>
     */
    private void sendEmailNotification(AlertRule rule, Map<String, Object> alert) {
        String targets = rule.getNotifyTargets();
        String message = (String) alert.get("message");
        if (targets == null || targets.isBlank()) {
            log.warn("[EMAIL] 告警规则 {} 未配置收件人，跳过", rule.getRuleName());
            return;
        }
        for (String addr : targets.split("[,;\\s]+")) {
            if (addr.isBlank()) {
                continue;
            }
            // 指标采集线程没有登录态，显式以平台租户身份落消息，避免无租户上下文被拒绝
            MyBatisPlusConfig.setTempTenantId(PLATFORM_TENANT_ID);
            try {
                // receiverId 传 null：告警收件人常是外部邮箱，不对应系统用户
                messageService.sendEmail(null, addr.trim(),
                        "[告警] " + rule.getRuleName(), message, "sys_alert_rule", rule.getId());
                log.info("[EMAIL] 告警已投递到消息底座: rule={} → {}", rule.getRuleName(), addr.trim());
            } catch (Exception e) {
                // 告警外发失败不应影响指标采集主流程
                log.error("[EMAIL] 告警投递失败: rule={} → {}", rule.getRuleName(), addr.trim(), e);
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }

    /** 短信告警：同 {@link #sendEmailNotification}，走底座 sendSms（网关未配置时由底座记录失败原因并重试） */
    private void sendSmsNotification(AlertRule rule, Map<String, Object> alert) {
        String targets = rule.getNotifyTargets();
        String message = (String) alert.get("message");
        if (targets == null || targets.isBlank()) {
            log.warn("[SMS] 告警规则 {} 未配置接收号码，跳过", rule.getRuleName());
            return;
        }
        for (String phone : targets.split("[,;\\s]+")) {
            if (phone.isBlank()) {
                continue;
            }
            // 指标采集线程没有登录态，显式以平台租户身份落消息（见 sendSms 的 fail-fast 租户校验）
            MyBatisPlusConfig.setTempTenantId(PLATFORM_TENANT_ID);
            try {
                messageService.sendSms(null, phone.trim(),
                        "[告警] " + rule.getRuleName(), message, "sys_alert_rule", rule.getId());
                log.info("[SMS] 告警已投递到消息底座: rule={} → {}", rule.getRuleName(), phone.trim());
            } catch (Exception e) {
                log.error("[SMS] 告警投递失败: rule={} → {}", rule.getRuleName(), phone.trim(), e);
            } finally {
                MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }

    /**
     * 发送Webhook告警通知。
     * 当存在真实的 WebhookService 且规则配置了目标URL时，通过 webhook 服务实际发送；
     * 否则退回原来的日志模拟通知。
     */
    private void sendWebhookNotification(AlertRule rule, Map<String, Object> alert) {
        String targets = rule.getNotifyTargets();
        String message = (String) alert.get("message");

        if (webhookService == null || targets == null || targets.trim().isEmpty()) {
            log.info("[WEBHOOK] Sending alert to {}: {}", targets, message);
            return;
        }

        for (String url : targets.split("[,;\\s]+")) {
            if (url.trim().isEmpty()) {
                continue;
            }
            Webhook webhook = new Webhook();
            webhook.setWebhookCode("ALERT" + IdUtil.fastSimpleUUID().substring(0, 8));
            webhook.setWebhookName("alert-" + rule.getRuleName());
            webhook.setTargetUrl(url.trim());
            webhook.setMethod("POST");
            webhook.setActive(true);
            webhook.setTimeout(10000);
            webhook.setMaxRetry(0);
            webhook.setRetryCount(0);

            WebhookPayload payload = new WebhookPayload();
            payload.setWebhookCode(webhook.getWebhookCode());
            payload.setModelName("sys_alert_rule");
            payload.setTriggerEvent("alert");
            payload.setRecordId(rule.getId());
            payload.setData(alert);
            payload.setTimestamp(LocalDateTime.now());

            try {
                webhookService.executeWebhook(webhook, payload);
                log.info("[WEBHOOK] Alert sent to {}: {}", url.trim(), message);
            } catch (Exception e) {
                log.error("[WEBHOOK] Failed to send alert to {}: {}", url.trim(), message, e);
            }
        }
    }
}
