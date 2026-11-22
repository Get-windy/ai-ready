package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.check.service.CheckService;
import cn.aiedge.wms.entity.WmsCheckResult;
import cn.aiedge.wms.entity.WmsCheckTask;
import cn.aiedge.wms.entity.WmsLocation;
import cn.aiedge.wms.warehouse.service.WarehouseService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/warehouse/check")
@Tag(name = "PDA-盘点")
@RequiredArgsConstructor
public class PdaCheckController {

    private final CheckService checkService;
    private final WarehouseService warehouseService;

    private static final long DEFAULT_USER_ID = 1L;
    private static final String DEFAULT_USER_NAME = "PDA操作员";

    @Operation(summary = "获取盘点任务列表")
    @SaCheckPermission("wms:check:view")
    @GetMapping
    public Result<List<WmsCheckTask>> list() {
        Page<WmsCheckTask> page = checkService.pageTask(
                new Page<>(1, 1000), new WmsCheckTask());
        return Result.ok(page.getRecords());
    }

    @Operation(summary = "获取盘点任务详情（含盘点明细）")
    @SaCheckPermission("wms:check:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsCheckTask task = checkService.getTaskById(id);
        if (task == null) return Result.fail("盘点任务不存在");
        List<Map<String, Object>> items = PdaItemViews.check(checkService.listByTaskId(id));
        Map<String, Object> detail = new HashMap<>();
        detail.put("task", task);
        // 盘点页历史上读 results
        detail.put("results", items);
        detail.put("items", items);
        detail.put("details", items);
        return Result.ok(detail);
    }

    @Operation(summary = "扫描库位条码")
    @SaCheckPermission("wms:check:create")
    @PostMapping("/{id}/scan-location")
    public Result<Map<String, Object>> scanLocation(@PathVariable @NotNull Long id,
                                                    @RequestBody Map<String, Object> body) {
        String locationCode = body.get("barcode") == null ? null : body.get("barcode").toString().trim();
        if (locationCode == null || locationCode.isEmpty()) {
            return Result.fail("库位条码不能为空");
        }
        WmsCheckTask task = checkService.getTaskById(id);
        if (task == null) return Result.fail("盘点任务不存在");
        WmsLocation location = warehouseService.listByWarehouseId(task.getWarehouseId()).stream()
                .filter(l -> locationCode.equals(l.getLocationCode()))
                .findFirst()
                .orElse(null);
        if (location == null) {
            return Result.fail("库位[" + locationCode + "]不存在或不属于该盘点仓库");
        }
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("barcode", locationCode);
        data.put("locationCode", location.getLocationCode());
        data.put("locationId", location.getId());
        data.put("locationName", location.getLocationName());
        data.put("scanned", true);
        data.put("taskId", id);
        log.info("PDA扫描库位: taskId={}, locationCode={}", id, locationCode);
        return Result.ok(data);
    }

    @Operation(summary = "扫描商品并录入实际数量")
    @SaCheckPermission("wms:check:create")
    @PostMapping("/{id}/scan-product")
    public Result<Map<String, Object>> scanProduct(@PathVariable @NotNull Long id,
                                                   @RequestBody Map<String, Object> body) {
        String barcode = body.get("barcode") == null ? null : body.get("barcode").toString().trim();
        if (barcode == null || barcode.isEmpty()) {
            return Result.fail("商品条码不能为空");
        }
        BigDecimal quantity = body.get("quantity") != null
                ? new BigDecimal(body.get("quantity").toString()) : BigDecimal.ZERO;
        String locationCode = body.get("locationCode") == null ? null : body.get("locationCode").toString();
        WmsCheckResult result = checkService.recordScan(id, barcode, quantity, locationCode);
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("barcode", barcode);
        data.put("recorded", true);
        data.put("taskId", id);
        data.put("productName", result.getProductName());
        data.put("productCode", result.getProductCode());
        // 账面量 / 实盘量 / 差异：PDA 扫码页按 systemQuantity 展示
        data.put("systemQuantity", result.getBookQuantity());
        data.put("actualQuantity", result.getActualQuantity());
        data.put("diffQuantity", result.getDiffQuantity());
        data.put("diffType", result.getDiffType());
        data.put("location", result.getLocationCode());
        data.put("locationCode", result.getLocationCode());
        data.put("batchNo", result.getBatchNo());
        log.info("PDA盘点录入: taskId={}, barcode={}, diff={}", id, barcode, result.getDiffQuantity());
        return Result.ok(data);
    }

    @Operation(summary = "提交盘点结果")
    @SaCheckPermission("wms:check:submit")
    @PutMapping("/{id}/submit")
    public Result<Void> submit(@PathVariable @NotNull Long id) {
        checkService.submitResult(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        log.info("PDA提交盘点: taskId={}", id);
        return Result.ok();
    }
}
