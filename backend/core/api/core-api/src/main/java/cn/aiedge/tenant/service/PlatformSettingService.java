package cn.aiedge.tenant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 平台级可配置项（sys_platform_setting）：试用月数、AI Token 单价/预警阈值等。
 * 平台后台修改后立即生效，不需要重启。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformSettingService {

    private final JdbcTemplate jdbcTemplate;

    public String getString(String key, String defaultValue) {
        try {
            String value = jdbcTemplate.queryForObject(
                    "SELECT setting_value FROM sys_platform_setting WHERE setting_key = ?",
                    String.class, key);
            return value == null || value.isBlank() ? defaultValue : value;
        } catch (Exception e) {
            log.debug("平台配置 {} 读取失败，使用默认值 {}", key, defaultValue);
            return defaultValue;
        }
    }

    public int getInt(String key, int defaultValue) {
        try {
            return Integer.parseInt(getString(key, String.valueOf(defaultValue)).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public void set(String key, String value, String description) {
        jdbcTemplate.update("""
                INSERT INTO sys_platform_setting (setting_key, setting_value, description, update_time)
                VALUES (?, ?, ?, now())
                ON CONFLICT (setting_key)
                DO UPDATE SET setting_value = EXCLUDED.setting_value,
                              description = COALESCE(EXCLUDED.description, sys_platform_setting.description),
                              update_time = now()
                """, key, value, description);
    }

    /** 新租户免费试用月数，默认 3。 */
    public int getTrialMonths() {
        return Math.max(0, Math.min(36, getInt("tenant.trial.months", 3)));
    }

    /** AI Token 市场价（分/千 tokens），默认 2 分（0.02 元/千）。 */
    public long getAiTokenPricePer1kFen() {
        return Math.max(1L, (long) getInt("ai.token.price_per_1k_fen", 2));
    }

    /** AI Token 余额预警阈值（百分比），默认 20%。 */
    public int getAiTokenAlertPercent() {
        return Math.max(1, Math.min(90, getInt("ai.token.alert_percent", 20)));
    }
}
