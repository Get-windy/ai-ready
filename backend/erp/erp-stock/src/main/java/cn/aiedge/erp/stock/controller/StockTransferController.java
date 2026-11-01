package cn.aiedge.erp.stock.controller;

import cn.aiedge.base.security.UserDataScopeFilter;
import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.stock.dto.StockTransferCreateDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemVO;
import cn.aiedge.erp.stock.dto.StockTransferQuery;
import cn.aiedge.erp.stock.entity.StockTransfer;
import cn.aiedge.erp.stock.entity.StockTransferItem;
import cn.aiedge.erp.stock.service.StockTransferService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@RestController
@RequestMapping("/api/erp/stock/transfer")
@RequiredArgsConstructor
@Tag(name = "库存调拨管理", description = "库存调拨单创建、送审、记账、执行等操作")
public class StockTransferController {

    private final StockTransferService transferService;
    private final UserDataScopeFilter userDataScopeFilter;

    @SaCheckPermission("stock:transfer:list")
    @GetMapping("/page")
    @Operation(summary = "分页查询调拨单(按单据)")
    public Result<Page<StockTransfer>> page(@Parameter(description = "查询条件") @ModelAttribute StockTransferQuery query) {
        // 调拨数据权限：只返回调出仓或调入仓在授权范围内的单据；未配置该维度则不限制
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        return Result.ok(transferService.pageList(query, allowed));
    }

    @SaCheckPermission("stock:transfer:view")
    @GetMapping("/page-detail")
    @Operation(summary = "分页查询调拨明细(按明细)")
    public Result<Page<StockTransferItemVO>> pageDetail(@Parameter(description = "查询条件") @ModelAttribute StockTransferQuery query) {
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        return Result.ok(transferService.pageDetail(query, allowed));
    }

    @SaCheckPermission("stock:transfer:list")
    @GetMapping("/next-no")
    @Operation(summary = "生成下一调拨单号")
    public Result<String> nextNo() {
        return Result.ok(transferService.generateTransferNo());
    }

    @SaCheckPermission("stock:transfer:detail")
    @GetMapping("/{id}")
    @Operation(summary = "获取调拨单详情")
    public Result<StockTransfer> getById(@PathVariable Long id) {
        // 按 ID 读取同样套用调拨仓库数据权限；未配置该维度则不限制
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        return Result.ok(transferService.getDetail(id, allowed));
    }

    @SaCheckPermission("stock:transfer:list")
    @GetMapping("/{id}/items")
    @Operation(summary = "获取调拨明细")
    public Result<List<StockTransferItem>> getItems(@PathVariable Long id) {
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        return Result.ok(transferService.getItems(id, allowed));
    }

    @SaCheckPermission("stock:transfer:create")
    @PostMapping
    @Operation(summary = "创建调拨单(保存草稿)")
    public Result<StockTransfer> create(@RequestBody StockTransferCreateDTO dto) {
        return Result.ok(transferService.createTransfer(dto));
    }

    @SaCheckPermission("stock:transfer:update")
    @PutMapping("/{id}")
    @Operation(summary = "更新调拨单(草稿)")
    public Result<StockTransfer> update(@PathVariable Long id, @RequestBody StockTransferCreateDTO dto) {
        return Result.ok(transferService.updateTransfer(id, dto));
    }

    @SaCheckPermission("stock:transfer:delete")
    @DeleteMapping("/{id}")
    @Operation(summary = "删除调拨单")
    public Result<Boolean> delete(@PathVariable Long id) {
        StockTransfer d = transferService.getById(id);
        if (d != null && d.getStatus() != 0) {
            return Result.fail("只有草稿状态的调拨单可以删除");
        }
        return Result.ok(transferService.removeById(id));
    }

