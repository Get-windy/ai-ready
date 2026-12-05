package cn.aiedge.tenant.controller;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.tenant.model.ProfessionalService;
import cn.aiedge.tenant.model.TenantServiceOrder;
import cn.aiedge.tenant.service.ProfessionalServiceService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 专业服务：租户查看目录/购买，平台维护目录、授予与确认。
 * 权限复用租户套餐权限，避免再新增一套权限种子。
 */
@Tag(name = "专业服务", description = "上门实施/年度顾问：目录、购买、平台授予")
@RestController
@RequestMapping("/api/professional-service")
@RequiredArgsConstructor
public class ProfessionalServiceController {

    private final ProfessionalServiceService service;

    private Long tenantId() {
        Long id = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (id == null) {
            throw new BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return id;
    }

    @Operation(summary = "专业服务目录")
    @GetMapping("/catalog")
    @SaCheckPermission("set:tenant-plan:view")
    public Result<List<ProfessionalService>> catalog() {
        return Result.ok(service.catalog());
    }

    @Operation(summary = "购买专业服务")
    @PostMapping("/orders")
    @SaCheckPermission("set:tenant-plan:purchase")
    public Result<TenantServiceOrder> purchase(@RequestBody Map<String, Object> body) {
        Long serviceId = parseLong(body.get("serviceId"), "serviceId");
        return Result.ok(service.purchase(
                tenantId(), serviceId,
                str(body.get("payMode")), str(body.get("channel")),
                str(body.get("contactName")), str(body.get("contactPhone")),
                parseDate(body.get("scheduledDate")), str(body.get("remark"))));
    }

    @Operation(summary = "当前租户的专业服务订单")
    @GetMapping("/orders")
    @SaCheckPermission("set:tenant-plan:view")
    public Result<List<TenantServiceOrder>> orders() {
        return Result.ok(service.listOrders(tenantId()));
    }

    @Operation(summary = "平台：待确认专业服务订单")
    @GetMapping("/orders/pending")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<List<TenantServiceOrder>> pending() {
        return Result.ok(service.listPendingOrders());
    }

    @Operation(summary = "平台：确认专业服务订单")
    @PostMapping("/orders/{id}/confirm")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> confirm(@PathVariable Long id) {
        service.confirm(id, StpUtil.getLoginIdAsLong());
        return Result.ok("确认成功", null);
    }

    @Operation(summary = "平台：拒绝专业服务订单")
    @PostMapping("/orders/{id}/reject")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> reject(@PathVariable Long id,
                               @RequestParam(required = false) String remark) {
        service.reject(id, remark);
        return Result.ok("已拒绝", null);
    }

    @Operation(summary = "平台：专业服务订单退款")
    @PostMapping("/orders/{id}/refund")
    @SaCheckPermission("set:tenant-plan:refund")
    public Result<Void> refund(@PathVariable Long id,
                               @RequestParam(required = false) String reason) {
        service.refund(id, reason);
        return Result.ok("退款处理完成", null);
    }

    @Operation(summary = "平台：手动授予专业服务（免费）")
    @PostMapping("/admin/grant")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<TenantServiceOrder> grant(@RequestBody Map<String, Object> body) {
        Long target = parseLong(body.get("tenantId"), "tenantId");
        Long serviceId = parseLong(body.get("serviceId"), "serviceId");
        return Result.ok(service.grant(
                target, serviceId, str(body.get("contactName")), str(body.get("contactPhone")),
                parseDate(body.get("scheduledDate")), str(body.get("remark")),
                StpUtil.getLoginIdAsLong()));
    }

    @Operation(summary = "平台：专业服务目录（含下架）")
    @GetMapping("/admin/catalog")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<List<ProfessionalService>> adminCatalog() {
        return Result.ok(service.adminCatalog());
    }

    @Operation(summary = "平台：新增/修改专业服务")
    @PostMapping("/admin/catalog")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<ProfessionalService> saveCatalog(@RequestBody ProfessionalService body) {
        return Result.ok(service.saveCatalog(body));
    }

    @Operation(summary = "平台：下架专业服务")
    @DeleteMapping("/admin/catalog/{id}")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> deleteCatalog(@PathVariable Long id) {
        service.deleteCatalog(id);
        return Result.ok("已下架", null);
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private Long parseLong(Object value, String field) {
        if (value == null || String.valueOf(value).isBlank()) {
            throw new BusinessException(400, field + " 不能为空");
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new BusinessException(400, field + " 必须是数字");
        }
    }

    private LocalDate parseDate(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(String.valueOf(value));
        } catch (Exception e) {
            throw new BusinessException(400, "scheduledDate 格式应为 yyyy-MM-dd");
        }
    }
}
