package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsLocation;
import cn.aiedge.wms.entity.WmsMoveDetail;
import cn.aiedge.wms.entity.WmsMoveTask;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.move.service.MoveService;
import cn.aiedge.wms.warehouse.service.WarehouseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/warehouse/move")
@Tag(name = "PDA-移库")
@RequiredArgsConstructor
public class PdaMoveController {

    private final MoveService moveService;
    private final WarehouseService warehouseService;

    private static final long DEFAULT_USER_ID = 1L;
    private static final String DEFAULT_USER_NAME = "PDA操作员";

    /** 创建请求：单头 + 明细（明细可空，只建单头时留空）。 */
    public record MoveCreateRequest(WmsMoveTask task, List<WmsMoveDetail> items) {
    }

    @Operation(summary = "创建移库任务（可同时提交明细）")
    @SaCheckPermission("wms:move:create")
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody MoveCreateRequest request) {
        WmsMoveTask task = request == null ? null : request.task();
        if (task == null) {
            return Result.fail("缺少移库任务信息");
        }
        if (task.getWarehouseId() == null) {
            return Result.fail("请指定移库仓库");
        }
        List<WmsMoveDetail> items = request.items() == null ? List.of() : request.items();
        // 先校验并补全货位 ID，再落库：校验失败不留孤儿单头
        resolveAndValidate(task.getWarehouseId(), items);
        WmsMoveTask created = moveService.createWithDetails(task, items);
        log.info("PDA创建移库任务: id={}, taskNo={}, items={}",
                created.getId(), created.getTaskNo(), items.size());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("id", created.getId());
        data.put("taskNo", created.getTaskNo());
        return Result.ok(data);
    }

    @Operation(summary = "获取移库任务详情（含明细）")
    @SaCheckPermission("wms:move:detail")
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable @NotNull Long id) {
        WmsMoveTask task = moveService.getTaskById(id);
        if (task == null) return Result.fail("移库任务不存在");
        List<Map<String, Object>> items = PdaItemViews.move(moveService.listByTaskId(id));
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("task", task);
        data.put("items", items);
        data.put("details", items);
        return Result.ok(data);
    }

    @Operation(summary = "执行移库")
    @SaCheckPermission("wms:move:execute")
    @PostMapping("/{id}/execute")
    public Result<Void> execute(@PathVariable @NotNull Long id) {
        moveService.executeMove(id, DEFAULT_USER_ID, DEFAULT_USER_NAME);
        log.info("PDA执行移库: taskId={}", id);
        return Result.ok();
    }

    /**
     * 按仓库货位表把 from/to 货位编码补成 ID，并做执行前的必填校验。
     *
     * <p>PDA 上只让操作员选「货位编码」（扫码/下拉都是编码），但执行移库的库存移动
     * 需要 locationId，这里一次性换算，避免建完单才在执行时报「未设置源/目标货位」。</p>
     */
    private void resolveAndValidate(Long warehouseId, List<WmsMoveDetail> items) {
        if (items.isEmpty()) {
            return;
        }
        Map<String, Long> idByCode = new HashMap<>();
        List<WmsLocation> locations = warehouseService.listByWarehouseId(warehouseId);
        if (locations != null) {
            for (WmsLocation location : locations) {
                if (StringUtils.hasText(location.getLocationCode())) {
                    idByCode.put(location.getLocationCode(), location.getId());
                }
            }
        }
        int lineNo = 1;
        for (WmsMoveDetail item : items) {
            String line = "移库明细第" + lineNo++ + "行";
            if (item.getProductId() == null) {
                throw new WmsBusinessException(line + "请选择商品");
            }
            if (item.getQuantity() == null || item.getQuantity().signum() <= 0) {
                throw new WmsBusinessException(line + "移库数量必须大于0");
            }
            if (item.getFromLocationId() == null && StringUtils.hasText(item.getFromLocationCode())) {
                item.setFromLocationId(idByCode.get(item.getFromLocationCode()));
            }
            if (item.getToLocationId() == null && StringUtils.hasText(item.getToLocationCode())) {
                item.setToLocationId(idByCode.get(item.getToLocationCode()));
            }
            if (item.getFromLocationId() == null) {
                throw new WmsBusinessException(line + "源货位不存在或不属于当前仓库");
            }
            if (item.getToLocationId() == null) {
                throw new WmsBusinessException(line + "目标货位不存在或不属于当前仓库");
            }
            if (item.getFromLocationId().equals(item.getToLocationId())) {
                throw new WmsBusinessException(line + "源货位与目标货位不能相同");
            }
        }
    }
}
