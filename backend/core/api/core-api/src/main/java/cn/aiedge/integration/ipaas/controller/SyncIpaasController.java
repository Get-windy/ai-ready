package cn.aiedge.integration.ipaas.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.ipaas.dto.IpaasDtos;
import cn.aiedge.integration.ipaas.service.SyncIpaasService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 外链同步 iPaaS 控制台：运行、连接器、错误队列、调度与趋势。
 *
 * <p>平台 / 租户边界由 Service 统一处理：运行与错误只返回当前租户，
 * 连接器目录全局可读。所有写操作（触发/重试/忽略）要求 {@code system:dataimport:sync}。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-ipaas")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "外链同步 iPaaS 控制台", description = "运行监控、连接器、错误队列、调度与趋势")
public class SyncIpaasController {

    private final SyncIpaasService service;

    @Operation(summary = "同步看板：今日运行/成功率/错误余量/最近运行")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/dashboard")
    public Result<IpaasDtos.DashboardVO> dashboard() {
        return Result.ok(service.dashboard());
    }

    @Operation(summary = "连接器目录（来源/目标适配器）")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/connectors")
    public Result<List<IpaasDtos.ConnectorVO>> connectors() {
        return Result.ok(service.connectors());
    }

    @Operation(summary = "同步运行列表")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/jobs")
    public Result<Map<String, Object>> jobs(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Long configId,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize) {
        return Result.ok(service.jobs(status, from, to, configId, pageNum, pageSize));
    }

    @Operation(summary = "同步运行详情（含步骤明细）")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/jobs/{jobId}")
    public Result<IpaasDtos.JobDetailVO> job(@PathVariable String jobId) {
        if (jobId == null || !jobId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw BusinessException.badRequest("jobId 非法");
        }
        IpaasDtos.JobDetailVO detail = service.job(jobId);
        if (detail == null) {
            throw BusinessException.notFound("同步运行不存在：" + jobId);
        }
        return Result.ok(detail);
    }

    @Operation(summary = "手动触发一次同步")
    @SaCheckPermission("system:dataimport:sync")
    @PostMapping("/jobs/trigger")
    public Result<IpaasDtos.TriggerResultVO> trigger(@RequestBody IpaasDtos.TriggerRequest request) {
        if (request == null || request.getConfigId() == null) {
            throw BusinessException.badRequest("configId 不能为空");
        }
        return Result.ok("已提交同步", service.trigger(request));
    }

    @Operation(summary = "错误队列")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/errors")
    public Result<Map<String, Object>> errors(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long configId,
            @RequestParam(required = false) String billType,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize) {
        return Result.ok(service.errors(status, configId, billType, pageNum, pageSize));
    }

    @Operation(summary = "重投一条错误")
    @SaCheckPermission("system:dataimport:sync")
    @PostMapping("/errors/{id}/retry")
    public Result<Void> retryError(@PathVariable Long id) {
        int affected = service.retryError(id);
        if (affected == 0) {
            throw BusinessException.notFound("错误记录不存在或已恢复：" + id);
        }
        return Result.ok("已加入重投队列", null);
    }

    @Operation(summary = "忽略一条错误")
    @SaCheckPermission("system:dataimport:sync")
    @PostMapping("/errors/{id}/ignore")
    public Result<Void> ignoreError(@PathVariable Long id) {
        int affected = service.ignoreError(id);
        if (affected == 0) {
            throw BusinessException.notFound("错误记录不存在或已处理：" + id);
        }
        return Result.ok("已忽略", null);
    }

    @Operation(summary = "同步调度列表")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/schedules")
    public Result<List<IpaasDtos.ScheduleVO>> schedules() {
        return Result.ok(service.schedules());
    }

    @Operation(summary = "最近 N 天同步趋势")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/metrics")
    public Result<List<IpaasDtos.MetricVO>> metrics(
            @RequestParam(defaultValue = "7") Integer days) {
        return Result.ok(service.metrics(days));
    }

    @Operation(summary = "同步引擎健康状态")
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/health")
    public Result<IpaasDtos.HealthVO> health() {
        return Result.ok(service.health());
    }
}
