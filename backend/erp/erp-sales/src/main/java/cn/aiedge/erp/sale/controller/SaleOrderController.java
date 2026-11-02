package cn.aiedge.erp.sale.controller;

import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.org.OrgAttributionResolver;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.sale.dto.SaleLogisticsRemarkDTO;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import cn.aiedge.erp.sale.dto.SaleOrderDetailDTO;
import cn.aiedge.erp.sale.dto.SaleOrderListDTO;
import cn.aiedge.erp.sale.dto.SaleOrderStatusDTO;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.service.ISaleOrderService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 销售订单控制器
 * 列表接口返回 SaleOrderListDTO (~20字段)
 * 详情接口返回 SaleOrderDetailDTO (含子表)
 */
@Tag(name = "销售订单管理")
@RestController
@RequestMapping("/api/erp/sale/order")
@RequiredArgsConstructor
public class SaleOrderController {

    private final ISaleOrderService saleOrderService;

    /** 单据组织归属解析（B7-2）：单据头优先，未选时回退用户默认组织。 */
    private final OrgAttributionResolver orgAttributionResolver;

    // ═══════════════════════════════════════════
    // 基础 CRUD
    // ═══════════════════════════════════════════

    @Operation(summary = "分页查询订单")
    @SaCheckPermission("sale:order:list")
    @GetMapping("/page")
    @SaCheckLogin
    public ApiResponse<Page<SaleOrderListDTO>> page(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long orgId,
            // 外部系统单号（AI 集成写入 <source>:<external_order_id>）：
            // 管理端需要按该字段核对「接口下单是否真的落库并可见」。
            @RequestParam(required = false) String thirdPartyOrderNo) {
        Page<SaleOrder> page = new Page<>(pageNum, pageSize);
        Page<SaleOrderListDTO> result = saleOrderService.pageOrders(page, tenantId, orderNo, customerId, status,
                startDate, endDate, orgId, thirdPartyOrderNo);
        return ApiResponse.ok(result);
    }

