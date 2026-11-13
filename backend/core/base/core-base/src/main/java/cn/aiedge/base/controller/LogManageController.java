package cn.aiedge.base.controller;

import cn.aiedge.base.entity.SysLoginLog;
import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.service.SysLoginLogService;
import cn.aiedge.base.service.SysOperLogService;
import cn.aiedge.base.vo.Result;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 日志管理控制器
 *
 * <p><b>⚠️ 本项目零调用方</b>：2026-09-18 的裁定（见 {@code cn.aiedge.audit.controller.SysLogStubController}
 * 的类注释）已说明「保留本类为平行实现、不接线」；2026-09-26 系统模块审计复核确认：全仓仅 javadoc 提及本类，
 * <b>无任何 Java 代码引用、前端 0 处调用</b>（前缀 {@code /api/system/log}）。
 * 在用的日志后端是 {@code SysLogStubController}（{@code /api/log}）。
 * <b>改日志逻辑前请先确认改的是不是本类 —— 改在这里不会对任何现有页面生效。</b></p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/system/log")
@RequiredArgsConstructor
@Tag(name = "日志管理", description = "操作日志、登录日志查询和导出")
public class LogManageController {

    private final SysOperLogService operLogService;
    private final SysLoginLogService loginLogService;
    
    /** 平台侧日志查询按当前会话租户过滤；无会话时拒绝，绝不落到固定租户 1 */
    private static Long currentTenantId() {
        Long tenantId = cn.aiedge.base.utils.SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw cn.aiedge.common.exception.BusinessException.badRequest("无法确定当前租户，拒绝查询日志");
        }
        return tenantId;
    }

    // ==================== 操作日志 ====================

    @GetMapping("/oper/page")
    @Operation(summary = "分页查询操作日志")
    @SaCheckPermission("log:oper:list")
    public Result<Page<SysOperLog>> pageOperLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
        
        Page<SysOperLog> pageParam = new Page<>(page, pageSize);
        return Result.ok(operLogService.pageLogs(pageParam, currentTenantId(), userId, module, status, startTime, endTime));
    }

    @GetMapping("/oper/{id}")
    @Operation(summary = "获取操作日志详情")
    @SaCheckPermission("log:oper:detail")
    public Result<SysOperLog> getOperLog(@PathVariable Long id) {
        return Result.ok(operLogService.getById(id));
    }

    @GetMapping("/oper/recent/{userId}")
    @Operation(summary = "获取用户最近操作日志")
    @SaCheckPermission("log:oper:list")
    public Result<List<SysOperLog>> getRecentOperLogs(@PathVariable Long userId, @RequestParam(defaultValue = "10") int limit) {
        return Result.ok(operLogService.getRecentLogs(userId, limit));
    }

    @GetMapping("/oper/stats/module")
    @Operation(summary = "获取模块统计")
    @SaCheckPermission("log:oper:stats")
    public Result<List<Map<String, Object>>> getModuleStats(
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
        return Result.ok(operLogService.getModuleStats(currentTenantId(), startTime, endTime));
    }

    @GetMapping("/oper/stats/user")
    @Operation(summary = "获取用户操作统计")
    @SaCheckPermission("log:oper:stats")
    public Result<List<Map<String, Object>>> getUserStats(
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
            @RequestParam(defaultValue = "10") int limit) {
        return Result.ok(operLogService.getUserStats(currentTenantId(), startTime, endTime, limit));
    }

    @GetMapping("/oper/export")
    @Operation(summary = "导出操作日志")
    @SaCheckPermission("log:oper:export")
    public void exportOperLogs(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
            HttpServletResponse response) throws Exception {
        
        List<SysOperLog> logs = operLogService.exportLogs(currentTenantId(), userId, module, startTime, endTime);
        
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=" + encodeFilename("oper_log") + ".csv");
        
        OutputStream out = response.getOutputStream();
        StringBuilder sb = new StringBuilder();
        
        // BOM头
        out.write('\ufeff');
        
        // 表头
        sb.append("ID,用户名,模块,操作,方法,请求URL,状态,耗时(ms),操作时间,IP\n");
        
        // 数据
        for (SysOperLog log : logs) {
            sb.append(log.getId()).append(",");
            sb.append(escapeCsv(log.getUsername())).append(",");
            sb.append(escapeCsv(log.getModule())).append(",");
            sb.append(escapeCsv(log.getAction())).append(",");
            sb.append(escapeCsv(log.getMethod())).append(",");
            sb.append(escapeCsv(log.getRequestUrl())).append(",");
            sb.append(log.getStatus() == 0 ? "成功" : "失败").append(",");
            sb.append(log.getCostTime()).append(",");
            sb.append(log.getOperTime()).append(",");
            sb.append(escapeCsv(log.getOperIp())).append("\n");
        }
        
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @DeleteMapping("/oper/clean")
    @Operation(summary = "清理历史操作日志（保留期不得少于 30 天）")
    @SaCheckPermission("log:oper:delete")
    public Result<Integer> cleanOperLogs(@RequestParam(defaultValue = "30") int days) {
        return Result.ok(operLogService.cleanLogs(days));
    }

    // ==================== 登录日志 ====================

    @GetMapping("/login/page")
    @Operation(summary = "分页查询登录日志")
    @SaCheckPermission("log:login:list")
    public Result<Page<SysLoginLog>> pageLoginLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) Integer loginResult,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
        
        Page<SysLoginLog> pageParam = new Page<>(page, pageSize);
        return Result.ok(loginLogService.pageLoginLogs(pageParam, currentTenantId(), username, loginResult, startTime, endTime));
    }

    @GetMapping("/login/{id}")
    @Operation(summary = "获取登录日志详情")
    @SaCheckPermission("log:login:detail")
    public Result<SysLoginLog> getLoginLog(@PathVariable Long id) {
        return Result.ok(loginLogService.getById(id));
    }

    @GetMapping("/login/recent/{userId}")
    @Operation(summary = "获取用户最近登录记录")
    @SaCheckPermission("log:login:list")
    public Result<List<SysLoginLog>> getRecentLoginLogs(@PathVariable Long userId, @RequestParam(defaultValue = "10") int limit) {
        return Result.ok(loginLogService.getRecentLogins(userId, limit));
    }

    @GetMapping("/login/stats/daily")
    @Operation(summary = "获取每日登录统计")
    @SaCheckPermission("log:login:stats")
    public Result<List<Map<String, Object>>> getDailyLoginStats(
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
        return Result.ok(loginLogService.countByDate(currentTenantId(), startTime, endTime));
    }

    @GetMapping("/login/abnormal")
    @Operation(summary = "检测异常登录")
    @SaCheckPermission("log:login:stats")
    public Result<List<Map<String, Object>>> detectAbnormalLogin(
            @RequestParam(defaultValue = "5") int threshold,
            @RequestParam(defaultValue = "30") int minutes) {
        return Result.ok(loginLogService.detectAbnormalLogin(threshold, minutes));
    }

    @GetMapping("/login/export")
    @Operation(summary = "导出登录日志")
    @SaCheckPermission("log:login:export")
    public void exportLoginLogs(
            @RequestParam(required = false) String username,
            @RequestParam(required = false) Integer loginResult,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
            HttpServletResponse response) throws Exception {
        
        Page<SysLoginLog> pageParam = new Page<>(1, 10000);
        Page<SysLoginLog> logs = loginLogService.pageLoginLogs(pageParam, currentTenantId(), username, loginResult, startTime, endTime);
        
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=" + encodeFilename("login_log") + ".csv");
        
        OutputStream out = response.getOutputStream();
        StringBuilder sb = new StringBuilder();
        
        // BOM头
        out.write('\ufeff');
        
        // 表头
        sb.append("ID,用户名,登录类型,登录结果,失败原因,登录IP,登录地点,浏览器,操作系统,登录时间\n");
        
        // 数据
        for (SysLoginLog log : logs.getRecords()) {
            sb.append(log.getId()).append(",");
            sb.append(escapeCsv(log.getUsername())).append(",");
            sb.append(log.getLoginType() == 1 ? "账号密码" : log.getLoginType() == 2 ? "短信验证" : "第三方").append(",");
            sb.append(log.getLoginResult() == 0 ? "成功" : "失败").append(",");
            sb.append(escapeCsv(log.getFailReason())).append(",");
            sb.append(escapeCsv(log.getLoginIp())).append(",");
            sb.append(escapeCsv(log.getLoginLocation())).append(",");
            sb.append(escapeCsv(log.getBrowser())).append(",");
            sb.append(escapeCsv(log.getOs())).append(",");
            sb.append(log.getLoginTime()).append("\n");
        }
        
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ==================== 辅助方法 ====================

    private String encodeFilename(String filename) throws Exception {
        return URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
