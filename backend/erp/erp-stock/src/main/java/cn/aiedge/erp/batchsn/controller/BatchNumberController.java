package cn.aiedge.erp.batchsn.controller;

import cn.aiedge.erp.batchsn.controller.dto.BatchQueryRequest;
import cn.aiedge.erp.batchsn.controller.dto.CreateBatchRequest;
import cn.aiedge.erp.batchsn.controller.dto.BatchTransferRequest;
import cn.aiedge.erp.batchsn.controller.dto.BatchInventoryRequest;
import cn.aiedge.erp.batchsn.controller.dto.BatchAdvancedSearchRequest;
import cn.aiedge.erp.batchsn.controller.response.BatchApiResponse;
import cn.aiedge.erp.batchsn.controller.util.ApiCacheManager;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.service.BatchNumberService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

@RestController
@RequestMapping("/api/erp/batch-sn/batches")
@RequiredArgsConstructor
@Validated
@Slf4j
@Tag(name = "批次管理", description = "批次CRUD操作、入库出库、转移盘点等接口")
public class BatchNumberController {

    /** 导出单次最多行数：避免 size=Integer.MAX_VALUE 导致全表加载。 */
    private static final int MAX_EXPORT_ROWS = 10000;

    private final BatchNumberService batchNumberService;
    private final ApiCacheManager cacheManager;
    
