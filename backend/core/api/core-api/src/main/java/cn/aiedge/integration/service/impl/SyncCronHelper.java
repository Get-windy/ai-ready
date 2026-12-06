package cn.aiedge.integration.service.impl;

import org.springframework.scheduling.support.CronExpression;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 5 段 crontab → 下次执行时刻。
 *
 * <p><b>为什么需要它</b>：同步配置的 {@code sync_cron} 是**标准 5 段 crontab**
 * （分 时 日 月 周，引擎用 APScheduler 的 {@code CronTrigger.from_crontab} 解析），
 * 而 Spring 的 {@link CronExpression} 是**6 段**（秒开头）。直接把 5 段串丢给 Spring
 * 会抛 {@code IllegalArgumentException} —— 2026-10-18 那次「保存配置 500」就是这么来的。</p>
 *
 * <p>所以这里做一次**口径转换**：补一个 {@code 0} 秒位再交给 Spring 解析，
 * 与 {@code SyncConfigServiceImpl#isValidCrontab5}（自己的 5 段校验）配合使用：
 * 先按引擎口径校验，过了再补秒位交给 Spring 算下一次。</p>
 *
 * <p>两处取值域有一处差异，已知且**刻意保留**：星期字段里 Spring 的 {@code 0/7} 都表示周日
 * （与 crontab 一致），而引擎 APScheduler 的 {@code 0} 是周一 —— 所以 {@code 0 2 * * 0}
 * 在本文算出来是「周日 02:00」，引擎实际跑在「周一 02:00」。算 nextRunAt 只是给人看
 * 「下次大概什么时候跑」，为此去改引擎调度语义得不偿失；如果哪天真要对齐，
 * 应当改引擎侧（以 crontab 标准为准），而不是让这里跟着歪。</p>
 *
 * <p><b>时区</b>：一律按 {@code Asia/Shanghai} 计算 —— 租户看到的「每天 02:00」
 * 指的是北京时间 02:00，服务器在哪个时区都不该改变这个含义。</p>
 */
public final class SyncCronHelper {

    /** 业务时区：租户写 cron 的默认语义（与引擎调度器的口径一致） */
    public static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");

    private SyncCronHelper() {
    }

    /**
     * 计算下一次执行时刻。
     *
     * @param crontab5 5 段 crontab（分 时 日 月 周）
     * @param base     起算时刻（业务时区下的本地时间）；{@code null} = 现在
     * @return 下次执行时刻；表达式非法、或**永远不再触发**（如 {@code 0 0 30 2 *} 的 2 月 30 日，
     *         Spring 返回 null）时返回 {@code null}
     */
    public static LocalDateTime next(String crontab5, LocalDateTime base) {
        String expression = toSpringExpression(crontab5);
        if (expression == null) {
            return null;
        }
        try {
            CronExpression parsed = CronExpression.parse(expression);
            ZonedDateTime from = (base == null ? LocalDateTime.now(CN_ZONE) : base)
                    .atZone(CN_ZONE);
            ZonedDateTime next = parsed.next(from);
            return next == null ? null : next.toLocalDateTime();
        } catch (Exception e) {
            // 非法表达式 / Spring 拒绝的字段组合：返回 null，由调用方把原因写进 cronError，
            // 绝不把「cron 写错了」升级成一次 500（页面要能继续显示其它配置）
            return null;
        }
    }

    /**
     * 5 段 crontab → Spring 的 6 段表达式（补秒位 {@code 0}）；不是 5 段则返回 {@code null}。
     *
     * <p>{@code 0 2 * * *} → {@code 0 0 2 * * *}（每天 02:00）</p>
     */
    public static String toSpringExpression(String crontab5) {
        if (crontab5 == null) {
            return null;
        }
        String trimmed = crontab5.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length != 5) {
            return null;
        }
        return "0 " + String.join(" ", parts);
    }
}
