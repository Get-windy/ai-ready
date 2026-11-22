package cn.aiedge.crosstenant.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.crosstenant.dto.TenantLinkDtos;
import cn.aiedge.crosstenant.service.TenantLinkService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 跨租户共享协议（双边同意）。
 *
 * <p>发起 → 对方批准 → 生效；任一方撤销立即失效；任何开关变更都需要对方重新确认。</p>
 */
@RestController
@RequestMapping("/api/tenant-links")
@Tag(name = "跨租户共享协议", description = "租户间订单/对账/库存/价格共享的双边同意")
@RequiredArgsConstructor
public class TenantLinkController {

    private final TenantLinkService tenantLinkService;

    @SaCheckPermission("party:link:view")
    @Operation(summary = "我的跨租户协议")
    @GetMapping
    public Result<List<TenantLinkDtos.LinkVO>> list() {
        return Result.ok(tenantLinkService.listMine());
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "发起/变更共享提案", description = "变更开关会退回 PENDING，需对方重新批准")
    @PostMapping("/propose")
    public Result<TenantLinkDtos.LinkVO> propose(@RequestBody TenantLinkDtos.ProposeRequest request) {
        return Result.ok(tenantLinkService.propose(request));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "批准对方发起的提案")
    @PostMapping("/{id}/approve")
    public Result<TenantLinkDtos.LinkVO> approve(@PathVariable Long id) {
        return Result.ok(tenantLinkService.approve(id));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "拒绝提案")
    @PostMapping("/{id}/reject")
    public Result<TenantLinkDtos.LinkVO> reject(@PathVariable Long id) {
        return Result.ok(tenantLinkService.reject(id));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "撤销协议", description = "任一方撤销立即失效")
    @PostMapping("/{id}/revoke")
    public Result<TenantLinkDtos.LinkVO> revoke(@PathVariable Long id) {
        return Result.ok(tenantLinkService.revoke(id));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "设置本方共享的商品范围", description = "只有列入范围的商品可被对方读取库存/价格")
    @PutMapping("/{id}/products")
    public Result<Void> setProducts(@PathVariable Long id,
                                    @RequestBody TenantLinkDtos.ProductScopeRequest request) {
        tenantLinkService.setProducts(id, request == null ? null : request.getProductIds());
        return Result.ok();
    }
}
