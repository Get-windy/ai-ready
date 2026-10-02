package cn.aiedge.erp.stock.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.Warehouse;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.WarehouseService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 库存管理Controller
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Tag(name = "库存管理", description = "库存查询、盘点、调拨等接口")
@RestController
@RequestMapping("/api/erp/stock")
@RequiredArgsConstructor(onConstructor = @__(@Autowired))
public class StockController {

    private final StockService stockService;
    private final WarehouseService warehouseService;
    /**
     * 库存变动流水：这里**只读**。
     * 刻意不注入 {@code IService}——那会顺带给出 save/update/remove 能力，
     * 而"流水只能追加、不能被改"是这张表的语义（写入集中在 `StockServiceImpl.recordStockLog`）。
     */
    private final cn.aiedge.erp.stock.mapper.StockLogMapper stockLogMapper;

    @Operation(summary = "查询仓库列表")
    @SaCheckPermission("stock:view")
    @GetMapping("/warehouses")
    public Result<List<Warehouse>> getWarehouses() {
        return Result.ok(warehouseService.getWarehouseList());
    }

    @Operation(summary = "查询库存详情")
    @SaCheckPermission("stock:detail")
    @GetMapping("/{productId}/{warehouseId}")
    public Result<Stock> getStockDetail(
            @Parameter(description = "产品ID") @PathVariable Long productId,
            @Parameter(description = "仓库ID") @PathVariable Long warehouseId) {
        Stock stock = stockService.getStockDetail(productId, warehouseId);
        if (stock == null) {
            return Result.fail("库存记录不存在");
        }
        return Result.ok(stock);
    }

    @Operation(summary = "冻结库存")
    @SaCheckPermission("stock:freeze")
    @PostMapping("/freeze")
    public Result<Boolean> freezeStock(
            @Parameter(description = "产品ID") @RequestParam Long productId,
            @Parameter(description = "仓库ID") @RequestParam Long warehouseId,
            @Parameter(description = "冻结数量") @RequestParam BigDecimal quantity) {
        boolean success = stockService.freezeStock(productId, warehouseId, quantity);
        if (success) {
            log.info("库存冻结成功: productId={}, warehouseId={}, quantity={}", productId, warehouseId, quantity);
        }
        return Result.ok(success);
    }

    @Operation(summary = "解冻库存")
    @SaCheckPermission("stock:create")
    @PostMapping("/unfreeze")
    public Result<Boolean> unfreezeStock(
            @Parameter(description = "产品ID") @RequestParam Long productId,
            @Parameter(description = "仓库ID") @RequestParam Long warehouseId,
            @Parameter(description = "解冻数量") @RequestParam BigDecimal quantity) {
        boolean success = stockService.unfreezeStock(productId, warehouseId, quantity);
        if (success) {
            log.info("库存解冻成功: productId={}, warehouseId={}, quantity={}", productId, warehouseId, quantity);
        }
        return Result.ok(success);
    }

    @Operation(summary = "库存增加")
    @SaCheckPermission("stock:create")
    @PostMapping("/increase")
    public Result<Boolean> increaseStock(
            @Parameter(description = "产品ID") @RequestParam Long productId,
            @Parameter(description = "仓库ID") @RequestParam Long warehouseId,
            @Parameter(description = "增加数量") @RequestParam BigDecimal quantity,
            @Parameter(description = "核定成本单价（可选；不传=保留原库存单价，不按 0 参与加权）")
            @RequestParam(required = false) BigDecimal unitPrice) {
        boolean success = stockService.increaseStock(productId, warehouseId, quantity, unitPrice);
        if (success) {
            log.info("库存增加成功: productId={}, warehouseId={}, quantity={}, costPrice={}",
                    productId, warehouseId, quantity, unitPrice);
        }
        return Result.ok(success);
    }

    @Operation(summary = "库存减少")
    @SaCheckPermission("stock:create")
    @PostMapping("/decrease")
    public Result<Boolean> decreaseStock(
            @Parameter(description = "产品ID") @RequestParam Long productId,
            @Parameter(description = "仓库ID") @RequestParam Long warehouseId,
            @Parameter(description = "减少数量") @RequestParam BigDecimal quantity) {
        boolean success = stockService.decreaseStock(productId, warehouseId, quantity);
        if (success) {
            log.info("库存减少成功: productId={}, warehouseId={}, quantity={}", productId, warehouseId, quantity);
        }
        return Result.ok(success);
    }

