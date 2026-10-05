package cn.aiedge.base.log;

import cn.aiedge.base.vo.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 错误报告控制器 — 接收前端错误上报并提供查询接口
 *
 * <p>本控制器是「外部上报」的唯一入口：{@link #reportError} 收到的前端载荷不可信，
 * 交 {@link ErrorLogService#logFrontendError} 时由服务端**强制匿名**（剥离身份/凭据字段、
 * 不记 IP），落 {@code <日志根>/reports/}；与后端自身异常（{@code GlobalExceptionHandler}
 * 经 {@code logException} 落 {@code <日志根>/errors/}）分目录。改这里前请先确认改的是哪条链路。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/error-report")
@RequiredArgsConstructor
@Tag(name = "错误报告", description = "前端错误上报及错误日志查询")
public class ErrorReportController {

    private final ErrorLogService errorLogService;

    @PostMapping
    @Operation(summary = "接收前端错误上报")
    public Result<Void> reportError(
            @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> errors = (List<Map<String, Object>>) body.getOrDefault("errors", Collections.emptyList());
            @SuppressWarnings("unchecked")
            Map<String, Object> environment = (Map<String, Object>) body.getOrDefault("environment", Collections.emptyMap());

            String userAgent = environment != null ? (String) environment.getOrDefault("userAgent", "") : "";
            String pageUrl = environment != null ? (String) environment.getOrDefault("url", "") : "";

            for (Map<String, Object> err : errors) {
                String type = (String) err.getOrDefault("type", "unknown");
                String message = extractErrorMessage(err);
                String stack = (String) err.getOrDefault("stack", "");
                String url = (String) err.getOrDefault("url", pageUrl);
                String ua = (String) err.getOrDefault("userAgent", userAgent);
                String ts = (String) err.getOrDefault("timestamp", "");

                @SuppressWarnings("unchecked")
                Map<String, Object> extra = (Map<String, Object>) err.getOrDefault("extra", null);

                errorLogService.logFrontendError(type, message, stack, url, ua, extra);
            }

            log.debug("[ErrorReport] 接收前端错误上报: {} 条", errors.size());
            return Result.success();
        } catch (Exception e) {
            log.warn("[ErrorReport] 处理前端错误上报失败: {}", e.getMessage());
            return Result.fail(400, "无效的错误报告数据");
        }
    }

    /**
     * 从错误 Map 中提取错误消息
     */
    private String extractErrorMessage(Map<String, Object> err) {
        Object error = err.get("error");
        if (error instanceof String) {
            return (String) error;
        }
        if (error instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> errMap = (Map<String, Object>) error;
            String msg = (String) errMap.get("message");
            if (msg != null) return msg;
            msg = (String) errMap.get("error");
            if (msg != null) return msg;
            return errMap.toString();
        }
        if (error != null) {
            return error.toString();
        }
        return (String) err.getOrDefault("message", "未知错误");
    }

    @SaCheckPermission("log:error-report:list")
    @GetMapping("/recent")
    @Operation(summary = "获取最近错误列表")
    public Result<List<ErrorLogEntry>> getRecentErrors(
            @Parameter(description = "条数限制") @RequestParam(defaultValue = "50") int limit) {
        return Result.success(errorLogService.getRecentErrors(limit));
    }

    /**
     * 按日期范围查询错误日志（支持关键字 + 服务端分页）。
     *
     * <p><b>向后兼容</b>：startDate/endDate 仍为必填；level/source 语义不变；
     * keyword/page/pageSize 均为可选。旧调用方只传 startDate/endDate/level/source/limit 时，
     * limit 会被当作每页大小、page 取 1 —— 拿到的是「前 limit 条」，与历史语义等价
     * （唯一差异：返回体由扁平数组升级为 records+total 结构，且结果按时间新→旧排序）。
     * 本端点全仓唯一消费方是前端错误日志页，已同步改造。</p>
     */
    @SaCheckPermission("log:error-report:list")
    @GetMapping("/query")
    @Operation(summary = "按日期范围查询错误日志（支持关键字 + 服务端分页）")
    public Result<ErrorLogService.ErrorLogQueryResult> queryErrors(
            @Parameter(description = "开始日期") @RequestParam @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate startDate,
            @Parameter(description = "结束日期") @RequestParam @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate endDate,
            @Parameter(description = "级别过滤") @RequestParam(required = false) String level,
            @Parameter(description = "来源过滤") @RequestParam(required = false) String source,
            @Parameter(description = "关键字（匹配 message / type / stackTrace，大小写不敏感）")
            @RequestParam(required = false) String keyword,
            @Parameter(description = "页码，从 1 开始") @RequestParam(defaultValue = "1") int page,
            @Parameter(description = "每页大小") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "旧版「条数上限」参数，向后兼容；仅当未传 pageSize 时作为每页大小")
            @RequestParam(required = false) Integer limit) {
        // 未传 pageSize 时回落到旧 limit（再回落默认 200），保证老调用方不传新参数时行为不变
        int size = pageSize != null && pageSize > 0 ? pageSize
                : (limit != null && limit > 0 ? limit : 200);
        return Result.success(errorLogService.queryErrors(startDate, endDate, level, source, keyword, page, size));
    }

    /**
     * 错误日志统计信息（历史字段 + level 分布 / 按天趋势 / 同错聚合 Top N）。
     *
     * <p>trendDays / topN 均可选，不传走默认（7 天 / 10 条），历史调用方行为不受影响。</p>
     */
    @SaCheckPermission("log:error-report:stats")
    @GetMapping("/statistics")
    @Operation(summary = "错误日志统计信息（含 level 分布 / 趋势 / 同错聚合 Top N）")
    public Result<Map<String, Object>> getStatistics(
            @Parameter(description = "趋势窗口天数（含今天），默认 7，上限 30")
            @RequestParam(defaultValue = "7") int trendDays,
            @Parameter(description = "同错聚合 Top N，默认 10，上限 100")
            @RequestParam(defaultValue = "10") int topN) {
        return Result.success(errorLogService.getStatistics(trendDays, topN));
    }
}
