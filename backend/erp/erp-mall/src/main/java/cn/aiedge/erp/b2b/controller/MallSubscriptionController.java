package cn.aiedge.erp.b2b.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.b2b.model.MallPurchaseOrder;
import cn.aiedge.erp.b2b.model.MallSubscription;
import cn.aiedge.erp.b2b.service.MallSubscriptionService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 商城订阅：状态、免费续订、购买、平台确认/拒绝/退款。
 *
 * <p>路径 {@code /api/mall-subscription} 刻意不在商城许可拦截器的
 * {@code /api/erp/mall/**}、{@code /api/v1/mall/**} 范围内 —— 订阅到期后
 * 用户仍能进订阅页完成续订/购买。</p>
 */
@Tag(name = "商城订阅", description = "SKU 额度、免费续订、购买与确认")
@RestController
@RequestMapping("/api/mall-subscription")
@RequiredArgsConstructor
public class MallSubscriptionController {

    private final MallSubscriptionService subscriptionService;

    @Operation(summary = "当前租户商城订阅状态")
    @GetMapping
    @SaCheckPermission("trade:subscription:view")
    public Result<Map<String, Object>> status() {
        return Result.ok(subscriptionService.status(subscriptionService.currentTenantId()));
    }

    @Operation(summary = "免费续订（仅 ≤100 SKU、累计免费未满 3 年）")
    @PostMapping("/free-renew")
    @SaCheckPermission("trade:subscription:renew")
    public Result<MallSubscription> freeRenew() {
        return Result.ok(subscriptionService.freeRenew(subscriptionService.currentTenantId()));
    }

    /**
     * 购买/续费。请求体：{@code {"payMode":"OFFLINE|ONLINE","channel":"WECHAT"}}
     * 在线支付会同时创建 core-payment 的支付请求，payUrl 只在本次响应返回。
     */
    @Operation(summary = "购买/续费商城订阅")
    @PostMapping("/purchase")
    @SaCheckPermission("trade:subscription:purchase")
    public Result<MallPurchaseOrder> purchase(@RequestBody(required = false) Map<String, String> body) {
        String payMode = body == null ? null : body.get("payMode");
        String channel = body == null ? null : body.get("channel");
        return Result.ok(subscriptionService.createPurchase(
                subscriptionService.currentTenantId(), payMode, channel));
    }

    @Operation(summary = "当前租户的商城订阅订单")
    @GetMapping("/orders")
    @SaCheckPermission("trade:subscription:view")
    public Result<List<MallPurchaseOrder>> orders() {
        return Result.ok(subscriptionService.listOrders(subscriptionService.currentTenantId()));
    }

    @Operation(summary = "平台：待确认的商城订阅订单")
    @GetMapping("/orders/pending")
    @SaCheckPermission("trade:subscription:confirm")
    public Result<List<MallPurchaseOrder>> pendingOrders() {
        return Result.ok(subscriptionService.listPendingOrders());
    }

    @Operation(summary = "平台：确认订单（线下收款/在线支付人工核查）")
    @PostMapping("/orders/{id}/confirm")
    @SaCheckPermission("trade:subscription:confirm")
    public Result<Void> confirm(@PathVariable Long id) {
        subscriptionService.confirmOrder(id, StpUtil.getLoginIdAsLong());
        return Result.ok("确认成功", null);
    }

    @Operation(summary = "平台：拒绝订单")
    @PostMapping("/orders/{id}/reject")
    @SaCheckPermission("trade:subscription:confirm")
    public Result<Void> reject(@PathVariable Long id,
                               @RequestParam(required = false) String remark) {
        subscriptionService.rejectOrder(id, remark);
        return Result.ok("已拒绝", null);
    }

    @Operation(summary = "平台：订单退款（进入 core-payment 退款审批）")
    @PostMapping("/orders/{id}/refund")
    @SaCheckPermission("trade:subscription:refund")
    public Result<Void> refund(@PathVariable Long id,
                               @RequestParam(required = false) String reason) {
        subscriptionService.refundOrder(id, reason);
        return Result.ok("退款申请已提交", null);
    }
}
