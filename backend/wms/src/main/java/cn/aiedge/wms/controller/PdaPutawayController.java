package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsPutawayTask;
import cn.aiedge.wms.putaway.service.PutawayService;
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
@RequestMapping("/api/v1/warehouse/putaway")
@Tag(name = "PDA-上架")
@RequiredArgsConstructor
public class PdaPutawayController {

    private final PutawayService putawayService;

    private static final long DEFAULT_USER_ID = 1L;
    private static final String DEFAULT_USER_NAME = "PDA操作员";

    @Operation(summary = "获取上架任务列表")
    @SaCheckPermission("wms:putaway:view")
    @GetMapping
    public Result<List<WmsPutawayTask>> list() {
        Page<WmsPutawayTask> page = putawayService.pageTask(
                new Page<>(1, 1000), new WmsPutawayTask());
        return Result.ok(page.getRecords());
    }

    @Operation(summary = "获取上架任务详情（含明细）")
    @SaCheckPermission("wms:putaway:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsPutawayTask task = putawayService.getTaskById(id);
        if (task == null) return Result.fail("上架任务不存在");
        List<Map<String, Object>> items = PdaItemViews.putaway(putawayService.listByTaskId(id));
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("task", task);
        data.put("items", items);
        data.put("details", items);
        return Result.ok(data);
    }

    @Operation(summary = "扫描商品条码")
    @SaCheckPermission("wms:putaway:update")
    @PostMapping("/{id}/scan")
    public Result<Map<String, Object>> scan(@PathVariable @NotNull Long id,
                                            @RequestBody Map<String, Object> body) {
        String barcode = body.get("barcode") == null ? null : body.get("barcode").toString().trim();
        if (barcode == null || barcode.isEmpty()) {
            return Result.fail("条码不能为空");
        }
        WmsPutawayTask task = putawayService.getTaskById(id);
        if (task == null) return Result.fail("上架任务不存在");
        cn.aiedge.wms.entity.WmsPutawayDetail matched = putawayService.listByTaskId(id).stream()
                .filter(d -> barcode.equals(d.getProductCode()) || barcode.equals(d.getBatchNo()))
                .findFirst()
                .orElse(null);
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("barcode", barcode);
        result.put("taskId", id);
        result.put("scanned", matched != null);
        if (matched == null) {
            result.put("message", "该商品不在本上架任务中");
        } else {
            result.put("detailId", matched.getId());
            result.put("productName", matched.getProductName());
            result.put("quantity", matched.getQuantity());
            result.put("toLocationCode", matched.getToLocationCode());
        }
        log.info("PDA扫码上架: taskId={}, barcode={}, matched={}", id, barcode, matched != null);
        return Result.ok(result);
    }

    @Operation(summary = "确认上架完成")
    @SaCheckPermission("wms:putaway:confirm")
    @PostMapping("/{id}/confirm")
    public Result<Void> confirm(@PathVariable @NotNull Long id) {
        putawayService.confirmPutaway(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        log.info("PDA确认上架: taskId={}", id);
        return Result.ok();
    }
}