    @SaCheckPermission("stock:transfer:delete")
    @DeleteMapping("/batch")
    @Operation(summary = "批量删除调拨单")
    public Result<Boolean> batchDelete(@RequestBody List<Long> ids) {
        for (Long id : ids) {
            StockTransfer d = transferService.getById(id);
            if (d != null && d.getStatus() != 0) {
                return Result.fail("存在非草稿状态的调拨单，不能批量删除");
            }
        }
        return Result.ok(transferService.removeBatchByIds(ids));
    }

    @SaCheckPermission("stock:transfer:submit")
    @PostMapping("/{id}/submit")
    @Operation(summary = "提交审批")
    public Result<StockTransfer> submitForApproval(@PathVariable Long id) {
        return Result.ok(transferService.submitForApproval(id));
    }

    @SaCheckPermission("stock:transfer:approve")
    @PostMapping("/{id}/approve")
    @Operation(summary = "审批通过")
    public Result<StockTransfer> approve(@PathVariable Long id, @RequestParam(required = false) String note) {
        return Result.ok(transferService.approve(id, StpUtil.getLoginIdAsLong(), note));
    }

    @SaCheckPermission("stock:transfer:approve")
    @PostMapping("/{id}/reject")
    @Operation(summary = "审批拒绝")
    public Result<StockTransfer> reject(@PathVariable Long id, @RequestParam String reason) {
        return Result.ok(transferService.reject(id, reason));
    }

    @SaCheckPermission("stock:transfer:execute")
    @PostMapping("/{id}/execute")
    @Operation(summary = "执行调拨(记账)")
    public Result<StockTransfer> execute(@PathVariable Long id) {
        return Result.ok(transferService.execute(id));
    }

    @SaCheckPermission("stock:transfer:create")
    @PostMapping("/{id}/cancel")
    @Operation(summary = "取消调拨单")
    public Result<StockTransfer> cancel(@PathVariable Long id, @RequestParam(required = false) String reason) {
        return Result.ok(transferService.cancel(id, reason));
    }

    @SaCheckPermission("stock:transfer:export")
    @GetMapping("/export")
    @Operation(summary = "导出调拨单列表")
    public Result<List<StockTransfer>> export(@Parameter(description = "查询条件") @ModelAttribute StockTransferQuery query) {
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        return Result.ok(transferService.exportList(query, allowed));
    }

    @SaCheckPermission("stock:transfer:create")
    @PostMapping("/batch-print")
    @Operation(summary = "批量打印调拨单")
    public Result<List<Long>> batchPrint(@RequestBody java.util.Map<String, Object> params) {
        // 打印任务交由打印模块异步处理，此处校验单据存在并按调拨仓库数据权限逐单过滤
        @SuppressWarnings("unchecked")
        List<Number> rawIds = (List<Number>) params.get("ids");
        List<Long> ids = rawIds != null ? rawIds.stream().map(Number::longValue).toList() : List.of();
        if (ids.isEmpty()) {
            return Result.ok("打印任务已提交", List.of());
        }
        List<StockTransfer> docs = transferService.listByIds(ids);
        if (docs.size() != ids.size()) {
            return Result.fail("部分调拨单不存在，无法打印");
        }
        // 逐单过滤：只把授权范围内的单据交给打印模块，避免用 ID 列表绕过列表权限
        Set<String> allowed = userDataScopeFilter.allowedIds("transfer");
        Set<Long> authorizedIds = docs.stream()
                .filter(doc -> transferService.isTransferInScope(doc, allowed))
                .map(StockTransfer::getId)
                .collect(Collectors.toSet());
        List<Long> printableIds = ids.stream().filter(authorizedIds::contains).toList();
        if (printableIds.isEmpty()) {
            // 全部无权限：返回空列表并明确提示，不提交打印任务
            return Result.ok("所选调拨单均无访问权限，未提交打印任务", List.of());
        }
        if (printableIds.size() < ids.size()) {
            return Result.ok("打印任务已提交，已过滤无权限单据 "
                    + (ids.size() - printableIds.size()) + " 张", printableIds);
        }
        return Result.ok("打印任务已提交", printableIds);
    }
}
