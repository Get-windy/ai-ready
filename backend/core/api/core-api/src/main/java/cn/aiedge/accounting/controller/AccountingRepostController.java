package cn.aiedge.accounting.controller;

import cn.aiedge.accounting.service.AccountingRepostService;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.base.vo.Result;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * 业务单据会计凭证**批量补记**入口。
 *
 * <p>外链同步不经过 Java 记账服务，同步完成后由本接口补记。用法：</p>
 * <pre>
 * # 先看命中（不落库）
 * POST /api/erp/finance/accounting/repost?from=2026-01-01&amp;to=2026-10-18&amp;dryRun=true
 * # 确认后补记
 * POST /api/erp/finance/accounting/repost?from=2026-01-01&amp;to=2026-10-18
 * </pre>
 *
 * <p>重复调用安全：已生成凭证的单据会计入 skipped。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/erp/finance/accounting")
@SaCheckLogin
@RequiredArgsConstructor
@Tag(name = "会计补记", description = "为外链同步进来的业务单据批量补记会计凭证")
public class AccountingRepostController {

    private final AccountingRepostService accountingRepostService;

    @PostMapping("/repost")
    @Operation(summary = "批量补记业务单据的会计凭证")
    public Result<Map<String, Object>> repost(
            @Parameter(description = "业务日期起（含）", required = true)
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "业务日期止（含）", required = true)
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "单据类型，逗号分隔：sale_outbound / sale_return / purchase_inbound / purchase_return / expense / other_income；留空=全部")
            @RequestParam(required = false) String types,
            @Parameter(description = "true = 只统计不落库")
            @RequestParam(defaultValue = "false") boolean dryRun) {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        log.info("[会计补记] tenant={}, from={}, to={}, types={}, dryRun={}",
                tenantId, from, to, types, dryRun);
        return Result.ok(accountingRepostService.repost(tenantId, from, to, types, dryRun));
    }

    @PostMapping("/rebuild-ledger")
    @Operation(summary = "按会计月升序重建总账（历史补记完成后使用）")
    public Result<Map<String, Object>> rebuildLedger(
            @Parameter(description = "业务日期起（含）", required = true)
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "业务日期止（含）", required = true)
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        log.info("[总账重建] tenant={}, from={}, to={}", tenantId, from, to);
        return Result.ok(accountingRepostService.rebuildLedger(tenantId, from, to));
    }
}
