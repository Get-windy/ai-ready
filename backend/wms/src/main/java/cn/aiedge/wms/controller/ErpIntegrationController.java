package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.check.service.CheckService;
import cn.aiedge.wms.entity.WmsCheckTask;
import cn.aiedge.wms.entity.WmsReceiptDetail;
import cn.aiedge.wms.entity.WmsPickTask;
import cn.aiedge.wms.entity.WmsReceiptTask;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.pick.service.PickService;
import cn.aiedge.wms.receipt.service.ReceiptService;
import cn.aiedge.wms.ship.service.ShipService;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * ERP 集成控制器 - WMS 接收来自 ERP 的下游指令
 */
@Slf4j
@RestController
@RequestMapping("/api/wms/erp")
@RequiredArgsConstructor
@Tag(name = "ERP 集成", description = "WMS 接收来自 ERP 的业务指令")
public class ErpIntegrationController {

    private final ReceiptService receiptService;
    private final PickService pickService;
    private final CheckService checkService;
    private final ShipService shipService;

    @PostMapping("/purchase-order")
    @Operation(summary = "WMS 接收采购订单", description = "ERP 下发采购订单，WMS 创建入库收货任务")
    public Result<String> receivePurchaseOrder(@RequestBody JsonNode payload) {
        log.info("WMS 收到 ERP 采购订单: {}", payload);

        Long purchaseOrderId = payload.path("id").asLong();
        String purchaseOrderNo = payload.path("orderNo").asText("");

        // 从 ERP 下发采购订单 payload 构建收货任务与明细（真实数据）
        WmsReceiptTask newTask = new WmsReceiptTask();
        newTask.setTaskNo("RC" + System.currentTimeMillis());
        newTask.setSourceType(0); // 采购入库（枚举与前端对齐：0-采购入库 1-生产入库 2-退货入库 3-调拨入库 4-其他）
        newTask.setSourceOrderId(purchaseOrderId);
        newTask.setSourceOrderNo(purchaseOrderNo);
        newTask.setWarehouseId(payload.has("warehouseId") ? payload.path("warehouseId").asLong() : null);
        newTask.setWarehouseName(payload.path("warehouseName").asText(""));
        newTask.setSupplierId(payload.has("supplierId") ? payload.path("supplierId").asLong() : null);
        newTask.setSupplierName(payload.path("supplierName").asText(""));
        newTask.setStatus(0); // 待收货
        newTask.setPriority(0); // 普通
        newTask.setTotalItems(payload.path("itemCount").asInt(0));
        newTask.setTotalQuantity(BigDecimal.valueOf(payload.path("totalQuantity").asDouble(0)));
        newTask.setReceivedQuantity(BigDecimal.ZERO);
        newTask.setExpectedTime(LocalDateTime.now().plusDays(3));
        newTask.setRemark("ERP采购订单自动创建");

        receiptService.saveTask(newTask);

        // 创建明细
        JsonNode items = payload.path("items");
        if (items.isArray()) {
            int lineNo = 1;
            for (JsonNode item : items) {
                WmsReceiptDetail detail = new WmsReceiptDetail();
                detail.setTaskId(newTask.getId());
                detail.setLineNo(lineNo++);
                detail.setProductId(item.path("productId").asLong());
                detail.setProductCode(item.path("productCode").asText(""));
                detail.setProductName(item.path("productName").asText(""));
                detail.setProductSpec(item.path("spec").asText(""));
                detail.setProductUnit(item.path("unit").asText(""));
                detail.setExpectedQuantity(BigDecimal.valueOf(item.path("quantity").asDouble(0)));
                detail.setReceivedQuantity(BigDecimal.ZERO);
                detail.setStatus(0); // 待收货
                // 采购成本随下推带入（审计 A2 / D-5）：取 ERP 下发的 unitPrice，缺省回退 price；
                // 非正数视为"无成本"留 null —— 确认收货时仍会按采购订单行单价兜底解析，绝不按 0 兜底。
                BigDecimal pushedPrice = item.hasNonNull("unitPrice")
                        ? item.path("unitPrice").decimalValue()
                        : (item.hasNonNull("price") ? item.path("price").decimalValue() : null);
                detail.setUnitCost(pushedPrice != null && pushedPrice.compareTo(BigDecimal.ZERO) > 0
                        ? pushedPrice : null);
                receiptService.saveDetail(detail);
            }
        }

        log.info("收货任务已创建: taskNo={}, sourceOrderNo={}", newTask.getTaskNo(), purchaseOrderNo);
        return Result.ok("收货任务已创建，任务单号: " + newTask.getTaskNo());
    }

    @PostMapping("/sale-order")
    @Operation(summary = "WMS 接收销售订单", description = "ERP 下发销售订单，WMS 创建出库拣货任务")
    public Result<String> receiveSaleOrder(@RequestBody JsonNode payload) {
        log.info("WMS 收到 ERP 销售订单: {}", payload);

        Long saleOrderId = payload.path("id").asLong();
        if (saleOrderId == null || saleOrderId == 0L) {
            return Result.fail("销售订单缺少有效的订单ID，未创建拣货任务");
        }

        // 按销售订单生成波次/任务/明细（订单头与可拣货行经 SaleOrderProvider 获取，WMS 不直连销售模块）
        List<WmsPickTask> tasks = pickService.createTasksForOrders(List.of(saleOrderId));
        if (tasks.isEmpty()) {
            // 不再谎报：订单不存在 / 状态不允许拣货 / 无可拣明细 / 已有未结束任务时如实说明
            return Result.ok("未创建拣货任务：订单不存在、状态不允许拣货、无可拣明细，或已存在未结束的拣货任务");
        }
        String taskNos = tasks.stream().map(WmsPickTask::getTaskNo).collect(Collectors.joining(", "));
        log.info("拣货任务已创建: saleOrderId={}, taskNos={}", saleOrderId, taskNos);
        return Result.ok("拣货任务已创建，任务单号: " + taskNos);
    }

