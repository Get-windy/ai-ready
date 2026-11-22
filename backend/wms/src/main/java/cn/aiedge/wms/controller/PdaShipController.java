package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.ship.service.ShipService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/warehouse/ship")
@Tag(name = "PDA-发货")
@RequiredArgsConstructor
public class PdaShipController {

    private final ShipService shipService;

    private static final long DEFAULT_USER_ID = 1L;
    private static final String DEFAULT_USER_NAME = "PDA操作员";

    @Operation(summary = "获取发货任务列表")
    @SaCheckPermission("wms:ship:view")
    @GetMapping
    public Result<List<WmsShipTask>> list() {
        Page<WmsShipTask> page = shipService.pageTask(
                new Page<>(1, 1000), new WmsShipTask());
        return Result.ok(page.getRecords());
    }

    @Operation(summary = "获取发货任务详情（含复核明细）")
    @SaCheckPermission("wms:ship:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsShipTask task = shipService.getTaskById(id);
        if (task == null) return Result.fail("发货任务不存在");
        List<Map<String, Object>> items = PdaItemViews.ship(shipService.listByShipId(id));
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("task", task);
        data.put("items", items);
        data.put("details", items);
        return Result.ok(data);
    }

    @Operation(summary = "开始发货复核")
    @SaCheckPermission("wms:ship:update")
    @PutMapping("/{id}/start")
    public Result<Void> start(@PathVariable @NotNull Long id) {
        shipService.startShip(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        log.info("PDA开始发货复核: taskId={}", id);
        return Result.ok();
    }

    @Operation(summary = "扫描条码复核")
    @SaCheckPermission("wms:ship:update")
    @PostMapping("/{id}/scan")
    public Result<Map<String, Object>> scan(@PathVariable @NotNull Long id,
                                            @RequestBody Map<String, Object> body) {
        String barcode = body.get("barcode") == null ? null : body.get("barcode").toString().trim();
        if (barcode == null || barcode.isEmpty()) {
            return Result.fail("条码不能为空");
        }
        WmsShipTask task = shipService.getTaskById(id);
        if (task == null) return Result.fail("发货任务不存在");
        if (task.getStatus() != null && task.getStatus() == WmsTaskStatus.COMPLETED) {
            return Result.fail("该发货任务已确认，不能继续扫码");
        }
        // 扫码即进入复核中：PDA 详情页可能未点「开始」，这里补一次（仅待复核时）
        if (task.getStatus() != null && task.getStatus() == WmsTaskStatus.PENDING) {
            shipService.startShip(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        }

        WmsShipDetail matched = shipService.listByShipId(id).stream()
                .filter(d -> matchesBarcode(d, barcode))
                .findFirst()
                .orElse(null);
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("barcode", barcode);
        result.put("taskId", id);
        result.put("matched", matched != null);
        if (matched == null) {
            result.put("message", "该商品不在本发货任务中");
            log.info("PDA扫描复核未命中: taskId={}, barcode={}", id, barcode);
            return Result.ok(result);
        }

        BigDecimal expected = matched.getExpectedQuantity() != null ? matched.getExpectedQuantity() : BigDecimal.ZERO;
        BigDecimal current = matched.getScannedQuantity() != null ? matched.getScannedQuantity() : BigDecimal.ZERO;
        BigDecimal add = body.get("quantity") != null
                ? new BigDecimal(body.get("quantity").toString()) : BigDecimal.ONE;
        BigDecimal next = current.add(add);
        boolean capped = false;
        if (expected.signum() > 0 && next.compareTo(expected) > 0) {
            next = expected;
            capped = true;
        }
        shipService.scanItem(matched.getId(), next);

        result.put("productName", matched.getProductName());
        result.put("productCode", matched.getProductCode());
        result.put("detailId", matched.getId());
        result.put("quantity", expected);
        result.put("scannedQuantity", next);
        result.put("location", matched.getLocationCode());
        if (capped) {
            result.put("message", "已扫满应发数量");
        }
        log.info("PDA扫描复核: taskId={}, barcode={}, scanned={}", id, barcode, next);
        return Result.ok(result);
    }

    @Operation(summary = "确认发货")
    @SaCheckPermission("wms:ship:confirm")
    @PutMapping("/{id}/confirm")
    public Result<Void> confirm(@PathVariable @NotNull Long id) {
        shipService.confirmShip(id);
        log.info("PDA确认发货: taskId={}", id);
        return Result.ok();
    }

    /** 商品条码 / 批次号 / 序列号 任一命中即视为同一商品。 */
    private static boolean matchesBarcode(WmsShipDetail detail, String barcode) {
        return barcode.equals(detail.getProductCode())
                || barcode.equals(detail.getBatchNo())
                || barcode.equals(detail.getSerialNo());
    }
}
