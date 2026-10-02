package cn.aiedge.common.utils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * 查询参数的宽松时间解析（全站唯一实现）。
 *
 * <p>页面统一发送 `yyyy-MM-dd HH:mm:ss`，但联调/脚本可能发送 ISO（`yyyy-MM-ddTHH:mm:ss`）或纯日期，
 * 故在此统一兼容；解析失败按「未传」处理，**不抛 400**，避免因格式差异打挂查询。</p>
 *
 * <p>原先本类放在 `cn.aiedge.trade.monitor` 下（API 监控页的包），
 * 结果 core-payment 的两处查询参数解析**误以为跨模块拿不到**而各自抄了一份（并留下了
 * "core-payment 不依赖 core-base 的 trade 包"这类与 pom 事实相反的注释）。
 * 现移到 `common.utils`：只要依赖 core-base 就能用，与业务包无关。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public final class TimeParsers {

    private static final DateTimeFormatter SPACE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter SPACE_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private TimeParsers() {
    }

    /** 宽松解析：yyyy-MM-dd HH:mm:ss / yyyy-MM-dd HH:mm / ISO / yyyy-MM-dd */
    public static LocalDateTime parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.trim().replace('T', ' ');
        if (value.endsWith("Z")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        int dot = value.indexOf('.');
        if (dot > 0) {
            value = value.substring(0, dot);
        }
        for (DateTimeFormatter formatter : new DateTimeFormatter[]{SPACE, SPACE_MINUTE}) {
            try {
                return LocalDateTime.parse(value, formatter);
            } catch (DateTimeParseException ignored) {
                // 继续尝试下一种格式
            }
        }
        try {
            return LocalDate.parse(value).atStartOfDay();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** 起始时间：未传 → 今日 00:00 */
    public static LocalDateTime startOfRange(String text) {
        LocalDateTime parsed = parse(text);
        return parsed != null ? parsed : LocalDate.now().atStartOfDay();
    }

    /** 结束时间：未传 → 明日 00:00；只传日期时补足为「当日结束」 */
    public static LocalDateTime endOfRange(String text) {
        LocalDateTime parsed = parse(text);
        if (parsed == null) {
            return LocalDate.now().plusDays(1).atStartOfDay();
        }
        return toRangeEnd(parsed);
    }

    /**
     * 结束时间（已解析值）：只传日期（00:00:00）时按「含当日」处理。
     *
     * <p>⚠️ 必须容忍 `to == null`：调用方写的是
     * {@code wrapper.lt(to != null, col, endOfRange(to))}，而 Java 会**先求值实参**再传参，
     * 即条件为 false（不筛结束时间）时 `endOfRange(null)` 仍会被执行 →
     * 若直接 `to.toLocalTime()` 则必抛
     * {@code NullPointerException: Cannot invoke "LocalDateTime.toLocalTime()" because "to" is null}，
     * 表现为默认查询（不传时间区间）直接 500。返回 null 表示不设上界。</p>
     *
     * <p>注意：不可写成 `endOfRange(null)` 字面量 —— 与 {@link #endOfRange(String)} 重载后
     * 该写法不再能推断类型（编译期报错），这正是想要的：调用方必须显式表达"是没传还是已解析"。</p>
     *
     * @param to 已解析的结束时间，可为 null
     * @return 纯日期则返回次日 00:00，否则原值；入参 null 时返回 null
     */
    public static LocalDateTime endOfRange(LocalDateTime to) {
        return to == null ? null : toRangeEnd(to);
    }

    private static LocalDateTime toRangeEnd(LocalDateTime value) {
        // 传的是纯日期（00:00:00）时，按「含当日」处理
        return value.toLocalTime().equals(LocalTime.MIDNIGHT) ? value.plusDays(1) : value;
    }
}
