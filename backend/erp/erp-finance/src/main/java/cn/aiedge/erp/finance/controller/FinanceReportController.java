package cn.aiedge.erp.finance.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.aiedge.erp.finance.model.entity.FinanceReport;
import cn.aiedge.erp.finance.service.FinanceReportService;
import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.vo.Result;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 财务报表Controller
 */
@Tag(name = "财务报表管理", description = "财务报表管理接口")
@Slf4j
@RestController
@RequestMapping("/api/erp/finance/report")
public class FinanceReportController {
    
    @Autowired
    private FinanceReportService financeReportService;
    
    /**
     * 生成财务报表
     *
     * <p>请求体：{@code {"reportType": 1, "reportPeriod": "2026-11"}}。
     * 原实现把两个字段各自标成 {@code @RequestBody} —— Spring MVC 不允许一个方法
     * 出现多个 {@code @RequestBody}，启动解析 handler 时就会失败。</p>
     */
    @OperationLog(module = "财务报表管理", type = "CREATE", desc = "生成财务报表")
    @SaCheckPermission("finance:report:generate")
    @PostMapping("/generate")
    public Result<Void> generateReport(@RequestBody GenerateReportRequest request) {
        boolean success = financeReportService.generateReport(request.reportType(), request.reportPeriod());
        return success ? Result.success() : Result.error("生成失败");
    }

    /** 生成报表请求体 */
    public record GenerateReportRequest(
            @Parameter(description = "报表类型") Integer reportType,
            @Parameter(description = "报表期间") String reportPeriod) {
    }
    
    /**
     * 查询报表列表
     */
    @OperationLog(module = "财务报表管理", type = "QUERY", desc = "查询报表列表")
    @SaCheckPermission("finance:report:view")
    @GetMapping("/list")
    public Result<List<FinanceReport>> listReports(
            @Parameter(description = "报表类型") @RequestParam(required = false) Integer reportType,
            @Parameter(description = "报表期间") @RequestParam(required = false) String reportPeriod,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status) {
        List<FinanceReport> reports = financeReportService.listReports(reportType, reportPeriod, status);
        return Result.success(reports);
    }
    
    /**
     * 查询报表详情
     */
    @OperationLog(module = "财务报表管理", type = "QUERY", desc = "查询报表详情")
    @SaCheckPermission("finance:report:view")
    @GetMapping("/detail/{reportNo}")
    public Result<FinanceReport> getReportDetail(@PathVariable String reportNo) {
        FinanceReport report = financeReportService.getReportDetail(reportNo);
        return Result.success(report);
    }
    
    /**
     * 审核报表
     */
    @OperationLog(module = "财务报表管理", type = "UPDATE", desc = "审核报表")
    @SaCheckPermission("finance:report:approve")
    @PutMapping("/approve/{reportNo}")
    public Result<Void> approveReport(@PathVariable String reportNo) {
        // 审核人取自登录会话，不能让客户端用请求头自报身份（可伪造审核记录）。
        Object loginId = cn.dev33.satoken.stp.StpUtil.getLoginIdDefaultNull();
        if (loginId == null) {
            return Result.error("请先登录");
        }
        boolean success = financeReportService.approveReport(reportNo, loginId.toString());
        return success ? Result.success() : Result.error("审核失败");
    }
}
