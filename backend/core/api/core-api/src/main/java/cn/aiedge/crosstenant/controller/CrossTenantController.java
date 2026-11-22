package cn.aiedge.crosstenant.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.crosstenant.service.CrossTenantService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 跨租户只读数据。
 *
 * <p>所有接口都要求：与 partnerTenantId 的共享协议已双方同意，且对应开关为真；
 * 否则 403。库存/价格还必须落在对方共享的商品范围内。</p>
 */
@RestController
@RequestMapping("/api/cross-tenant")
@Tag(name = "跨租户数据", description = "订单/对账/库存/价格（双边同意后只读）")
@RequiredArgsConstructor
public class CrossTenantController {

    private final CrossTenantService crossTenantService;

    @SaCheckPermission("party:link:view")
    @Operation(summary = "对方账本中与本站相关的订单")
    @GetMapping("/orders")
    public Result<List<Map<String, Object>>> orders(
            @Parameter(description = "对方租户 ID") @RequestParam Long partnerTenantId,
            @RequestParam(defaultValue = "50") Integer limit) {
        return Result.ok(crossTenantService.orders(partnerTenantId, limit));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "对账汇总", description = "按状态汇总订单金额与未收金额")
    @GetMapping("/reconciliation")
    public Result<Map<String, Object>> reconciliation(@RequestParam Long partnerTenantId) {
        return Result.ok(crossTenantService.reconciliation(partnerTenantId));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "共享商品库存")
    @GetMapping("/inventory")
    public Result<List<Map<String, Object>>> inventory(
            @RequestParam Long partnerTenantId,
            @RequestParam List<Long> productIds) {
        return Result.ok(crossTenantService.inventory(partnerTenantId, productIds));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "共享商品价格", description = "以对方账本里关联本租户的客户身份取价")
    @GetMapping("/prices")
    public Result<List<Map<String, Object>>> prices(
            @RequestParam Long partnerTenantId,
            @RequestParam List<Long> productIds) {
        return Result.ok(crossTenantService.prices(partnerTenantId, productIds));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "共享商品信息", description = "代卖/铺货：读取对方共享范围内的商品主数据")
    @GetMapping("/products")
    public Result<List<Map<String, Object>>> products(
            @RequestParam Long partnerTenantId,
            @RequestParam List<Long> productIds) {
        return Result.ok(crossTenantService.products(partnerTenantId, productIds));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "共享商品的检测报告", description = "随货通行：报告按商品共享，需双方同意")
    @GetMapping("/certificates")
    public Result<List<Map<String, Object>>> certificates(
            @RequestParam Long partnerTenantId,
            @RequestParam List<Long> productIds) {
        return Result.ok(crossTenantService.certificates(partnerTenantId, productIds));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "登记本方商品的检测报告/资质")
    @PostMapping("/certificates")
    public Result<Map<String, Object>> createCertificate(@RequestBody cn.aiedge.crosstenant.dto.CollabDtos.CertificateRequest request) {
        return Result.ok(crossTenantService.createCertificate(request));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "本方的检测报告列表")
    @GetMapping("/certificates/mine")
    public Result<List<Map<String, Object>>> myCertificates() {
        return Result.ok(crossTenantService.myCertificates());
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "上下游协同管道", description = "协议生效后自动创建，一对租户一条线程")
    @GetMapping("/channel")
    public Result<Map<String, Object>> channel(@RequestParam Long partnerTenantId) {
        return Result.ok(crossTenantService.channel(partnerTenantId));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "管道消息", description = "倒序分页；消息可关联商品/订单/批次/附件")
    @GetMapping("/channel/messages")
    public Result<List<Map<String, Object>>> channelMessages(
            @RequestParam Long partnerTenantId,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(defaultValue = "50") Integer limit) {
        return Result.ok(crossTenantService.channelMessages(partnerTenantId, beforeId, limit));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "发送管道消息", description = "客诉只是 msgType 的一种，平台不预定义处理流程")
    @PostMapping("/channel/messages")
    public Result<Map<String, Object>> sendChannelMessage(
            @RequestBody cn.aiedge.crosstenant.dto.CollabDtos.ChannelMessageRequest request) {
        return Result.ok(crossTenantService.sendChannelMessage(request));
    }
}