    @Operation(summary = "分页查询库存")
    @SaCheckPermission("stock:list")
    @GetMapping("/page")
    public Result<IPage<Stock>> page(
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") Integer pageNum,
            @Parameter(description = "每页大小") @RequestParam(defaultValue = "20") Integer pageSize,
            @Parameter(description = "产品ID") @RequestParam(required = false) Long productId,
            @Parameter(description = "仓库ID") @RequestParam(required = false) Long warehouseId,
            @Parameter(description = "关键词（产品编码/名称）") @RequestParam(required = false) String keyword) {
        QueryWrapper<Stock> wrapper = new QueryWrapper<Stock>().eq("deleted", 0);
        if (productId != null) wrapper.eq("product_id", productId);
        if (warehouseId != null) wrapper.eq("warehouse_id", warehouseId);
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like("product_code", keyword).or().like("product_name", keyword));
        }
        wrapper.orderByDesc("create_time");
        return Result.ok(stockService.page(new Page<>(pageNum, pageSize), wrapper));
    }

    @Operation(summary = "查询库存详情(by id)")
    @SaCheckPermission("stock:detail")
    @GetMapping("/{id}")
    public Result<Stock> getById(@Parameter(description = "库存ID") @PathVariable Long id) {
        Stock stock = stockService.getById(id);
        if (stock == null) {
            return Result.fail("库存记录不存在");
        }
        return Result.ok(stock);
    }

    @Operation(summary = "库存预警检查")
    @SaCheckPermission("stock:view")
    @GetMapping("/alert")
    public Result<List<Stock>> checkStockAlert() {
        return Result.ok(stockService.checkStockAlert());
    }

    @Operation(summary = "根据产品ID查询库存汇总")
    @SaCheckPermission("stock:detail")
    @GetMapping("/by-product/{productId}")
    public Result<Stock> getByProductId(
            @Parameter(description = "产品ID") @PathVariable Long productId) {
        Stock stock = stockService.getStockByProductId(productId);
        if (stock == null) {
            return Result.fail("该产品暂无库存记录");
        }
        return Result.ok(stock);
    }

    @Operation(summary = "导出库存列表")
    @SaCheckPermission("stock:export")
    @GetMapping("/export")
    public Result<List<Stock>> export() {
        return Result.ok(stockService.list());
    }

    /**
     * 库存变动流水（分页）—— 表 {@code erp_stock_log}，迁移 V11.603.0。
     *
     * <p><b>为什么放在 ERP 侧而不是沿用 WMS 的 {@code /api/wms/inventory/log/page}</b>：
     * WMS 自 V11.600.0 起是**可选**模块，那条路径对未购 WMS 的租户会 403，
     * 而「库存流水」是基础能力。ERP 侧的流水**对 WMS 租户同样完整**
     * （WMS 轨的写入最终也会经 {@code InventoryServiceImpl} 落到 {@code StockServiceImpl}），
     * 所以前端可以统一读这一个端点，不必按模块分叉。</p>
     *
     * <p>权限码 {@code stock:log:list} 归模块 {@code warehouse}（基础，人人都有）。</p>
     */
    @Operation(summary = "库存变动流水（分页）")
    @SaCheckPermission("stock:log:list")
    @GetMapping("/log/page")
    public Result<IPage<cn.aiedge.erp.stock.entity.StockLog>> pageLog(
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") long pageNum,
            @Parameter(description = "每页条数") @RequestParam(defaultValue = "20") long pageSize,
            @Parameter(description = "商品ID") @RequestParam(required = false) Long productId,
            @Parameter(description = "仓库ID") @RequestParam(required = false) Long warehouseId,
            @Parameter(description = "变动类型 INCREASE / DECREASE / ADJUST") @RequestParam(required = false) String changeType,
            @Parameter(description = "来源单据号（模糊）") @RequestParam(required = false) String sourceNo) {
        QueryWrapper<cn.aiedge.erp.stock.entity.StockLog> qw = new QueryWrapper<>();
        qw.eq(productId != null, "product_id", productId)
                .eq(warehouseId != null, "warehouse_id", warehouseId)
                .eq(StringUtils.hasText(changeType), "change_type", changeType)
                .like(StringUtils.hasText(sourceNo), "source_no", sourceNo)
                .eq("deleted", 0)
                .orderByDesc("create_time", "id");
        return Result.ok(stockLogMapper.selectPage(new Page<>(pageNum, Math.min(pageSize, 200)), qw));
    }
}
