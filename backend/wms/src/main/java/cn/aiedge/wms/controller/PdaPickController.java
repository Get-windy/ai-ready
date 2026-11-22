package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsPickDetail;
import cn.aiedge.wms.entity.WmsPickTask;
import cn.aiedge.wms.pick.service.PickService;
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
@RequestMapping("/api/v1/warehouse/pick")
@Tag(name = "PDA-拣货")
@RequiredArgsConstructor
public class PdaPickController {

    private final PickService pickService;

    @Operation(summary = "获取拣货任务列表")
    @SaCheckPermission("wms:pick:view")
    @GetMapping
    public Result<List<WmsPickTask>> list() {
        Page<WmsPickTask> page = pickService.pageTask(
                new Page<>(1, 1000), new WmsPickTask());
        return Result.ok(page.getRecords());
    }

    @Operation(summary = "获取拣货任务详情（含明细）")
    @SaCheckPermission("wms:pick:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsPickTask task = pickService.getTaskById(id);
        if (task == null) return Result.fail("拣货任务不存在");
        List<Map<String, Object>> items = PdaItemViews.pick(pickService.listByTaskId(id));
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("task", task);
        data.put("items", items);
        data.put("details", items);
        return Result.ok(data);
    }

    @Operation(summary = "扫描商品验证")
    @SaCheckPermission("wms:pick:confirm")
    @PostMapping("/{id}/verify")
    public Result<Map<String, Object>> verify(@PathVariable @NotNull Long id,
                                              @RequestBody Map<String, Object> body) {
        String barcode = body.get("barcode") == null ? null : body.get("barcode").toString().trim();
        if (barcode == null || barcode.isEmpty()) {
            return Result.fail("条码不能为空");
        }
        WmsPickTask task = pickService.getTaskById(id);
        if (task == null) return Result.fail("拣货任务不存在");

        Long itemId = null;
        if (body.get("itemId") != null) {
            try {
                itemId = Long.valueOf(body.get("itemId").toString());
            } catch (NumberFormatException ignore) {
                // 非数字按"未指定明细行"处理，退回按条码匹配
            }
        }
        List<WmsPickDetail> items = pickService.listByTaskId(id);
        WmsPickDetail matched = null;
        for (WmsPickDetail d : items) {
            if (itemId != null && itemId > 0 && !itemId.equals(d.getId())) {
                continue;
            }
            if (matchesBarcode(d, barcode)) {
                matched = d;
                break;
            }
        }

        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("barcode", barcode);
        result.put("taskId", id);
        if (matched == null) {
            result.put("verified", false);
            result.put("message", "该商品不在本拣货任务中");
        } else if (matched.getStatus() != null && matched.getStatus() != 0) {
            result.put("verified", false);
            result.put("message", "该明细已拣货或已缺货，无需重复扫描");
            result.put("item", PdaItemViews.pickItem(matched));
        } else {
            result.put("verified", true);
            result.put("item", PdaItemViews.pickItem(matched));
        }
        log.info("PDA扫描验证: taskId={}, barcode={}, verified={}", id, barcode, result.get("verified"));
        return Result.ok(result);
    }

    /** 商品条码 / 批次号 / 序列号 任一命中即视为同一商品。 */
    private static boolean matchesBarcode(WmsPickDetail detail, String barcode) {
        return barcode.equals(detail.getProductCode())
                || barcode.equals(detail.getBatchNo())
                || barcode.equals(detail.getSerialNo());
    }

    @Operation(summary = "确认拣货数量")
    @SaCheckPermission("wms:pick:update")
    @PutMapping("/item/{itemId}")
    public Result<Void> confirmItem(@PathVariable @NotNull Long itemId,
                                    @RequestBody Map<String, Object> body) {
        BigDecimal quantity = new BigDecimal(body.getOrDefault("quantity", "0").toString());
        pickService.confirmPickItem(itemId, quantity);
        log.info("PDA确认拣货: itemId={}, qty={}", itemId, quantity);
        return Result.ok();
    }

    @Operation(summary = "完成拣货")
    @SaCheckPermission("wms:pick:complete")
    @PutMapping("/{id}/complete")
    public Result<Void> complete(@PathVariable @NotNull Long id) {
        pickService.completePick(id);
        log.info("PDA完成拣货: taskId={}", id);
        return Result.ok();
    }

    @Operation(summary = "标记拣货短缺")
    @SaCheckPermission("wms:pick:update")
    @PostMapping("/{id}/shortage")
    public Result<Void> shortage(@PathVariable @NotNull Long id,
                                 @RequestBody Map<String, Object> body) {
        Long detailId = Long.valueOf(body.get("detailId").toString());
        BigDecimal quantity = new BigDecimal(body.getOrDefault("quantity", "0").toString());
        pickService.markShortage(detailId, quantity);
        log.info("PDA标记缺货: detailId={}, qty={}", detailId, quantity);
        return Result.ok();
    }
}
