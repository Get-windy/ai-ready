package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsReceiptDetail;
import cn.aiedge.wms.entity.WmsReceiptTask;
import cn.aiedge.wms.receipt.service.ReceiptService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/warehouse/receive")
@Tag(name = "PDA-收货")
@RequiredArgsConstructor
public class PdaReceiveController {

    /**
     * 扫码请求 DTO.
     */
    public record ScanRequest(String barcode) {}

    private final ReceiptService receiptService;

    private static final long DEFAULT_USER_ID = 1L;
    private static final String DEFAULT_USER_NAME = "PDA操作员";

    @Operation(summary = "获取收货任务列表")
    @SaCheckPermission("wms:receipt:view")
    @GetMapping
    public Result<List<WmsReceiptTask>> list() {
        Page<WmsReceiptTask> page = receiptService.pageTask(
                new Page<>(1, 1000), new WmsReceiptTask());
        return Result.ok(page.getRecords());
    }

    @Operation(summary = "获取收货任务详情（含明细）")
    @SaCheckPermission("wms:receipt:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsReceiptTask task = receiptService.getTaskById(id);
        if (task == null) {
            return Result.fail("收货任务不存在");
        }
        List<Map<String, Object>> items = PdaItemViews.receipt(receiptService.listByTaskId(id));
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("task", task);
        data.put("items", items);
        data.put("details", items);
        return Result.ok(data);
    }

    @Operation(summary = "扫描商品条码进行收货")
    @SaCheckPermission("wms:receipt:update")
    @PostMapping("/{id}/scan")
    public Result<Map<String, Object>> scan(@PathVariable @NotNull Long id,
                                            @RequestBody @Validated ScanRequest request) {
        if (request.barcode() == null || request.barcode().isBlank()) {
            return Result.fail("条码不能为空");
        }
        log.info("PDA扫码收货: taskId={}, barcode={}", id, request.barcode());

        // 根据条码查找收货明细
        WmsReceiptTask task = receiptService.getTaskById(id);
        if (task == null) {
            return Result.fail("收货任务不存在");
        }

        java.util.List<WmsReceiptDetail> details = receiptService.listByTaskId(id);
        WmsReceiptDetail matchedDetail = null;
        for (WmsReceiptDetail detail : details) {
            if (request.barcode().equals(detail.getProductCode())
                    || request.barcode().equals(detail.getBatchNo())) {
                matchedDetail = detail;
                break;
            }
        }

        if (matchedDetail == null) {
            return Result.fail("未找到匹配的商品条码: " + request.barcode());
        }

        // 记录扫描数量（每次扫码+1）
        java.math.BigDecimal currentReceived = matchedDetail.getReceivedQuantity() != null
                ? matchedDetail.getReceivedQuantity() : java.math.BigDecimal.ZERO;
        matchedDetail.setReceivedQuantity(currentReceived.add(java.math.BigDecimal.ONE));

        // 如果实收数量达到应收数量，标记为已收货
        if (matchedDetail.getReceivedQuantity().compareTo(matchedDetail.getExpectedQuantity()) >= 0) {
            matchedDetail.setStatus(1); // 已收货
        }
        receiptService.updateDetail(matchedDetail);

        // 更新任务总已收数量
        java.math.BigDecimal totalReceived = task.getReceivedQuantity() != null
                ? task.getReceivedQuantity() : java.math.BigDecimal.ZERO;
        task.setReceivedQuantity(totalReceived.add(java.math.BigDecimal.ONE));
        if (task.getStatus() == 0) {
            task.setStatus(1); // 收货中
        }
        receiptService.updateTask(task);

        return Result.ok(java.util.Map.of(
                "barcode", request.barcode(),
                "scanned", true,
                "taskId", id,
                "detailId", matchedDetail.getId(),
                "productName", matchedDetail.getProductName() != null ? matchedDetail.getProductName() : "",
                "receivedQuantity", matchedDetail.getReceivedQuantity(),
                "expectedQuantity", matchedDetail.getExpectedQuantity(),
                // PDA 列表按 quantity/location 展示，这里与明细视图保持同一口径
                "quantity", matchedDetail.getReceivedQuantity(),
                "location", matchedDetail.getLocationCode() != null ? matchedDetail.getLocationCode() : ""
        ));
    }

    @Operation(summary = "确认收货完成")
    @SaCheckPermission("wms:receipt:confirm")
    @PostMapping("/{id}/confirm")
    public Result<Void> confirm(@PathVariable @NotNull Long id) {
        receiptService.confirmReceipt(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        log.info("PDA确认收货: taskId={}", id);
        return Result.ok();
    }

    @Operation(summary = "报告收货异常")
    @SaCheckPermission("wms:receipt:update")
    @PostMapping("/{id}/exception")
    public Result<Void> reportException(@PathVariable @NotNull Long id,
                                        @RequestBody Map<String, String> body) {
        String reason = body.getOrDefault("reason", "PDA报告异常");
        receiptService.cancelReceipt(id, reason);
        log.info("PDA收货异常: taskId={}, reason={}", id, reason);
        return Result.ok();
    }
}
