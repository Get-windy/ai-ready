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
    private final cn.aiedge.erp.stock.service.ProductService productService;
    private final WarehouseService warehouseService;
    private final cn.aiedge.base.security.UserDataScopeFilter userDataScopeFilter;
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
        List<Warehouse> list = warehouseService.getWarehouseList();
        // 仓库数据权限：全站仓库下拉都走这里，配置了 warehouse 维度就只剩被授权的仓库
        java.util.Set<String> allowed = userDataScopeFilter.allowedIds("warehouse");
        if (allowed != null) {
            list = list.stream()
                    .filter(w -> w.getId() != null && allowed.contains(String.valueOf(w.getId())))
                    .toList();
        }
        return Result.ok(list);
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

    // ⚠️ 2026-10-04 移除：原 POST /increase 与 POST /decrease 两个「裸写端点」。
    //
    // 移除理由：它们直接调 StockService.increaseStock/decreaseStock，**不落任何单据、不发任何事件通知**
    // —— 正是"改了 erp_stock 却不通知 wms 库位账"的写入口，是 Σ wms_inventory = erp_stock 不变式的破坏源
    // （与 #15/#16 同一类）。全仓无业务调用方：前端零命中；仅 tools/verify-stock-snapshot.cjs 用过
    // （该脚本每次运行都在制造 Σ 漂移，已立待办改为走「库存调整单」）。
    //
    // 本仓所有正当的库存变动都有单据背书：采购入库/销售出库/退货/换货/零售/其他出入库 → InventoryChangeEvent；
    // 盘点/外部镜像 → 库存调整单（StockService.adjustToAbsolute）。手工改某个商品的库存数，请走「库存调整单」。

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
        wrapper.orderByDesc("create_time").orderByDesc("id");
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

    @Operation(summary = "根据产品ID查询库存汇总",
            description = "商品存在但无库存行时返回 found=true、数量为 0，而不是 500；商品不存在返回 PRODUCT_NOT_FOUND")
    @SaCheckPermission("stock:detail")
    @GetMapping("/by-product/{productId}")
    public Result<Stock> getByProductId(
            @Parameter(description = "产品ID") @PathVariable Long productId) {
        Stock stock = stockService.getStockByProductId(productId);
        if (stock != null) {
            stock.setFound(true);
            return Result.ok(stock);
        }
        cn.aiedge.erp.stock.entity.Product product = productService.getById(productId);
        if (product == null) {
            return Result.fail(cn.aiedge.common.exception.ErrorCodes.PRODUCT_NOT_FOUND, 404, "商品不存在");
        }
        Stock empty = new Stock();
        empty.setProductId(productId);
        empty.setProductName(product.getProductName());
        empty.setProductCode(product.getProductCode());
        empty.setUnit(product.getUnit());
        empty.setQuantity(BigDecimal.ZERO);
        empty.setAvailableQuantity(BigDecimal.ZERO);
        empty.setFrozenQuantity(BigDecimal.ZERO);
        empty.setFound(true);
        return Result.ok(empty);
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
