package cn.aiedge.crosstenant.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.crosstenant.dto.ChannelRoutingDtos;
import cn.aiedge.crosstenant.model.ChannelProductAuthorization;
import cn.aiedge.crosstenant.model.ChannelTerritory;
import cn.aiedge.crosstenant.model.DiversionAlert;
import cn.aiedge.crosstenant.model.OrderRoute;
import cn.aiedge.crosstenant.service.ChannelRouteService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 双向协作管道的下行业务与管控：区域、授权、订单路由、串货告警。
 *
 * <p>所有跨租户动作都要求双方协议 ACTIVE 且能力开关为真。</p>
 */
@RestController
@RequestMapping("/api/channel-routing")
@Tag(name = "渠道路由与管控", description = "区域授权、订单分发、串货识别")
@RequiredArgsConstructor
public class ChannelRouteController {

    private final ChannelRouteService channelRouteService;

    // ───────── 区域 ─────────

    @SaCheckPermission("party:link:view")
    @Operation(summary = "区域列表")
    @GetMapping("/territories")
    public Result<List<ChannelTerritory>> territories() {
        return Result.ok(channelRouteService.territories());
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "新增/修改区域")
    @PostMapping("/territories")
    public Result<ChannelTerritory> saveTerritory(@RequestBody ChannelRoutingDtos.TerritoryRequest request) {
        return Result.ok(channelRouteService.saveTerritory(request));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "删除区域")
    @DeleteMapping("/territories/{id}")
    public Result<Void> deleteTerritory(@PathVariable Long id) {
        channelRouteService.deleteTerritory(id);
        return Result.ok();
    }

    // ───────── 授权 ─────────

    @SaCheckPermission("party:link:view")
    @Operation(summary = "授权列表")
    @GetMapping("/authorizations")
    public Result<List<ChannelProductAuthorization>> authorizations(
            @RequestParam(required = false) Long dealerTenantId) {
        return Result.ok(channelRouteService.authorizations(dealerTenantId));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "新增/修改授权", description = "要求与经销商已有路由协作同意")
    @PostMapping("/authorizations")
    public Result<ChannelProductAuthorization> saveAuthorization(
            @RequestBody ChannelRoutingDtos.AuthorizationRequest request) {
        return Result.ok(channelRouteService.saveAuthorization(request));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "删除授权")
    @DeleteMapping("/authorizations/{id}")
    public Result<Void> deleteAuthorization(@PathVariable Long id) {
        channelRouteService.deleteAuthorization(id);
        return Result.ok();
    }

    // ───────── 订单路由 ─────────

    @SaCheckPermission("party:link:view")
    @Operation(summary = "路由单列表", description = "direction=outgoing 我发起的 / incoming 发给我的")
    @GetMapping("/routes")
    public Result<List<OrderRoute>> routes(@RequestParam(defaultValue = "incoming") String direction) {
        return Result.ok(channelRouteService.routes(direction));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "发起订单路由", description = "按商品+区域校验经销商授权后生成路由单")
    @PostMapping("/routes")
    public Result<OrderRoute> createRoute(@RequestBody ChannelRoutingDtos.RouteRequest request) {
        return Result.ok(channelRouteService.createRoute(request));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "接受路由单")
    @PostMapping("/routes/{id}/accept")
    public Result<OrderRoute> accept(@PathVariable Long id) {
        return Result.ok(channelRouteService.accept(id));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "拒绝路由单")
    @PostMapping("/routes/{id}/reject")
    public Result<OrderRoute> reject(@PathVariable Long id, @RequestParam(required = false) String reason) {
        return Result.ok(channelRouteService.reject(id, reason));
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "完成交付")
    @PostMapping("/routes/{id}/deliver")
    public Result<OrderRoute> deliver(@PathVariable Long id) {
        return Result.ok(channelRouteService.deliver(id));
    }

    // ───────── 串货管控 ─────────

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "上报串货线索", description = "上报给上游/厂家核查；平台不判定")
    @PostMapping("/diversion/report")
    public Result<DiversionAlert> reportDiversion(
            @RequestBody ChannelRoutingDtos.DiversionReportRequest request) {
        return Result.ok(channelRouteService.reportDiversion(request));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "串货上报/核查列表")
    @GetMapping("/diversion/alerts")
    public Result<List<DiversionAlert>> alerts() {
        return Result.ok(channelRouteService.alerts());
    }

    @SaCheckPermission("party:link:manage")
    @Operation(summary = "上游填写核查结论", description = "只有上报对象可以填写；平台只保存结论")
    @PostMapping("/diversion/alerts/{id}/determine")
    public Result<DiversionAlert> determine(@PathVariable Long id,
                                            @RequestBody ChannelRoutingDtos.DiversionDetermineRequest request) {
        return Result.ok(channelRouteService.determine(id, request));
    }
}