    @Operation(summary = "获取订单统计")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/stats")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> getStats(@RequestParam(required = false) Long tenantId) {
        return ApiResponse.ok(saleOrderService.getOrderStats(tenantId));
    }

    @Operation(summary = "生成下一订单号")
    @SaCheckPermission("sale:order:list")
    @GetMapping("/next-no")
    @SaCheckLogin
    public ApiResponse<String> nextNo() {
        return ApiResponse.ok(saleOrderService.generateOrderNo());
    }

    @Operation(summary = "获取订单详情")
    @SaCheckPermission("sale:order:detail")
    @GetMapping("/{id:\\d+}")
    @SaCheckLogin
    public ApiResponse<SaleOrderDetailDTO> getDetail(@PathVariable Long id) {
        return ApiResponse.ok(saleOrderService.getOrderDetail(id));
    }

    @Operation(summary = "报价（算价，不落单）")
    @PostMapping("/quote")
    @SaCheckPermission("sale:order:create")
    public ApiResponse<Map<String, Object>> quote(@RequestBody SaleOrderDTO dto) {
        return ApiResponse.ok(saleOrderService.quote(dto));
    }

    @Operation(summary = "创建订单")
    @PostMapping
    @SaCheckPermission("sale:order:create")
    @OperationLog(module = "销售订单管理", type = "CREATE", desc = "创建订单")
    public ApiResponse<Map<String, Object>> create(@RequestBody SaleOrderDTO dto) {
        // 组织维度（B7-2）：单据头**显式选的组织优先**，未选时才回退到用户默认组织；
        // 组织上下文（列表筛选）绝不参与 —— 见 OrgAttributionResolver。
        dto.setOrgId(orgAttributionResolver.resolveBillOrg(dto.getOrgId(), currentUserId()));
        // 外部单号幂等：重复提交返回已有单据（与人类/外部系统共用同一语义）
        SaleOrder existing = saleOrderService.getByThirdPartyOrderNo(dto.getThirdPartyOrderNo(), dto.getSource());
        if (existing != null) {
            return ApiResponse.ok("已存在，返回原单", buildCreateResult(existing, true));
        }
        try {
            Long id = saleOrderService.createOrder(dto);
            SaleOrder created = saleOrderService.getById(id);
            return ApiResponse.ok("创建成功", buildCreateResult(created, id, false));
        } catch (DuplicateKeyException e) {
            SaleOrder concurrent = saleOrderService.getByThirdPartyOrderNo(dto.getThirdPartyOrderNo(), dto.getSource());
            if (concurrent != null) {
                return ApiResponse.ok("已存在，返回原单", buildCreateResult(concurrent, true));
            }
            throw e;
        }
    }

    /** 创建/幂等响应：同时给出内部单号与业务单号，调用方不必再猜。 */
    private Map<String, Object> buildCreateResult(SaleOrder order, boolean idempotent) {
        return buildCreateResult(order, order == null ? null : order.getId(), idempotent);
    }

    private Map<String, Object> buildCreateResult(SaleOrder order, Long fallbackId, boolean idempotent) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        Long id = order != null ? order.getId() : fallbackId;
        result.put("erpOrderId", id);
        result.put("orderId", id);
        result.put("orderNo", order == null ? null : order.getOrderNo());
        result.put("thirdPartyOrderNo", order == null ? null : order.getThirdPartyOrderNo());
        Integer status = order == null ? null : order.getStatus();
        result.put("status", status);
        result.put("statusCode", cn.aiedge.erp.sale.support.SaleOrderStatuses.code(status));
        result.put("statusName", cn.aiedge.erp.sale.support.SaleOrderStatuses.name(status));
        result.put("total", order == null ? null : order.getBillAmount());
        result.put("createdAt", order == null ? null : order.getCreateTime());
        result.put("idempotent", idempotent);
        return result;
    }

    @Operation(summary = "按外部系统单号获取订单详情")
    @SaCheckPermission("sale:order:detail")
    @GetMapping("/by-third-party-no/{thirdPartyOrderNo}")
    @SaCheckLogin
    public ApiResponse<SaleOrderDetailDTO> getByThirdPartyOrderNo(
            @PathVariable String thirdPartyOrderNo,
            @RequestParam(required = false) String source) {
        SaleOrder order = saleOrderService.getByThirdPartyOrderNo(thirdPartyOrderNo, source);
        if (order == null) {
            throw BusinessException.notFound("未找到外部单号对应的订单: " + thirdPartyOrderNo);
        }
        return ApiResponse.ok(saleOrderService.getOrderDetail(order.getId()));
    }

    @Operation(summary = "查询订单状态")
    @SaCheckPermission("sale:order:detail")
    @GetMapping("/{id:\\d+}/status")
    @SaCheckLogin
    public ApiResponse<SaleOrderStatusDTO> getStatus(@PathVariable Long id) {
        SaleOrderStatusDTO status = saleOrderService.getOrderStatus(id);
        if (status == null) {
            throw BusinessException.notFound("订单不存在: " + id);
        }
        return ApiResponse.ok(status);
    }

    @Operation(summary = "增量查询订单状态变更",
            description = "返回 since 之后有更新的订单（含状态变更），按更新时间倒序；since 缺省回看 24 小时，最多 500 条/页")
    @SaCheckPermission("sale:order:list")
    @GetMapping("/changes")
    @SaCheckLogin
    public ApiResponse<List<SaleOrderStatusDTO>> changes(
            @RequestParam(required = false) String since,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "100") Integer pageSize) {
        return ApiResponse.ok(saleOrderService.listChangedSince(since, pageNum, pageSize));
    }

    /** 当前登录用户 id；无会话（极少见）时返回 null，不影响单据创建。 */
    private Long currentUserId() {
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception ignored) {
            return null;
        }
    }

    @Operation(summary = "更新订单")
    @PutMapping("/{id}")
    @SaCheckPermission("sale:order:update")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "更新订单")
    public ApiResponse<Void> update(@PathVariable Long id, @RequestBody SaleOrderDTO dto) {
        dto.setId(id);
        saleOrderService.updateOrder(dto);
        return ApiResponse.ok("更新成功", null);
    }

    @Operation(summary = "删除订单")
    @DeleteMapping("/{id}")
    @SaCheckPermission("sale:order:delete")
    @OperationLog(module = "销售订单管理", type = "DELETE", desc = "删除订单")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        saleOrderService.deleteOrder(id);
        return ApiResponse.ok("删除成功", null);
    }

    // ═══════════════════════════════════════════
    // 审批/状态流转
    // ═══════════════════════════════════════════

    @Operation(summary = "提交审批")
    @PostMapping("/{id}/submit")
    @SaCheckPermission("sale:order:submit")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "提交审批")
    public ApiResponse<Void> submit(@PathVariable Long id) {
        saleOrderService.submitForApproval(id);
        return ApiResponse.ok("提交成功", null);
    }

    @Operation(summary = "审批通过")
    @PostMapping("/{id}/approve")
    @SaCheckPermission("sale:order:approve")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "审批通过")
    public ApiResponse<Void> approve(@PathVariable Long id) {
        saleOrderService.approve(id, StpUtil.getLoginIdAsLong());
        return ApiResponse.ok("审批通过", null);
    }

    @Operation(summary = "审批拒绝")
    @PostMapping("/{id}/reject")
    @SaCheckPermission("sale:order:approve")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "审批拒绝")
    public ApiResponse<Void> reject(@PathVariable Long id, @RequestParam String reason) {
        saleOrderService.reject(id, StpUtil.getLoginIdAsLong(), reason);
        return ApiResponse.ok("已拒绝", null);
    }

    @Operation(summary = "取消订单")
    @PostMapping("/{id}/cancel")
    @SaCheckPermission("sale:order:cancel")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "取消订单")
    public ApiResponse<Void> cancel(@PathVariable Long id, @RequestParam(required = false) String reason) {
        saleOrderService.cancelOrder(id, reason);
        return ApiResponse.ok("已取消", null);
    }

    @Operation(summary = "确认出库")
    @PostMapping("/{id}/ship")
    @SaCheckPermission("sale:order:ship")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "确认出库")
    public ApiResponse<Void> ship(@PathVariable Long id, @RequestParam Long warehouseId) {
        saleOrderService.confirmShipment(id, warehouseId);
        return ApiResponse.ok("出库成功", null);
    }

    @Operation(summary = "记录收款")
    @PostMapping("/{id}/payment")
    @SaCheckPermission("sale:order:payment")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "记录收款")
    public ApiResponse<Void> payment(@PathVariable Long id, @RequestParam BigDecimal amount) {
        saleOrderService.recordPayment(id, amount);
        return ApiResponse.ok("收款成功", null);
    }

    @Operation(summary = "待审批订单列表")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/pending")
    @SaCheckLogin
    public ApiResponse<List<SaleOrderListDTO>> getPending(@RequestParam Long tenantId) {
        return ApiResponse.ok(saleOrderService.getPendingOrders(tenantId));
    }

    // ═══════════════════════════════════════════
    // 批量操作
    // ═══════════════════════════════════════════

    @Operation(summary = "批量删除")
    @DeleteMapping("/batch")
    @SaCheckPermission("sale:order:delete")
    @OperationLog(module = "销售订单管理", type = "DELETE", desc = "批量删除订单")
    public ApiResponse<Void> batchDelete(@RequestBody List<Long> ids) {
        for (Long id : ids) saleOrderService.deleteOrder(id);
        return ApiResponse.ok("批量删除成功", null);
    }

    @Operation(summary = "批量审批通过")
    @PostMapping("/batch-approve")
    @SaCheckPermission("sale:order:approve")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "批量审批")
    public ApiResponse<Void> batchApprove(@RequestBody List<Long> ids) {
        Long auditorId = StpUtil.getLoginIdAsLong();
        for (Long id : ids) saleOrderService.approve(id, auditorId);
        return ApiResponse.ok("批量审批成功", null);
    }

    // ═══════════════════════════════════════════
    // 导出
    // ═══════════════════════════════════════════

    @Operation(summary = "导出销售订单")
    @GetMapping("/export")
    @SaCheckPermission("sale:order:list")
    @OperationLog(module = "销售订单管理", type = "EXPORT", desc = "导出销售订单")
    public ApiResponse<List<SaleOrderListDTO>> export(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Integer status) {
        return ApiResponse.ok(saleOrderService.exportList(keyword, customerId, status));
    }

    @Operation(summary = "批量导入销售订单")
    @PostMapping("/import")
    @SaCheckPermission("sale:order:create")
    @OperationLog(module = "销售订单管理", type = "IMPORT", desc = "批量导入销售订单")
    public ApiResponse<String> batchImport(@RequestParam("file") MultipartFile file) {
        try {
            // 委托给 service 处理导入逻辑
            saleOrderService.batchImport(file);
            return ApiResponse.ok("导入成功");
        } catch (Exception e) {
            return ApiResponse.fail("导入失败: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════
    // 订单处理中心 - 多tab API
    // ═══════════════════════════════════════════

    @Operation(summary = "订单处理中心统计卡片")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/stats")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> orderCenterStats(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer status) {
        Map<String, Object> filters = buildFilters(startDate, endDate, status, null, null, null);
        return ApiResponse.ok(saleOrderService.orderCenterStats(tenantId, filters));
    }

    @Operation(summary = "订单处理中心-按单据分页查询")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/page-by-doc")
    @SaCheckLogin
    public ApiResponse<Page<SaleOrderListDTO>> orderCenterPageByDoc(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String orderDate,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String remark,
            @RequestParam(required = false) String deliveryRoute,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Long salesmanId,
            @RequestParam(required = false) String salesmanName,
            @RequestParam(required = false) String supplementType,
            @RequestParam(required = false) String generationMethod,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String settlementMethod,
            @RequestParam(required = false) String warehouseName,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) String promoterName,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String productName,
            @RequestParam(required = false) String orderRemark,
            @RequestParam(required = false) String productBrand,
            @RequestParam(required = false) String industryCategory,
            @RequestParam(required = false) String creatorName,
            @RequestParam(required = false) String auditorName,
            @RequestParam(required = false) String submitterName,
            @RequestParam(required = false) String receiverName,
            @RequestParam(required = false) String receiverPhone,
            @RequestParam(required = false) String logisticsCompany,
            @RequestParam(required = false) String waybillNo,
            @RequestParam(required = false) Integer saleType,
            @RequestParam(required = false) String deliveryMethod,
            @RequestParam(required = false) String driverName,
            @RequestParam(required = false) String deliveryVehicle,
            @RequestParam(required = false) String buyerRemark,
            @RequestParam(required = false) String summary,
            @RequestParam(required = false) String shipDateStart,
            @RequestParam(required = false) String shipDateEnd,
            @RequestParam(required = false) BigDecimal billAmountMin,
            @RequestParam(required = false) BigDecimal billAmountMax,
            @RequestParam(required = false) String extText1,
            @RequestParam(required = false) String extText2,
            @RequestParam(required = false) String extText3,
            @RequestParam(required = false) String extText4,
            @RequestParam(required = false) String extText5,
            @RequestParam(required = false) String footerExtText1,
            @RequestParam(required = false) String footerExtText2,
            @RequestParam(required = false) String itemProperty,
            @RequestParam(required = false) String detailRemark,
            @RequestParam(required = false) String thirdPartyOrderNo,
            @RequestParam(required = false) String submitTimeStart,
            @RequestParam(required = false) String submitTimeEnd,
            @RequestParam(required = false) String auditTimeStart,
            @RequestParam(required = false) String auditTimeEnd,
            @RequestParam(required = false) Integer printCount,
            @RequestParam(required = false) String isGift,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Long orgId) {
        Page<SaleOrder> page = new Page<>(pageNum, pageSize);
        Map<String, Object> filters = buildFilters(startDate, endDate, status, orderNo, customerId, salesmanId);
        if (orderDate != null) filters.put("orderDate", orderDate);
        if (remark != null) filters.put("remark", remark);
        if (supplementType != null) filters.put("supplementType", supplementType);
        if (generationMethod != null) filters.put("generationMethod", generationMethod);
        if (settlementMethod != null) filters.put("settlementMethod", settlementMethod);
        if (deliveryRoute != null) filters.put("deliveryRoute", deliveryRoute);
        if (customerName != null) filters.put("customerName", customerName);
        if (salesmanName != null) filters.put("salesmanName", salesmanName);
        if (warehouseName != null) filters.put("warehouseName", warehouseName);
        if (deptName != null) filters.put("deptName", deptName);
        if (promoterName != null) filters.put("promoterName", promoterName);
        if (region != null) filters.put("region", region);
        if (productName != null) filters.put("productName", productName);
        if (orderRemark != null) filters.put("orderRemark", orderRemark);
        if (productBrand != null) filters.put("productBrand", productBrand);
        if (industryCategory != null) filters.put("industryCategory", industryCategory);
        if (creatorName != null) filters.put("creatorName", creatorName);
        if (auditorName != null) filters.put("auditorName", auditorName);
        if (submitterName != null) filters.put("submitterName", submitterName);
        if (receiverName != null) filters.put("receiverName", receiverName);
        if (receiverPhone != null) filters.put("receiverPhone", receiverPhone);
        if (logisticsCompany != null) filters.put("logisticsCompany", logisticsCompany);
        if (waybillNo != null) filters.put("waybillNo", waybillNo);
        if (saleType != null) filters.put("saleType", saleType);
        if (deliveryMethod != null) filters.put("deliveryMethod", deliveryMethod);
        if (driverName != null) filters.put("driverName", driverName);
        if (deliveryVehicle != null) filters.put("deliveryVehicle", deliveryVehicle);
        if (buyerRemark != null) filters.put("buyerRemark", buyerRemark);
        if (summary != null) filters.put("summary", summary);
        if (shipDateStart != null) filters.put("shipDateStart", shipDateStart);
        if (shipDateEnd != null) filters.put("shipDateEnd", shipDateEnd);
        if (billAmountMin != null) filters.put("billAmountMin", billAmountMin);
        if (billAmountMax != null) filters.put("billAmountMax", billAmountMax);
        if (extText1 != null) filters.put("extText1", extText1);
        if (extText2 != null) filters.put("extText2", extText2);
        if (extText3 != null) filters.put("extText3", extText3);
        if (extText4 != null) filters.put("extText4", extText4);
        if (extText5 != null) filters.put("extText5", extText5);
        if (footerExtText1 != null) filters.put("footerExtText1", footerExtText1);
        if (footerExtText2 != null) filters.put("footerExtText2", footerExtText2);
        if (itemProperty != null) filters.put("itemProperty", itemProperty);
        if (detailRemark != null) filters.put("detailRemark", detailRemark);
        if (thirdPartyOrderNo != null) filters.put("thirdPartyOrderNo", thirdPartyOrderNo);
        if (submitTimeStart != null) filters.put("submitTimeStart", submitTimeStart);
        if (submitTimeEnd != null) filters.put("submitTimeEnd", submitTimeEnd);
        if (auditTimeStart != null) filters.put("auditTimeStart", auditTimeStart);
        if (auditTimeEnd != null) filters.put("auditTimeEnd", auditTimeEnd);
        if (printCount != null) filters.put("printCount", printCount);
        if (isGift != null) filters.put("isGift", isGift);
        if (source != null) filters.put("orderSource", source);
        // 组织维度（B7-2，页内筛选）：非空时由 Service 在本次查询期间设置组织上下文，
        // 经 OrgLineInnerInterceptor 注入 org_id；为空则完全不注入（旧行为）。
        if (orgId != null) filters.put("orgId", orgId);
        return ApiResponse.ok(saleOrderService.orderCenterPageByDoc(page, tenantId, filters));
    }

    @Operation(summary = "订单处理中心-按时间分组统计")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/group-by-date")
    @SaCheckLogin
    public ApiResponse<List<Map<String, Object>>> orderCenterGroupByDate(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Long salesmanId,
            @RequestParam(required = false) String salesmanName,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String warehouseName,
            @RequestParam(required = false) Long deptId,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) String promoterName,
            @RequestParam(required = false) String region) {
        Map<String, Object> filters = buildFilters(startDate, endDate, null, null, customerId, salesmanId);
        if (warehouseId != null) filters.put("warehouseId", warehouseId);
        if (deptId != null) filters.put("deptId", deptId);
        if (customerName != null) filters.put("customerName", customerName);
        if (salesmanName != null) filters.put("salesmanName", salesmanName);
        if (warehouseName != null) filters.put("warehouseName", warehouseName);
        if (deptName != null) filters.put("deptName", deptName);
        if (promoterName != null) filters.put("promoterName", promoterName);
        if (region != null) filters.put("region", region);
        return ApiResponse.ok(saleOrderService.orderCenterGroupByDate(tenantId, filters));
    }

    @Operation(summary = "订单处理中心-按线路分组统计")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/group-by-route")
    @SaCheckLogin
    public ApiResponse<List<Map<String, Object>>> orderCenterGroupByRoute(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long salesmanId) {
        Map<String, Object> filters = buildFilters(startDate, endDate, null, null, customerId, salesmanId);
        return ApiResponse.ok(saleOrderService.orderCenterGroupByRoute(tenantId, filters));
    }

    @Operation(summary = "订单处理中心-按客户分组统计")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/group-by-customer")
    @SaCheckLogin
    public ApiResponse<List<Map<String, Object>>> orderCenterGroupByCustomer(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long salesmanId) {
        Page<?> page = new Page<>(1, 1000);
        Map<String, Object> filters = buildFilters(startDate, endDate, null, null, customerId, salesmanId);
        return ApiResponse.ok(saleOrderService.orderCenterGroupByCustomer(page, tenantId, filters));
    }

    @Operation(summary = "订单处理中心-订单履约分页查询")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/fulfillment-page")
    @SaCheckLogin
    public ApiResponse<Page<SaleOrderListDTO>> orderCenterFulfillmentPage(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long salesmanId,
            @RequestParam(required = false) Integer status) {
        Page<SaleOrder> page = new Page<>(pageNum, pageSize);
        Map<String, Object> filters = buildFilters(startDate, endDate, status, orderNo, customerId, salesmanId);
        return ApiResponse.ok(saleOrderService.orderCenterFulfillmentPage(page, tenantId, filters));
    }

    @Operation(summary = "订单处理中心-订单履约统计概览")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/fulfillment-overview")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> orderCenterFulfillmentOverview(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        Map<String, Object> filters = buildFilters(startDate, endDate, null, null, null, null);
        return ApiResponse.ok(saleOrderService.orderCenterFulfillmentOverview(tenantId, filters));
    }

    @Operation(summary = "待审核列表")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/pending-review")
    @SaCheckLogin
    public ApiResponse<Page<SaleOrderListDTO>> pendingReviewPage(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String salesmanName,
            @RequestParam(required = false) Long salesmanId,
            @RequestParam(required = false) String warehouseName,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) String orderDate,
            @RequestParam(required = false) String remark,
            @RequestParam(required = false) String supplementType,
            @RequestParam(required = false) String productBrand,
            @RequestParam(required = false) String industryCategory,
            @RequestParam(required = false) String deliveryRoute,
            @RequestParam(required = false) String generationMethod,
            @RequestParam(required = false) String creatorName,
            @RequestParam(required = false) String auditorName,
            @RequestParam(required = false) String submitterName,
            @RequestParam(required = false) String settlementMethod,
            @RequestParam(required = false) String receiverName,
            @RequestParam(required = false) String receiverPhone,
            @RequestParam(required = false) String orderRemark,
            @RequestParam(required = false) String productName,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) Integer saleType,
            @RequestParam(required = false) String deliveryMethod,
            @RequestParam(required = false) String driverName,
            @RequestParam(required = false) String deliveryVehicle,
            @RequestParam(required = false) String logisticsCompany,
            @RequestParam(required = false) String waybillNo,
            @RequestParam(required = false) String buyerRemark,
            @RequestParam(required = false) String summary,
            @RequestParam(required = false) String shipDateStart,
            @RequestParam(required = false) String shipDateEnd,
            @RequestParam(required = false) String extText4,
            @RequestParam(required = false) String extText5,
            @RequestParam(required = false) String itemProperty,
            @RequestParam(required = false) String detailRemark,
            @RequestParam(required = false) String thirdPartyOrderNo,
            @RequestParam(required = false) String submitTimeStart,
            @RequestParam(required = false) String submitTimeEnd,
            @RequestParam(required = false) String auditTimeStart,
            @RequestParam(required = false) String auditTimeEnd,
            @RequestParam(required = false) Integer printCount,
            @RequestParam(required = false) String source) {
        Page<SaleOrder> page = new Page<>(pageNum, pageSize);
        Map<String, Object> filters = buildFilters(startDate, endDate, null, orderNo, customerId, salesmanId);
        if (customerName != null) filters.put("customerName", customerName);
        if (salesmanName != null) filters.put("salesmanName", salesmanName);
        if (warehouseName != null) filters.put("warehouseName", warehouseName);
        if (deptName != null) filters.put("deptName", deptName);
        if (orderDate != null) filters.put("orderDate", orderDate);
        if (remark != null) filters.put("remark", remark);
        if (supplementType != null) filters.put("supplementType", supplementType);
        if (productBrand != null) filters.put("productBrand", productBrand);
        if (industryCategory != null) filters.put("industryCategory", industryCategory);
        if (deliveryRoute != null) filters.put("deliveryRoute", deliveryRoute);
        if (generationMethod != null) filters.put("generationMethod", generationMethod);
        if (creatorName != null) filters.put("creatorName", creatorName);
        if (auditorName != null) filters.put("auditorName", auditorName);
        if (submitterName != null) filters.put("submitterName", submitterName);
        if (settlementMethod != null) filters.put("settlementMethod", settlementMethod);
        if (receiverName != null) filters.put("receiverName", receiverName);
        if (receiverPhone != null) filters.put("receiverPhone", receiverPhone);
        if (orderRemark != null) filters.put("orderRemark", orderRemark);
        if (productName != null) filters.put("productName", productName);
        if (region != null) filters.put("region", region);
        if (saleType != null) filters.put("saleType", saleType);
        if (deliveryMethod != null) filters.put("deliveryMethod", deliveryMethod);
        if (driverName != null) filters.put("driverName", driverName);
        if (deliveryVehicle != null) filters.put("deliveryVehicle", deliveryVehicle);
        if (logisticsCompany != null) filters.put("logisticsCompany", logisticsCompany);
        if (waybillNo != null) filters.put("waybillNo", waybillNo);
        if (buyerRemark != null) filters.put("buyerRemark", buyerRemark);
        if (summary != null) filters.put("summary", summary);
        if (shipDateStart != null) filters.put("shipDateStart", shipDateStart);
        if (shipDateEnd != null) filters.put("shipDateEnd", shipDateEnd);
        if (extText4 != null) filters.put("extText4", extText4);
        if (extText5 != null) filters.put("extText5", extText5);
        if (itemProperty != null) filters.put("itemProperty", itemProperty);
        if (detailRemark != null) filters.put("detailRemark", detailRemark);
        if (thirdPartyOrderNo != null) filters.put("thirdPartyOrderNo", thirdPartyOrderNo);
        if (submitTimeStart != null) filters.put("submitTimeStart", submitTimeStart);
        if (submitTimeEnd != null) filters.put("submitTimeEnd", submitTimeEnd);
        if (auditTimeStart != null) filters.put("auditTimeStart", auditTimeStart);
        if (auditTimeEnd != null) filters.put("auditTimeEnd", auditTimeEnd);
        if (printCount != null) filters.put("printCount", printCount);
        if (source != null) filters.put("orderSource", source);
        return ApiResponse.ok(saleOrderService.pendingReviewPage(page, tenantId, filters));
    }

    @Operation(summary = "拣货/发货列表")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/picking-shipping")
    @SaCheckLogin
    public ApiResponse<Page<SaleOrderListDTO>> pickingShippingPage(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String salesmanName,
            @RequestParam(required = false) Long salesmanId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String orderDate,
            @RequestParam(required = false) String warehouseName,
            @RequestParam(required = false) String deliveryMethod,
            @RequestParam(required = false) String logisticsCompany,
            @RequestParam(required = false) String driverName,
            @RequestParam(required = false) BigDecimal extNum1,
            @RequestParam(required = false) BigDecimal extNum2,
            @RequestParam(required = false) String extText1,
            @RequestParam(required = false) String extText2,
            @RequestParam(required = false) String extText3,
            @RequestParam(required = false) Integer printCount,
            @RequestParam(required = false) String submitTimeStart,
            @RequestParam(required = false) String submitTimeEnd,
            @RequestParam(required = false) String salespersonName,
            @RequestParam(required = false) String region) {
        Page<SaleOrder> page = new Page<>(pageNum, pageSize);
        Map<String, Object> filters = buildFilters(startDate, endDate, null, orderNo, customerId, salesmanId);
        if (customerName != null) filters.put("customerName", customerName);
        if (salesmanName != null) filters.put("salesmanName", salesmanName);
        if (warehouseId != null) filters.put("warehouseId", warehouseId);
        if (orderDate != null) filters.put("orderDate", orderDate);
        if (warehouseName != null) filters.put("warehouseName", warehouseName);
        if (deliveryMethod != null) filters.put("deliveryMethod", deliveryMethod);
        if (logisticsCompany != null) filters.put("logisticsCompany", logisticsCompany);
        if (driverName != null) filters.put("driverName", driverName);
        if (extNum1 != null) filters.put("extNum1", extNum1);
        if (extNum2 != null) filters.put("extNum2", extNum2);
        if (extText1 != null) filters.put("extText1", extText1);
        if (extText2 != null) filters.put("extText2", extText2);
        if (extText3 != null) filters.put("extText3", extText3);
        if (printCount != null) filters.put("printCount", printCount);
        if (submitTimeStart != null) filters.put("submitTimeStart", submitTimeStart);
        if (submitTimeEnd != null) filters.put("submitTimeEnd", submitTimeEnd);
        if (salespersonName != null) filters.put("salesmanName", salespersonName);
        if (region != null) filters.put("region", region);
        return ApiResponse.ok(saleOrderService.pickingShippingPage(page, tenantId, filters));
    }

    @Operation(summary = "拣货/发货列表合计（销售金额 / 商品数量）")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/center/picking-shipping-summary")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> pickingShippingSummary(
            @RequestParam Long tenantId,
            @RequestParam Map<String, String> params) {
        return ApiResponse.ok(saleOrderService.pickingShippingSummary(tenantId, pickingFiltersFromMap(params)));
    }

    @Operation(summary = "拣货完成")
    @SaCheckPermission("sale:order:update")
    @PostMapping("/{id}/pick-complete")
    @SaCheckLogin
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "拣货完成")
    public ApiResponse<Void> pickComplete(@PathVariable Long id) {
        saleOrderService.completePicking(id);
        return ApiResponse.ok("拣货完成", null);
    }

    @Operation(summary = "批量拣货完成")
    @SaCheckPermission("sale:order:update")
    @PostMapping("/batch-pick-complete")
    @SaCheckLogin
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "批量拣货完成")
    public ApiResponse<Integer> batchPickComplete(@RequestBody List<Long> ids) {
        return ApiResponse.ok(saleOrderService.batchCompletePicking(ids));
    }

    // ═══ 辅助方法 ═══

    /**
     * 由查询串构建「拣货/发货」查询条件（与 pickingShippingPage 同口径，供合计接口复用）
     */
    private Map<String, Object> pickingFiltersFromMap(Map<String, String> q) {
        Map<String, Object> filters = new HashMap<>();
        String[] strKeys = {"startDate", "endDate", "orderNo", "customerName", "salesmanName", "orderDate",
                "warehouseName", "deliveryMethod", "logisticsCompany", "driverName", "extText1", "extText2",
                "extText3", "submitTimeStart", "submitTimeEnd", "region"};
        for (String k : strKeys) {
            String v = q.get(k);
            if (v != null && !v.trim().isEmpty()) filters.put(k, v.trim());
        }
        String[] longKeys = {"customerId", "salesmanId", "warehouseId"};
        for (String k : longKeys) {
            String v = q.get(k);
            if (v != null && !v.trim().isEmpty()) {
                try { filters.put(k, Long.valueOf(v.trim())); } catch (NumberFormatException ignored) {}
            }
        }
        String[] decKeys = {"extNum1", "extNum2"};
        for (String k : decKeys) {
            String v = q.get(k);
            if (v != null && !v.trim().isEmpty()) {
                try { filters.put(k, new BigDecimal(v.trim())); } catch (NumberFormatException ignored) {}
            }
        }
        String pc = q.get("printCount");
        if (pc != null && !pc.trim().isEmpty()) {
            try { filters.put("printCount", Integer.valueOf(pc.trim())); } catch (NumberFormatException ignored) {}
        }
        return filters;
    }

    private Map<String, Object> buildFilters(String startDate, String endDate, Integer status,
                                              String orderNo, Long customerId, Long salesmanId) {
        Map<String, Object> filters = new HashMap<>();
        if (startDate != null) filters.put("startDate", startDate);
        if (endDate != null) filters.put("endDate", endDate);
        if (status != null) filters.put("status", status);
        if (orderNo != null) filters.put("orderNo", orderNo);
        if (customerId != null) filters.put("customerId", customerId);
        if (salesmanId != null) filters.put("salesmanId", salesmanId);
        return filters;
    }

    // ═══ 打印 ═══

    @Operation(summary = "批量增加打印次数")
    @PostMapping("/batch-print")
    @SaCheckPermission("sale:order:print")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "批量打印")
    public ApiResponse<Void> batchPrint(@RequestBody List<Long> ids) {
        saleOrderService.incrementPrintCount(ids);
        return ApiResponse.ok("打印成功", null);
    }

    // ═══ 商品汇总 ═══

    @Operation(summary = "商品汇总查询")
    @SaCheckPermission("sale:order:view")
    @GetMapping("/product-summary")
    @SaCheckLogin
    public ApiResponse<List<Map<String, Object>>> productSummary(
            @RequestParam Long tenantId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Long salesmanId) {
        Map<String, Object> filters = buildFilters(startDate, endDate, null, null, customerId, salesmanId);
        if (customerName != null) filters.put("customerName", customerName);
        return ApiResponse.ok(saleOrderService.productSummary(tenantId, filters));
    }

    // ═══ 物流备注批量更新 ═══

    @Operation(summary = "物流/备注批量更新（对齐 ql361 OrderRemarks 弹窗全字段；空值不修改）")
    @PostMapping("/batch-logistics-remark")
    @SaCheckPermission("sale:order:update")
    @OperationLog(module = "销售订单管理", type = "UPDATE", desc = "物流/备注批量更新")
    public ApiResponse<Integer> batchLogisticsRemark(@RequestBody SaleLogisticsRemarkDTO request) {
        int updated = saleOrderService.batchUpdateLogistics(request);
        return ApiResponse.ok("更新成功", updated);
    }

    // ═══ 信用额度 ═══

    @Operation(summary = "获取客户信用信息")
    @SaCheckPermission("sale:order:detail")
    @GetMapping("/customer-credit/{customerId}")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> getCustomerCredit(@PathVariable Long customerId) {
        return ApiResponse.ok(saleOrderService.getCustomerCreditInfo(customerId));
    }

    @Operation(summary = "获取客户预收款/订金余额")
    @SaCheckPermission("sale:order:detail")
    @GetMapping("/customer-deposits/{customerId}")
    @SaCheckLogin
    public ApiResponse<List<Map<String, Object>>> getCustomerDeposits(@PathVariable Long customerId) {
        return ApiResponse.ok(saleOrderService.getCustomerDepositBalance(customerId));
    }

    // 「物流/备注」请求体已提取为 cn.aiedge.erp.sale.dto.SaleLogisticsRemarkDTO（对齐 ql361 OrderRemarks 弹窗字段）
}
