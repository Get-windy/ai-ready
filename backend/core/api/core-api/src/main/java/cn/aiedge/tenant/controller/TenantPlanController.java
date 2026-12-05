package cn.aiedge.tenant.controller;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.vo.Result;
import cn.aiedge.tenant.model.TenantPlanOrder;
import cn.aiedge.tenant.service.TenantPlanService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 租户档位购买/换挡（基础版 / 专业版 / 企业版）。
 *
 * <p>租户侧：查看当前档位、用量、剩余时间、各档位介绍与购买；
 * 平台侧：确认/拒绝/退款。</p>
 */
@Tag(name = "租户套餐", description = "档位查看、购买/换挡、平台确认")
@RestController
@RequestMapping("/api/tenant-plan")
@RequiredArgsConstructor
public class TenantPlanController {

    private final TenantPlanService tenantPlanService;

    private Long tenantId() {
        Long id = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (id == null) {
            throw new cn.aiedge.common.exception.BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return id;
    }

    @Operation(summary = "当前租户档位、用量、剩余时间与套餐目录")
    @GetMapping
    @SaCheckPermission("set:tenant-plan:view")
    public Result<Map<String, Object>> overview() {
        return Result.ok(tenantPlanService.overview(tenantId()));
    }

    @Operation(summary = "购买/换挡")
    @PostMapping("/purchase")
    @SaCheckPermission("set:tenant-plan:purchase")
    public Result<TenantPlanOrder> purchase(@RequestBody Map<String, String> body) {
        int extraUsers = 0;
        String rawExtra = body.get("extraUsers");
        if (rawExtra != null && !rawExtra.isBlank()) {
            try {
                extraUsers = Math.max(0, Integer.parseInt(rawExtra.trim()));
            } catch (NumberFormatException e) {
                throw new cn.aiedge.common.exception.BusinessException(400, "额外操作员数必须是整数");
            }
        }
        return Result.ok(tenantPlanService.createPurchase(
                tenantId(),
                body.get("packageCode"),
                body.get("payMode"),
                body.get("channel"),
                extraUsers));
    }

    @Operation(summary = "年中追加操作员席位（按剩余时间折算）")
    @PostMapping("/seats")
    @SaCheckPermission("set:tenant-plan:purchase")
    public Result<TenantPlanOrder> purchaseSeats(@RequestBody Map<String, String> body) {
        int extraUsers;
        try {
            extraUsers = Integer.parseInt(body.getOrDefault("extraUsers", "0").trim());
        } catch (NumberFormatException e) {
            throw new cn.aiedge.common.exception.BusinessException(400, "操作员数量必须是整数");
        }
        return Result.ok(tenantPlanService.createSeatPurchase(
                tenantId(),
                extraUsers,
                body.get("payMode"),
                body.get("channel")));
    }

    @Operation(summary = "当前租户的套餐订单")
    @GetMapping("/orders")
    @SaCheckPermission("set:tenant-plan:view")
    public Result<List<TenantPlanOrder>> orders() {
        return Result.ok(tenantPlanService.listOrders(tenantId()));
    }

    @Operation(summary = "平台：待确认套餐订单")
    @GetMapping("/orders/pending")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<List<TenantPlanOrder>> pending() {
        return Result.ok(tenantPlanService.listPendingOrders());
    }

    @Operation(summary = "平台：手动授予档位（不经过支付）")
    @PostMapping("/grant")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<TenantPlanOrder> grant(@RequestBody Map<String, Object> body) {
        Long targetTenantId = body.get("tenantId") == null
                ? null : Long.valueOf(String.valueOf(body.get("tenantId")));
        if (targetTenantId == null) {
            throw new cn.aiedge.common.exception.BusinessException(400, "tenantId 不能为空");
        }
        Integer months = body.get("months") == null
                ? null : Integer.valueOf(String.valueOf(body.get("months")));
        Integer extraUsers = body.get("extraUsers") == null
                ? null : Integer.valueOf(String.valueOf(body.get("extraUsers")));
        return Result.ok(tenantPlanService.grantPlan(
                targetTenantId,
                String.valueOf(body.get("packageCode")),
                months,
                extraUsers,
                StpUtil.getLoginIdAsLong(),
                body.get("remark") == null ? null : String.valueOf(body.get("remark"))));
    }

    @Operation(summary = "平台：确认订单并切换档位")
    @PostMapping("/orders/{id}/confirm")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> confirm(@PathVariable Long id) {
        tenantPlanService.confirmOrder(id, StpUtil.getLoginIdAsLong());
        return Result.ok("确认成功", null);
    }

    @Operation(summary = "平台：拒绝订单")
    @PostMapping("/orders/{id}/reject")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> reject(@PathVariable Long id,
                               @RequestParam(required = false) String remark) {
        tenantPlanService.rejectOrder(id, remark);
        return Result.ok("已拒绝", null);
    }

    @Operation(summary = "平台：订单退款")
    @PostMapping("/orders/{id}/refund")
    @SaCheckPermission("set:tenant-plan:refund")
    public Result<Void> refund(@PathVariable Long id,
                               @RequestParam(required = false) String reason) {
        tenantPlanService.refundOrder(id, reason);
        return Result.ok("退款申请已提交", null);
    }
}
