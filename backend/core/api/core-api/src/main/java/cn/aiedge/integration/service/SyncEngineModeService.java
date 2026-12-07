package cn.aiedge.integration.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 外链同步执行端（生产端 / 本地端）的持久化。
 *
 * <p>为什么是全局单行：同一时刻只应该有一个引擎在写生产库。执行端是**部署级**选择，
 * 不是某个租户的同步配置；放在 {@code sync_data_source} 里会被租户隔离语义带偏。</p>
 *
 * <p>读取失败（老库还没跑迁移 / 表被误删）回落 {@code production} —— 保持改造前行为，
 * 不因为一个设置项读不到就阻断外链同步。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SyncEngineModeService {

    public static final String PRODUCTION = "production";
    public static final String ONPREM = "onprem";

    private final JdbcTemplate jdbcTemplate;

    public String getMode() {
        try {
            String mode = jdbcTemplate.queryForObject(
                    "select mode from sync_engine_mode where id = 1", String.class);
            return normalize(mode);
        } catch (Exception e) {
            log.warn("读取同步引擎执行端失败，回落 production: {}", e.getMessage());
            return PRODUCTION;
        }
    }

    public void setMode(String mode, Long userId) {
        String normalized = normalize(mode);
        jdbcTemplate.update(
                "insert into sync_engine_mode(id, mode, updated_by, updated_at) "
                        + "values (1, ?, ?, now()) "
                        + "on conflict (id) do update set mode = excluded.mode, "
                        + "updated_by = excluded.updated_by, updated_at = now()",
                normalized, userId);
        log.warn("同步引擎执行端已切换为 {}（operator={}）", normalized, userId);
    }

    public static boolean isValid(String mode) {
        String text = mode == null ? "" : mode.trim();
        return PRODUCTION.equalsIgnoreCase(text) || ONPREM.equalsIgnoreCase(text);
    }

    public static String normalize(String mode) {
        return ONPREM.equalsIgnoreCase(mode == null ? "" : mode.trim()) ? ONPREM : PRODUCTION;
    }
}
