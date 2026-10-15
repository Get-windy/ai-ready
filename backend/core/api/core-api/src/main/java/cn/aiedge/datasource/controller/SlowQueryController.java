package cn.aiedge.datasource.controller;

import cn.aiedge.datasource.model.SlowQuery;
import cn.aiedge.datasource.service.SlowQueryService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 慢查询控制器
 */
@RestController
@RequestMapping("/api/data-source/slow-query")
@RequiredArgsConstructor
@Tag(name = "慢查询管理", description = "数据库慢查询监控管理")
public class SlowQueryController {

    private final SlowQueryService slowQueryService;

    @GetMapping("/list")
    @SaCheckPermission("datasource:slowquery:list")
    @Operation(summary = "获取慢查询列表")
    public ResponseEntity<Map<String, Object>> list(
            @RequestParam(required = false) Long dataSourceId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long threshold,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateStart,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateEnd,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestHeader(value = "X-Tenant-Id", required = false) Long tenantId) {

        // 关键字/耗时/执行时间全部下推 SQL：过滤在分页之前完成，total 与返回行数不再错位
        List<SlowQuery> allQueries = slowQueryService.list(
                dataSourceId, tenantId, keyword, threshold, dayStart(dateStart), dayEnd(dateEnd));
        int total = allQueries.size();
        int fromIndex = (page - 1) * pageSize;
        int toIndex = Math.min(fromIndex + pageSize, total);
        List<SlowQuery> records = fromIndex >= total ? List.of() : allQueries.subList(fromIndex, toIndex);

        return ResponseEntity.ok(Map.of(
                "records", records,
                "total", total,
                "current", page,
                "size", pageSize,
                "pages", (total + pageSize - 1) / pageSize
        ));
    }

    @GetMapping("/export")
    @SaCheckPermission("datasource:slowquery:export")
    @Operation(summary = "导出慢查询")
    public ResponseEntity<Map<String, Object>> export(
            @RequestParam(required = false) Long dataSourceId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long threshold,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateStart,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateEnd,
            @RequestHeader(value = "X-Tenant-Id", required = false) Long tenantId) {

        List<SlowQuery> allQueries = slowQueryService.export(
                dataSourceId, tenantId, keyword, threshold, dayStart(dateStart), dayEnd(dateEnd));
        return ResponseEntity.ok(Map.of(
                "success", true,
                "records", allQueries,
                "total", allQueries.size()
        ));
    }

    /** 日期起 → 当天 00:00:00（含首日） */
    private LocalDateTime dayStart(LocalDate date) {
        return date == null ? null : date.atStartOfDay();
    }

    /** 日期止 → **次日零点**（"含尾日"的半开区间上界，调用方用 {@code lt}，见 AI_DEVELOPER_RULES.md §12.2） */
    private LocalDateTime dayEnd(LocalDate date) {
        return date == null ? null : date.plusDays(1).atStartOfDay();
    }
}