    @Operation(summary = "创建批次", description = "创建新的批次记录，支持自动生成批次号")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "批次创建成功", 
            content = @Content(schema = @Schema(implementation = BatchApiResponse.class))),
        @ApiResponse(responseCode = "400", description = "请求参数错误"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:create")
    @PostMapping
    public ResponseEntity<BatchApiResponse<BatchNumber>> createBatch(@Valid @RequestBody CreateBatchRequest request) {
        log.info("创建批次请求: {}", request);
        BatchNumber batch = convertToEntity(request);
        BatchNumber created = batchNumberService.createBatch(batch);
        cacheManager.clearAllListCache();
        log.info("批次创建成功: ID={}, BatchNo={}", created.getId(), created.getBatchNo());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(BatchApiResponse.created(created));
    }
    
    @Operation(summary = "分页查询批次", description = "支持按批次号、产品编码、状态等条件分页查询")
    @SaCheckPermission("erp:batch:list")
    @GetMapping("/page")
    public ResponseEntity<BatchApiResponse<com.baomidou.mybatisplus.extension.plugins.pagination.Page<BatchNumber>>> pageBatches(@Valid BatchQueryRequest request) {
        log.debug("分页查询批次: {}", request);
        request.validate();
        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<BatchNumber>(request.getPage(), request.getSize());
        // 使用 service 的分页方法
        List<BatchNumber> list = batchNumberService.listBatches(
            request.getBatchNo(), request.getProductCode(), request.getStatus(),
            request.getSourceType(), request.getWarehouseId(), request.getPage(), request.getSize()
        );
        page.setRecords(list);
        page.setTotal(batchNumberService.countBatches(
            request.getBatchNo(), request.getProductCode(), request.getStatus(),
            request.getSourceType(), request.getWarehouseId()
        ));
        return ResponseEntity.ok(BatchApiResponse.success(page));
    }

    @Operation(summary = "查询批次详情", description = "根据批次ID查询批次详情信息，支持缓存")
    @Parameter(name = "id", description = "批次ID", required = true, example = "1")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "批次详情查询成功"),
        @ApiResponse(responseCode = "404", description = "批次未找到"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:detail")
    @GetMapping("/{id}")
    public ResponseEntity<BatchApiResponse<BatchNumber>> getBatch(@PathVariable @NotNull Long id) {
        log.debug("查询批次详情: ID={}", id);
        BatchNumber cachedBatch = cacheManager.getBatchCache(id);
        if (cachedBatch != null) {
            log.debug("从缓存获取批次: ID={}", id);
            return ResponseEntity.ok(BatchApiResponse.success(cachedBatch));
        }
        BatchNumber batch = batchNumberService.getBatchById(id);
        if (batch == null) {
            log.warn("批次未找到: ID={}", id);
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到"));
        }
        cacheManager.setBatchCache(id, batch);
        return ResponseEntity.ok(BatchApiResponse.success(batch));
    }
    
    @SaCheckPermission("erp:batch:list")
    @GetMapping
    public ResponseEntity<BatchApiResponse<List<BatchNumber>>> listBatches(@Valid BatchQueryRequest request) {
        log.debug("查询批次列表: {}", request);
        request.validate();
        String queryHash = cacheManager.generateQueryHash(request);
        List<BatchNumber> cachedBatches = cacheManager.getListCache(queryHash);
        if (cachedBatches != null) {
            log.debug("从缓存获取批次列表: queryHash={}, count={}", queryHash, cachedBatches.size());
            return ResponseEntity.ok(BatchApiResponse.success(cachedBatches));
        }
        List<BatchNumber> batches = batchNumberService.listBatches(
            request.getBatchNo(), request.getProductCode(), request.getStatus(),
            request.getSourceType(), request.getWarehouseId(), request.getPage(), request.getSize()
        );
        cacheManager.setListCache(queryHash, batches);
        log.debug("批次列表查询成功: count={}", batches.size());
        return ResponseEntity.ok(BatchApiResponse.success(batches));
    }
    
    @SaCheckPermission("erp:batch:update")
    @PutMapping("/{id}")
    public ResponseEntity<BatchApiResponse<BatchNumber>> updateBatch(
        @PathVariable @NotNull Long id, @Valid @RequestBody CreateBatchRequest request) {
        log.info("更新批次信息: ID={}, request={}", id, request);
        BatchNumber batch = convertToEntity(request);
        batch.setId(id);
        BatchNumber updated = batchNumberService.updateBatch(id, batch);
        if (updated == null) {
            log.warn("批次更新失败: ID={} 未找到", id);
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到"));
        }
        cacheManager.evictBatchCache(id);
        cacheManager.clearAllListCache();
        log.info("批次更新成功: ID={}", id);
        return ResponseEntity.ok(BatchApiResponse.success(updated));
    }
    
    @SaCheckPermission("erp:batch:update-status")
    @PatchMapping("/status")
    public ResponseEntity<BatchApiResponse<Integer>> updateBatchStatus(
        @NotNull @RequestBody List<Long> batchIds, @NotBlank @RequestParam String newStatus) {
        log.info("批量更新批次状态: batchIds={}, newStatus={}", batchIds, newStatus);
        if (batchIds.isEmpty()) {
            return ResponseEntity.badRequest().body(BatchApiResponse.error("批次ID列表不能为空"));
        }
        int updated = batchNumberService.updateBatchStatus(batchIds, newStatus);
        batchIds.forEach(cacheManager::evictBatchCache);
        cacheManager.clearAllListCache();
        log.info("批次状态批量更新完成: updatedCount={}", updated);
        return ResponseEntity.ok(BatchApiResponse.success(updated));
    }
    
    @Operation(summary = "批次入库", description = "执行批次入库操作")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "入库成功"),
        @ApiResponse(responseCode = "400", description = "请求参数错误"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:inbound")
    @PostMapping("/inbound")
    public ResponseEntity<BatchApiResponse<BatchNumber>> inbound(
        @Valid @RequestBody CreateBatchRequest request,
        @NotNull @RequestParam Long warehouseId,
        @NotBlank @RequestParam String warehouseName,
        @RequestParam(required = false) Long locationId) {
        log.info("批次入库请求: batchNo={}, warehouseId={}", request.getBatchNo(), warehouseId);
        BatchNumber batch = convertToEntity(request);
        BatchNumber result = batchNumberService.inbound(batch, warehouseId, warehouseName, locationId);
        cacheManager.clearAllListCache();
        log.info("批次入库成功: ID={}, BatchNo={}", result.getId(), result.getBatchNo());
        return ResponseEntity.ok(BatchApiResponse.success(result));
    }
    
    @Operation(summary = "批次出库", description = "执行批次出库操作")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "出库成功"),
        @ApiResponse(responseCode = "400", description = "出库数量必须大于0"),
        @ApiResponse(responseCode = "404", description = "批次未找到或库存不足"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:outbound")
    @PostMapping("/outbound")
    public ResponseEntity<BatchApiResponse<BatchNumber>> outbound(
        @NotNull @RequestParam Long batchId,
        @NotNull @RequestParam BigDecimal quantity,
        @NotNull @RequestParam Long warehouseId,
        @RequestParam(required = false) Long locationId) {
        log.info("批次出库请求: batchId={}, quantity={}", batchId, quantity);
        if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
            return ResponseEntity.badRequest().body(BatchApiResponse.error("出库数量必须大于0"));
        }
        BatchNumber result = batchNumberService.outbound(batchId, quantity, warehouseId, locationId);
        if (result == null) {
            log.warn("批次出库失败: batchId={} 未找到或库存不足", batchId);
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到或库存不足"));
        }
        cacheManager.evictBatchCache(batchId);
        cacheManager.clearAllListCache();
        log.info("批次出库成功: batchId={}, quantity={}", batchId, quantity);
        return ResponseEntity.ok(BatchApiResponse.success(result));
    }
    
    @SaCheckPermission("erp:batch:inspect")
    @PostMapping("/{id}/quality-inspection")
    public ResponseEntity<BatchApiResponse<BatchNumber>> qualityInspection(
        @PathVariable @NotNull Long id,
        @NotBlank @RequestParam String status,
        @NotBlank @RequestParam String inspectorId,
        @NotBlank @RequestParam String inspectorName) {
        log.info("批次质检请求: batchId={}, status={}, inspector={}", id, status, inspectorName);
        BatchNumber result = batchNumberService.qualityInspection(id, status, inspectorId, inspectorName);
        if (result == null) {
            log.warn("批次质检失败: batchId={} 未找到", id);
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到"));
        }
        cacheManager.evictBatchCache(id);
        cacheManager.clearAllListCache();
        log.info("批次质检成功: batchId={}, status={}", id, status);
        return ResponseEntity.ok(BatchApiResponse.success(result));
    }
    
    @SaCheckPermission("erp:batch:view")
    @GetMapping("/expiring-warning")
    public ResponseEntity<BatchApiResponse<List<BatchNumber>>> getExpiringBatches(
        @RequestParam(defaultValue = "30") @Min(1) int warningDays) {
        log.debug("查询临期批次: warningDays={}", warningDays);
        List<BatchNumber> batches = batchNumberService.getExpiringBatches(warningDays);
        log.debug("临期批次查询成功: count={}", batches.size());
        return ResponseEntity.ok(BatchApiResponse.success(batches));
    }
    
    @SaCheckPermission("erp:batch:view")
    @GetMapping("/stock-summary")
    public ResponseEntity<BatchApiResponse<List<BatchNumber>>> getStockSummary() {
        log.debug("查询批次库存汇总");
        List<BatchNumber> summary = batchNumberService.getStockSummary();
        log.debug("批次库存汇总查询成功: count={}", summary.size());
        return ResponseEntity.ok(BatchApiResponse.success(summary));
    }
    
    @SaCheckPermission("erp:batch:check")
    @GetMapping("/validate-batch-no")
    public ResponseEntity<BatchApiResponse<Boolean>> validateBatchNo(@NotBlank @RequestParam String batchNo) {
        log.debug("验证批次号唯一性: batchNo={}", batchNo);
        boolean exists = batchNumberService.batchNoExists(batchNo);
        log.debug("批次号验证结果: batchNo={}, exists={}", batchNo, exists);
        return ResponseEntity.ok(BatchApiResponse.success(!exists));
    }
    
    @SaCheckPermission("erp:batch:view")
    @GetMapping("/cache-stats")
    public ResponseEntity<BatchApiResponse<ApiCacheManager.CacheStats>> getCacheStats() {
        ApiCacheManager.CacheStats stats = cacheManager.getCacheStats();
        return ResponseEntity.ok(BatchApiResponse.success(stats));
    }
    
    @SaCheckPermission("erp:batch:clear")
    @DeleteMapping("/clear-cache")
    public ResponseEntity<BatchApiResponse<String>> clearCache() {
        cacheManager.clearAllCache();
        log.info("批次缓存已全部清除");
        return ResponseEntity.ok(BatchApiResponse.success("缓存已清除"));
    }
    
    @Operation(summary = "批次转移", description = "执行批次在不同仓库/库位间的转移操作")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "转移成功"),
        @ApiResponse(responseCode = "400", description = "请求参数错误"),
        @ApiResponse(responseCode = "404", description = "批次未找到或库存不足"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:transfer")
    @PostMapping("/transfer")
    public ResponseEntity<BatchApiResponse<BatchNumber>> transferBatch(@Valid @RequestBody BatchTransferRequest request) {
        log.info("批次转移请求: {}", request);
        try {
            request.validate();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(BatchApiResponse.error(e.getMessage()));
        }
        BatchNumber result = batchNumberService.transfer(
            request.getBatchId(), request.getFromWarehouseId(), request.getToWarehouseId(),
            request.getFromLocationId(), request.getToLocationId(), request.getQuantity(), request.getRemark()
        );
        if (result == null) {
            log.warn("批次转移失败: batchId={} 未找到或库存不足", request.getBatchId());
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到或库存不足"));
        }
        cacheManager.evictBatchCache(request.getBatchId());
        cacheManager.clearAllListCache();
        log.info("批次转移成功: batchId={}, fromWarehouse={}, toWarehouse={}", 
            request.getBatchId(), request.getFromWarehouseId(), request.getToWarehouseId());
        return ResponseEntity.ok(BatchApiResponse.success(result));
    }
    
    @Operation(summary = "批次盘点", description = "执行批次盘点操作")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "盘点成功"),
        @ApiResponse(responseCode = "400", description = "请求参数错误"),
        @ApiResponse(responseCode = "404", description = "批次未找到"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:update")
    @PostMapping("/inventory")
    public ResponseEntity<BatchApiResponse<BatchNumber>> inventoryBatch(@Valid @RequestBody BatchInventoryRequest request) {
        log.info("批次盘点请求: {}", request);
        try {
            request.validate();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(BatchApiResponse.error(e.getMessage()));
        }
        BatchNumber result = batchNumberService.inventory(
            request.getBatchId(), request.getPhysicalQuantity(), request.getAdjustmentQuantity(),
            request.getAdjustmentReason(), request.getOperatorId(), request.getOperatorName()
        );
        if (result == null) {
            log.warn("批次盘点失败: batchId={} 未找到", request.getBatchId());
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(BatchApiResponse.notFound("批次未找到"));
        }
        cacheManager.evictBatchCache(request.getBatchId());
        cacheManager.clearAllListCache();
        log.info("批次盘点完成: batchId={}, physicalQty={}", request.getBatchId(), request.getPhysicalQuantity());
        return ResponseEntity.ok(BatchApiResponse.success(result));
    }
    
    @Operation(summary = "批次高级搜索", description = "支持多条件复杂查询")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "搜索成功"),
        @ApiResponse(responseCode = "400", description = "请求参数错误"),
        @ApiResponse(responseCode = "500", description = "服务器内部错误")
    })
    @SaCheckPermission("erp:batch:list")
    @PostMapping("/search")
    public ResponseEntity<BatchApiResponse<List<BatchNumber>>> advancedSearch(@Valid @RequestBody BatchAdvancedSearchRequest request) {
        log.debug("批次高级搜索请求: {}", request);
        try {
            request.validate();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(BatchApiResponse.error(e.getMessage()));
        }
        if (request.isExport()) {
            // 多取一行用于判断是否超限，超限直接报错而不是静默截断
            request.setSize(MAX_EXPORT_ROWS + 1);
            log.info("批次导出请求: query={}", request);
        }
        List<BatchNumber> batches = batchNumberService.searchBatches(
            request.getBatchNo(), request.getProductCode(), request.getProductName(),
            request.getStatus(), request.getQualityStatus(), request.getSourceType(),
            request.getProductionDateStart(), request.getProductionDateEnd(),
            request.getExpirationDateStart(), request.getExpirationDateEnd(),
            request.getWarehouseId(), request.getWarehouseName(),
            request.getSortField(), request.getSortDirection(),
            request.getPage(), request.getSize()
        );
        if (request.isExport() && batches.size() > MAX_EXPORT_ROWS) {
            log.warn("批次导出超过上限: count={}, limit={}", batches.size(), MAX_EXPORT_ROWS);
            return ResponseEntity.badRequest().body(BatchApiResponse.error(
                    "导出数据超过 " + MAX_EXPORT_ROWS + " 行，请缩小筛选范围后重试"));
        }
        log.debug("批次高级搜索完成: count={}", batches.size());
        return ResponseEntity.ok(BatchApiResponse.success(batches));
    }
    
    @SaCheckPermission("erp:batch:export")
    @GetMapping("/export")
    public ResponseEntity<?> exportBatches(@Valid BatchQueryRequest request) {
        log.info("批次数据导出请求: {}", request);
        List<BatchNumber> batches = batchNumberService.listBatches(
            request.getBatchNo(), request.getProductCode(), request.getStatus(),
            request.getSourceType(), request.getWarehouseId(), 1, Integer.MAX_VALUE
        );
        log.info("批次导出完成: count={}", batches.size());
        return ResponseEntity.ok(BatchApiResponse.success(batches));
    }
    
    private BatchNumber convertToEntity(CreateBatchRequest request) {
        BatchNumber batch = new BatchNumber();
        batch.setBatchNo(request.getBatchNo());
        batch.setProductId(request.getProductId());
        batch.setProductCode(request.getProductCode());
        batch.setProductName(request.getProductName());
        batch.setSpecification(request.getSpecification());
        batch.setUnit(request.getUnit());
        batch.setProductionDate(request.getProductionDate());
        batch.setExpirationDate(request.getExpirationDate());
        batch.setBatchStatus(request.getBatchStatus());
        batch.setTotalQuantity(request.getTotalQuantity());
        batch.setAvailableQuantity(request.getAvailableQuantity());
        batch.setSourceType(request.getSourceType());
        batch.setSourceRefNo(request.getSourceRefNo());
        batch.setWarehouseId(request.getWarehouseId());
        batch.setWarehouseName(request.getWarehouseName());
        batch.setLocationId(request.getLocationId());
        batch.setQualityStatus(request.getQualityStatus());
        return batch;
    }
}