package cn.aiedge.erp.stock.controller;

import cn.aiedge.base.service.SysConfigService;
import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.stock.enums.InventoryMode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 库存管理模式控制器（租户级默认值）
 *
 * <p><b>语义</b>：{@code inventory.mode} 只决定**后续新建商品**的默认特性，
 * 不改变任何存量商品，也不是运行期的库存行为开关。商品上的
 * {@code is_batch_expiry_managed / is_batch_managed / is_serial_managed}
 * 彼此独立，允许多个特性同时开启；因此这里的 BATCH/SERIAL/SKU 是
 * 「默认组合」，不是互斥的业务约束。</p>
 *
 * <p>映射关系见 {@link cn.aiedge.erp.stock.enums.InventoryModeDefaults}：
 * BATCH → 批次+效期开、序列号关；SERIAL → 序列号开、批次/效期关；
 * SKU → 三者全关。配置值非法时按 SKU 处理并记录 warning。</p>
 */
@Slf4j
@Tag(name = "库存管理模式")
@RestController
@RequestMapping("/api/erp/inventory-mode")
@RequiredArgsConstructor
public class InventoryModeController {

    private static final String CONFIG_KEY = "inventory.mode";

    private final SysConfigService configService;

    @Operation(summary = "获取当前租户的默认库存管理模式",
            description = "该值仅用于后续新建商品时的默认特性初始化，不影响已有商品。")
    @SaCheckPermission("stock:inventory-mode:view")
    @GetMapping
    public Result<InventoryMode> getMode() {
        String value = configService.getValue(CONFIG_KEY, "SKU");
        return Result.ok(InventoryMode.fromString(value));
    }

    @Operation(summary = "设置新建商品的默认库存管理模式",
            description = "只影响设置之后新建的商品，不回溯修改已有商品；"
                    + "商品上的批次/效期/序列号三个开关彼此独立，后续仍可同时开启多个特性。")
    @SaCheckPermission("stock:inventory-mode:update")
    @PutMapping
    public Result<Void> setMode(@RequestBody InventoryModeRequest request) {
        configService.setValue(CONFIG_KEY, request.getMode().name(), "string", "inventory",
                "新建商品默认库存管理模式（不回溯存量商品）");
        return Result.ok();
    }

    @Operation(summary = "获取所有支持的库存管理模式",
            description = "返回的是新建商品可选的默认特性组合，不是互斥的库存业务模式。")
    @SaCheckPermission("stock:inventory-mode:list")
    @GetMapping("/options")
    public Result<List<ModeOption>> getOptions() {
        return Result.ok(List.of(
                new ModeOption("BATCH", "批次+效期管理",
                        "新建商品默认开启批次与效期管理，序列号关闭；已有商品不受影响"),
                new ModeOption("SERIAL", "序列号管理",
                        "新建商品默认开启序列号管理，批次/效期关闭；已有商品不受影响"),
                new ModeOption("SKU", "SKU管理",
                        "新建商品三项追踪特性都关闭，按 SKU 汇总管理；已有商品不受影响")
        ));
    }

    @lombok.Data
    public static class InventoryModeRequest {
        private InventoryMode mode;
    }

    @lombok.Data
    @lombok.AllArgsConstructor
    public static class ModeOption {
        private String value;
        private String label;
        private String description;
    }
}
