package cn.aiedge.tenant.controller;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.tenant.model.AiTokenOrder;
import cn.aiedge.tenant.model.AiTokenTransaction;
import cn.aiedge.tenant.service.AiTokenWalletService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaIgnore;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * AI Token 预付费：租户预存/查看，平台赠送/确认，AI 网关内部扣减。
 */
@Tag(name = "AI Token 钱包", description = "预存、扣减、余额预警、用完停止")
@RestController
@RequestMapping("/api/ai-token")
@RequiredArgsConstructor
public class AiTokenWalletController {

    private final AiTokenWalletService service;

    @Value("${ai.token.internal-key:}")
    private String internalKey;

    private Long tenantId() {
        Long id = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (id == null) {
            throw new BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return id;
    }

    @Operation(summary = "钱包概览：余额、单价、预警线、流水")
    @GetMapping
    @SaCheckPermission("set:tenant-plan:view")
    public Result<Map<String, Object>> overview() {
        return Result.ok(service.overview(tenantId()));
    }

    @Operation(summary = "预存 AI Token（金额单位：分）")
    @PostMapping("/recharge")
    @SaCheckPermission("set:tenant-plan:purchase")
    public Result<AiTokenOrder> recharge(@RequestBody Map<String, Object> body) {
        Long amountFen = body.get("amountFen") == null
                ? null : Long.valueOf(String.valueOf(body.get("amountFen")));
        return Result.ok(service.createRecharge(tenantId(), amountFen,
                str(body.get("payMode")), str(body.get("channel"))));
    }

    @Operation(summary = "当前租户的预存订单")
    @GetMapping("/orders")
    @SaCheckPermission("set:tenant-plan:view")
    public Result<List<AiTokenOrder>> orders() {
        return Result.ok(service.listOrders(tenantId()));
    }

    @Operation(summary = "当前租户的 Token 流水")
    @GetMapping("/transactions")
    @SaCheckPermission("set:tenant-plan:view")
    public Result<List<AiTokenTransaction>> transactions() {
        return Result.ok(service.listTransactions(tenantId()));
    }

    @Operation(summary = "平台：待确认预存订单")
    @GetMapping("/orders/pending")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<List<AiTokenOrder>> pending() {
        return Result.ok(service.listPendingOrders());
    }

    @Operation(summary = "平台：确认预存到账")
    @PostMapping("/orders/{id}/confirm")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> confirm(@PathVariable Long id) {
        service.confirmOrder(id, StpUtil.getLoginIdAsLong());
        return Result.ok("已到账", null);
    }

    @Operation(summary = "平台：拒绝预存订单")
    @PostMapping("/orders/{id}/reject")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<Void> reject(@PathVariable Long id,
                               @RequestParam(required = false) String remark) {
        service.rejectOrder(id, remark);
        return Result.ok("已拒绝", null);
    }

    @Operation(summary = "平台：预存订单退款")
    @PostMapping("/orders/{id}/refund")
    @SaCheckPermission("set:tenant-plan:refund")
    public Result<Void> refund(@PathVariable Long id,
                               @RequestParam(required = false) String reason) {
        service.refundOrder(id, reason);
        return Result.ok("退款处理完成", null);
    }

    @Operation(summary = "平台：赠送 AI Token")
    @PostMapping("/admin/grant")
    @SaCheckPermission("set:tenant-plan:confirm")
    public Result<AiTokenOrder> grant(@RequestBody Map<String, Object> body) {
        Long target = body.get("tenantId") == null
                ? null : Long.valueOf(String.valueOf(body.get("tenantId")));
        Long tokens = body.get("tokens") == null
                ? null : Long.valueOf(String.valueOf(body.get("tokens")));
        if (target == null) {
            throw new BusinessException(400, "tenantId 不能为空");
        }
        return Result.ok(service.grantTokens(target, tokens,
                StpUtil.getLoginIdAsLong(), str(body.get("remark"))));
    }

    // ==================== AI 网关内部接口 ====================

    @Operation(summary = "AI 网关：扣减 Token（幂等）")
    @PostMapping("/internal/consume")
    @SaIgnore
    public Result<Map<String, Object>> internalConsume(
            @RequestHeader(value = "X-AI-Token-Key", required = false) String key,
            @RequestBody Map<String, Object> body) {
        requireInternalKey(key);
        Long target = body.get("tenantId") == null
                ? null : Long.valueOf(String.valueOf(body.get("tenantId")));
        Long tokens = body.get("tokens") == null
                ? null : Long.valueOf(String.valueOf(body.get("tokens")));
        if (target == null) {
            throw new BusinessException(400, "tenantId 不能为空");
        }
        return Result.ok(service.deduct(target, tokens, str(body.get("requestId")),
                str(body.get("remark"))));
    }

    @Operation(summary = "AI 网关：查询余额")
    @GetMapping("/internal/balance")
    @SaIgnore
    public Result<Map<String, Object>> internalBalance(
            @RequestHeader(value = "X-AI-Token-Key", required = false) String key,
            @RequestParam Long tenantId) {
        requireInternalKey(key);
        return Result.ok(service.checkBalance(tenantId));
    }

    private void requireInternalKey(String key) {
        if (internalKey == null || internalKey.isBlank()) {
            throw new BusinessException(503, "AI Token 内部接口未配置密钥（ai.token.internal-key）");
        }
        if (key == null || !internalKey.equals(key)) {
            throw new BusinessException(403, "AI Token 内部接口密钥无效");
        }
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
