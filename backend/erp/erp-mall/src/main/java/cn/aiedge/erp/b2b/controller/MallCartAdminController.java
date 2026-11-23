package cn.aiedge.erp.b2b.controller;

import cn.aiedge.common.result.PageResult;
import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.CartDTO;
import cn.aiedge.erp.b2b.service.MallCartService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 购物车管理（管理后台，交易 → 商城订单组 → 购物车页）。
 *
 * <p><b>为什么单独开一个控制器，而不是复用 {@link MallCartController}</b>：
 * 后者挂在 {@code /api/v1/mall/**} 下，被 {@code PrincipalDomainInterceptor} 判为商城域，
 * 只允许商城身份（mall）访问，员工账号一律 403「当前登录身份不是商城用户」；
 * 而购物车管理页是员工域的管理端页面。故在员工域的 {@code /api/erp/mall/cart} 下另开管理端路径，
 * 走管理端权限码（菜单码 {@code trade:cart}）。</p>
 *
 * <p><b>与 C 端语义差异</b>：本控制器只做「租户内」隔离，不做买家归属校验 ——
 * 员工账号不是买家身份，管理端需要按租户查看/清理**任意会员**的购物车项。
 * C 端（加购、改数量、删自己的项）仍走 {@link MallCartController}。</p>
 */
@RestController
@RequestMapping("/api/erp/mall/cart")
@Tag(name = "商城购物车（管理端）", description = "管理后台购物车查看与清理接口（员工域，按租户隔离）")
@RequiredArgsConstructor
public class MallCartAdminController {

    private final MallCartService mallCartService;

    @SaCheckPermission("trade:cart")
    @GetMapping("/page")
    @Operation(summary = "购物车分页查询（管理端）",
            description = "真实分页 SQL；支持会员（登录名/昵称/手机号/公司名）与商品（名称/编码）关键字过滤，"
                    + "额外返回会员昵称 memberName 与账号 memberAccount（由 shop_user 派生，未新增列）")
    public ApiResponse<PageResult<CartDTO>> page(
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") Integer pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") Integer pageSize,
            @Parameter(description = "会员ID") @RequestParam(required = false) Long customerId,
            @Parameter(description = "会员关键字（登录名/昵称/手机号/公司名）") @RequestParam(required = false) String memberKeyword,
            @Parameter(description = "商品关键字（名称/编码）") @RequestParam(required = false) String productKeyword) {
        return ApiResponse.success(
                mallCartService.pageCart(pageNum, pageSize, customerId, memberKeyword, productKeyword));
    }

    @SaCheckPermission("trade:cart")
    @DeleteMapping("/{id}")
    @Operation(summary = "删除购物车项（管理端）",
            description = "按 id 逻辑删除任意会员的购物车项；不做买家归属校验，仅校验属于当前租户。"
                    + "行不存在返回 404，跨租户返回 403")
    public ApiResponse<Void> removeFromCart(
            @Parameter(description = "购物车项ID") @PathVariable Long id) {
        mallCartService.removeFromCartForAdmin(id);
        return ApiResponse.success("删除成功", null);
    }

    @SaCheckPermission("trade:cart")
    @DeleteMapping("/batch")
    @Operation(summary = "批量删除购物车项（管理端）",
            description = "请求体为购物车项ID数组，如 [1,2,3]；逻辑删除，只删当前租户的行，返回实际删除条数")
    public ApiResponse<Integer> removeBatch(@RequestBody List<Long> ids) {
        int removed = mallCartService.removeBatchForAdmin(ids);
        return ApiResponse.success("已删除 " + removed + " 项", removed);
    }
}