    @PostMapping("/sale-outbound")
    @Operation(summary = "WMS 接收销售出库单下达",
            description = "ERP 销售出库单审批通过（下达），WMS 创建发货任务（覆盖不拣货直接发货）")
    public Result<String> receiveSaleOutbound(@RequestBody JsonNode payload) {
        log.info("WMS 收到 ERP 销售出库单下达: {}", payload);

        Long outboundId = payload.path("id").asLong();
        String outboundNo = payload.path("outboundNo").asText("");
        // 来源销售订单：出库过账的唯一去向。发货单建单会校验其存在/归属/状态，这里不绕过。
        Long saleOrderId = payload.hasNonNull("orderId") ? payload.path("orderId").asLong()
                : (payload.hasNonNull("saleOrderId") ? payload.path("saleOrderId").asLong() : null);
        String saleOrderNo = payload.path("orderNo").asText("");

        WmsShipTask task = new WmsShipTask();
        task.setSourceOrderId(saleOrderId);
        // 来源单号优先取出库单号（#23 幂等判据），缺省回退销售订单号
        task.setSourceOrderNo(StringUtils.hasText(outboundNo) ? outboundNo : saleOrderNo);
        task.setWarehouseId(payload.hasNonNull("warehouseId") ? payload.path("warehouseId").asLong() : null);
        task.setWarehouseName(payload.path("warehouseName").asText(""));
        task.setCustomerId(payload.hasNonNull("customerId") ? payload.path("customerId").asLong() : null);
        task.setCustomerName(payload.path("customerName").asText(""));
        task.setStatus(WmsTaskStatus.PENDING);
        task.setRemark("ERP销售出库单[" + outboundNo + "]下达自动下推");

        List<WmsShipDetail> details = new ArrayList<>();
        JsonNode items = payload.path("items");
        BigDecimal total = BigDecimal.ZERO;
        if (items.isArray()) {
            int lineNo = 1;
            for (JsonNode item : items) {
                Long productId = item.path("productId").asLong();
                BigDecimal qty = BigDecimal.valueOf(item.path("quantity").asDouble(0));
                if (productId == null || productId == 0L || qty.signum() <= 0) {
                    continue;
                }
                WmsShipDetail d = new WmsShipDetail();
                d.setLineNo(lineNo++);
                d.setProductId(productId);
                d.setProductCode(item.path("productCode").asText(""));
                d.setProductName(item.path("productName").asText(""));
                d.setProductSpec(item.path("spec").asText(""));
                d.setProductUnit(item.path("unit").asText(""));
                d.setExpectedQuantity(qty);
                d.setBatchNo(item.path("batchNo").asText(""));
                d.setLocationId(item.hasNonNull("locationId") ? item.path("locationId").asLong() : null);
                d.setLocationCode(item.path("locationCode").asText(""));
                d.setStatus(0); // 待扫描
                details.add(d);
                total = total.add(qty);
            }
        }
        if (details.isEmpty()) {
            log.warn("销售出库单[id={}, no={}]下达无有效商品行，未创建发货任务", outboundId, outboundNo);
            return Result.fail("销售出库单[" + outboundNo + "]没有可下推的商品行，未创建发货任务");
        }
        task.setTotalItems(details.size());
        task.setTotalQuantity(total);
        // 复用统一建单入口（含来源校验、#20 数量守护、按出库单幂等）
        WmsShipTask created = shipService.createTaskFromSource(task, details);
        log.info("销售出库单下达已创建发货任务: outboundNo={}, shipTaskNo={}, items={}",
                outboundNo, created == null ? null : created.getTaskNo(), details.size());
        return Result.ok("发货任务已创建，任务单号: " + (created == null ? "" : created.getTaskNo()));
    }

    @PostMapping("/product-sync")
    @Operation(summary = "WMS 接收商品同步", description = "ERP 同步商品基础信息到 WMS")
    public Result<String> syncProduct(@RequestBody JsonNode payload) {
        log.info("WMS 收到 ERP 商品同步: productId={}, productName={}",
                payload.path("id").asLong(), payload.path("productName").asText(""));

        // 商品信息同步到WMS商品表（WMS使用ERP商品主数据，这里记录同步日志）
        // WMS不维护独立商品表，直接使用ERP商品数据
        // 此处仅确认接收，实际业务通过ERP直接查询
        return Result.ok("商品信息已接收，WMS将直接使用ERP商品数据");
    }

    @PostMapping("/check-command")
    @Operation(summary = "WMS 接收盘点指令", description = "ERP 下发盘点指令，WMS 创建盘点任务")
    public Result<String> receiveCheckCommand(@RequestBody JsonNode payload) {
        log.info("WMS 收到 ERP 盘点指令: {}", payload);

        Long warehouseId = payload.path("warehouseId").asLong();
        String warehouseName = payload.path("warehouseName").asText("");

        WmsCheckTask task = new WmsCheckTask();
        task.setTaskNo("CHK-" + System.currentTimeMillis());
        task.setWarehouseId(warehouseId);
        task.setWarehouseName(warehouseName);
        task.setStatus(0); // 待盘点
        task.setRemark("ERP盘点指令自动创建");

        checkService.saveTask(task);
        log.info("盘点任务已创建: taskNo={}", task.getTaskNo());
        return Result.ok("盘点任务已创建，任务单号: " + task.getTaskNo());
    }
}
