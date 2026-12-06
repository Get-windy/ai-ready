package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.ipaas.service.IpaasPaging;
import cn.aiedge.integration.mapper.SyncHistoryMapper;
import cn.aiedge.integration.model.SyncHistory;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同步历史控制器
 *
 * <p><b>租户隔离</b>：同步历史含外部账号、单据量等经营信息，必须按会话租户过滤。
 * Mapper 是手写 SQL，不会被多租户插件改写，故租户条件在此显式传入。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-history")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "同步历史", description = "查看同步执行记录")
public class SyncHistoryController {

    /** 本系统按中国时区解释「不带时区的日期时间」 */
    private static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");

    private final SyncHistoryMapper historyMapper;

    @SaCheckPermission("system:dataimport:list")
    @GetMapping
    @Operation(summary = "查询本租户最近的同步历史（所有配置）")
    public ResponseEntity<ApiResponse<List<SyncHistory>>> listRecent() {
        return ResponseEntity.ok(ApiResponse.success(historyMapper.selectRecent(currentTenantId())));
    }

    /**
     * 按配置查同步历史，支持**时间区间 / 状态 / 单据类型 / 分页**。
     *
     * <h3>兼容性（重要）</h3>
     * <p>过去这个端点返回的是 {@code ApiResponse<List<SyncHistory>>}（最近 50 条）。
     * 现在统一返回 {@code {records, total, current, size, pages}}（与全站分页口径一致）。
     * 前端表格组件本来就按分页对象读（{@code data.records}），**但老调用方**若直接当数组用会读不到 ——
     * 所以这里保留一条「无筛选参数」的快路径：不带任何参数时仍按「最近 50 条」取数，
     * 再包成同一套结构，{@code total} 取实际条数（不是全表计数），语义与改造前一致。</p>
     *
     * <h3>四个筛选参数的口径</h3>
     * <ul>
     *   <li>{@code from} / {@code to}：{@code yyyy-MM-dd} 或 {@code yyyy-MM-dd HH:mm:ss}（也接受 ISO {@code T}）。
     *       只给日期时：{@code from} 取当天 00:00（闭区间），{@code to} 取**次日** 00:00（开区间）——
     *       用户的直觉是「选到 10-18 就该包含 10-18 全天」，写成 {@code <= 10-18 00:00} 会整天丢失。</li>
     *   <li>{@code status}：running / success / failed / partial / cancelled / skipped；未知值按「不过滤」处理。</li>
     *   <li>{@code billType}：单据类型编码（601 等），基础资料行是 {@code master:xxx}。</li>
     *   <li>{@code pageNum} / {@code pageSize}：缺省 1 / 20；{@code pageSize} 上限 500（与全站一致）。</li>
     * </ul>
     *
     * <p>参数一旦给了任何一个（哪怕只是 {@code pageNum}），就走「筛选 + 分页 + 真计数」这条路。</p>
     */
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/config/{configId}")
    @Operation(summary = "查询指定配置的同步历史（可按时段/状态/单据类型筛选并分页）")
    public ResponseEntity<ApiResponse<Map<String, Object>>> listByConfig(
            @PathVariable Long configId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String billType,
            @RequestParam(required = false) Integer pageNum,
            @RequestParam(required = false) Integer pageSize) {
        Long tenantId = currentTenantId();
        LocalDateTime fromTime = parseEdge(from, false);
        LocalDateTime toTime = parseEdge(to, true);
        String normalizedStatus = normalizeStatus(status);
        String normalizedBillType = blankToNull(billType);

        boolean noFilter = fromTime == null && toTime == null && normalizedStatus == null
                && normalizedBillType == null && pageNum == null && pageSize == null;
        if (noFilter) {
            // 老口径「最近 50 条」：不计数全表（历史表可以很大，为一次兼容查询扫全表不值），
            // total 就取实际返回条数 —— 这就是老调用方眼里的「这次一共有这么多行」。
            List<SyncHistory> rows = historyMapper.selectByConfigId(tenantId, configId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("records", rows);
            body.put("total", (long) rows.size());
            body.put("current", 1L);
            body.put("size", (long) rows.size());
            body.put("pages", rows.isEmpty() ? 0L : 1L);
            return ResponseEntity.ok(ApiResponse.success(body));
        }

        long total = historyMapper.countByConfig(tenantId, configId, fromTime, toTime,
                normalizedStatus, normalizedBillType);
        List<SyncHistory> rows = historyMapper.selectByConfigPage(tenantId, configId, fromTime, toTime,
                normalizedStatus, normalizedBillType,
                IpaasPaging.normalizePageSize(pageSize), IpaasPaging.offset(pageNum, pageSize));
        return ResponseEntity.ok(ApiResponse.success(IpaasPaging.page(rows, total, pageNum, pageSize)));
    }

    /** 当前会话租户；取不到时返回 -1（不匹配任何行，宁可空列表也不跨租户泄漏） */
    private Long currentTenantId() {
        try {
            Object tenantId = StpUtil.getSession().get("tenantId");
            if (tenantId instanceof Number) {
                return ((Number) tenantId).longValue();
            }
        } catch (Exception ignored) {
            // 未登录由 @SaCheckLogin 拦截
        }
        return -1L;
    }

    /**
     * 解析区间端点。支持 {@code yyyy-MM-dd}、{@code yyyy-MM-dd HH:mm:ss}、ISO-8601（带 Z / 偏移量）。
     *
     * @param endExclusive true 且只给了日期时取次日 00:00（半开区间的右端点）
     * @return 解析不了返回 {@code null}（当作「不筛选」，而不是把整页打成 400 ——
     *         地址栏里的脏参数不该让人看不到任何数据）
     */
    static LocalDateTime parseEdge(String raw, boolean endExclusive) {
        String text = blankToNull(raw);
        if (text == null) {
            return null;
        }
        // 允许前端把空格编成 +（query 里的空格编码成 +，解回来还是空格；两种都当空格处理）
        String normalized = text.replace('+', ' ').trim();
        // 带时区的 ISO 串（2026-10-18T02:00:00Z / 2026-10-18T02:00:00+08:00）：
        // 按**绝对时刻**换算到本系统时区，避免「同一个瞬间两种字符串查出不同结果」
        try {
            if (normalized.endsWith("Z")) {
                return LocalDateTime.ofInstant(Instant.parse(normalized), CN_ZONE);
            }
            if (hasOffset(normalized)) {
                return LocalDateTime.ofInstant(
                        java.time.OffsetDateTime.parse(normalized).toInstant(), CN_ZONE);
            }
        } catch (Exception ignored) {
            // 不是合法的带时区串：落到下面按本地时间宽松解析
        }
        String iso = normalized.replace(' ', 'T');
        try {
            // 只给日期
            if (iso.length() <= 10) {
                LocalDate day = LocalDate.parse(iso);
                return endExclusive ? day.plusDays(1).atStartOfDay() : day.atStartOfDay();
            }
            LocalDateTime exact = LocalDateTime.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            // 给了具体时刻就按它算：右端点保持「不开区间」（用户说的是"到 10-18 08:00"）
            return exact;
        } catch (Exception e) {
            return null;
        }
    }

    /** 是否带时区偏移（形如 +08:00 / -05:00 的尾部） */
    private static boolean hasOffset(String text) {
        if (text.length() < 6) {
            return false;
        }
        String tail = text.substring(text.length() - 6);
        return (tail.charAt(0) == '+' || tail.charAt(0) == '-') && tail.charAt(3) == ':';
    }

    /**
     * 同步状态归一：未知值当「不过滤」。
     *
     * <p>与错误队列同一取舍：一个脏参数把整页打成空/400 只会让人去改地址栏，
     * 不会帮他看到数据，所以宁可宽松。</p>
     */
    static String normalizeStatus(String raw) {
        String text = blankToNull(raw);
        if (text == null) {
            return null;
        }
        String value = text.toLowerCase(java.util.Locale.ROOT);
        return switch (value) {
            case "running", "success", "failed", "partial", "cancelled", "skipped" -> value;
            default -> null;
        };
    }

    private static String blankToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        return text.isEmpty() ? null : text;
    }
}
