package cn.aiedge.erp.pricing.controller;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.pricing.dto.PricingRulePreviewRequest;
import cn.aiedge.erp.pricing.dto.PricingRuleSaveRequest;
import cn.aiedge.erp.pricing.dto.PricingRuleView;
import cn.aiedge.erp.pricing.engine.PricingRulePreview;
import cn.aiedge.erp.pricing.entity.PricingRule;
import cn.aiedge.erp.pricing.service.PricingRulePreviewService;
import cn.aiedge.erp.pricing.service.PricingRuleService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.metadata.IPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 结构化定价规则维护（B-1）。仅规则 CRUD 与冲突预检；取价仍只走 {@code PricingService.resolve()}。
 */
@Slf4j
@Tag(name = "定价规则引擎")
@RestController
@RequestMapping("/api/erp/pricing/rules")
@RequiredArgsConstructor
public class PricingRuleController {

    private final PricingRuleService pricingRuleService;

    private final PricingRulePreviewService pricingRulePreviewService;

    @Operation(summary = "分页查询定价规则")
    @SaCheckPermission("pricing:rule:list")
    @GetMapping("/page")
    public Result<IPage<PricingRule>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        return Result.ok(pricingRuleService.page(tenantId(), keyword, bizType, status, pageNum, pageSize));
    }

    @Operation(summary = "新增定价规则")
    @SaCheckPermission("pricing:rule:create")
    @PostMapping
    public Result<Long> create(@RequestBody PricingRuleSaveRequest request) {
        return Result.ok(pricingRuleService.save(tenantId(), request));
    }

    @Operation(summary = "编辑定价规则")
    @SaCheckPermission("pricing:rule:update")
    @PutMapping("/{id}")
    public Result<Long> update(@PathVariable Long id, @RequestBody PricingRuleSaveRequest request) {
        if (request.getRule() != null) {
            request.getRule().setId(id);
        }
        return Result.ok(pricingRuleService.save(tenantId(), request));
    }

    @Operation(summary = "删除定价规则")
    @SaCheckPermission("pricing:rule:delete")
    @DeleteMapping("/{id}")
    public Result<Boolean> delete(@PathVariable Long id) {
        pricingRuleService.delete(tenantId(), id);
        return Result.ok(true);
    }

    @Operation(summary = "保存前冲突预检（警告不阻断）")
    @SaCheckPermission("pricing:rule:check")
    @PostMapping("/conflict-check")
    public Result<List<String>> conflictCheck(@RequestBody PricingRuleSaveRequest request) {
        return Result.ok(pricingRuleService.checkConflict(tenantId(), request));
    }

    @Operation(summary = "批量查询规则完整视图（含适用范围/条件）")
    @SaCheckPermission("pricing:rule:list")
    @PostMapping("/details")
    public Result<List<PricingRuleView>> details(@RequestBody(required = false) List<Long> ids) {
        return Result.ok(pricingRuleService.details(tenantId(), ids));
    }

    @Operation(summary = "取价预览（命中链）")
    @SaCheckPermission("pricing:rule:list")
    @PostMapping("/preview")
    public Result<PricingRulePreview> preview(@RequestBody(required = false) PricingRulePreviewRequest request) {
        if (request == null) {
            return Result.ok(pricingRulePreviewService.preview(tenantId(), null, null, null, null));
        }
        return Result.ok(pricingRulePreviewService.preview(tenantId(),
                request.getProductId(), request.getCustomerId(), request.getBizType(), request.getQuantity()));
    }

    private Long tenantId() {
        return MyBatisPlusConfig.getCurrentTenantIdValue();
    }
}
