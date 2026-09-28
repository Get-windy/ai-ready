package cn.aiedge.base.controller;

import cn.aiedge.base.entity.SysMenu;
import cn.aiedge.base.event.PermissionChangeEvent;
import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.service.SysMenuService;
import cn.aiedge.base.vo.Result;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 菜单控制器
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Tag(name = "菜单管理", description = "菜单CRUD接口")
@RestController
@RequestMapping("/api/menu")
@RequiredArgsConstructor
public class SysMenuController {

    private final SysMenuService menuService;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 创建菜单
     */
    @Operation(summary = "创建菜单")
    @PostMapping
    @SaCheckPermission("system:menu:create")
    @OperationLog(module = "菜单管理", type = "CREATE", desc = "创建菜单")
    public Result<Long> createMenu(@RequestBody SysMenu menu) {
        Long menuId = menuService.createMenu(menu);
        eventPublisher.publishEvent(PermissionChangeEvent.broadcast(this,
                PermissionChangeEvent.ChangeType.MENU_CREATED, menu.getTenantId(), "创建菜单: " + menu.getMenuName()));
        return Result.ok("创建成功", menuId);
    }

    /**
     * 更新菜单
     */
    @Operation(summary = "更新菜单")
    @PutMapping("/{id}")
    @SaCheckPermission("system:menu:update")
    @OperationLog(module = "菜单管理", type = "UPDATE", desc = "更新菜单")
    public Result<Void> updateMenu(@PathVariable Long id, @RequestBody SysMenu menu) {
        menu.setId(id);
        menuService.updateMenu(menu);
        eventPublisher.publishEvent(PermissionChangeEvent.broadcast(this,
                PermissionChangeEvent.ChangeType.MENU_UPDATED, menu.getTenantId(), "更新菜单: id=" + id));
        return Result.ok("更新成功", null);
    }

    /**
     * 删除菜单
     */
    @Operation(summary = "删除菜单")
    @DeleteMapping("/{id}")
    @SaCheckPermission("system:menu:delete")
    @OperationLog(module = "菜单管理", type = "DELETE", desc = "删除菜单")
    public Result<Void> deleteMenu(@PathVariable Long id) {
        menuService.deleteMenu(id);
        eventPublisher.publishEvent(PermissionChangeEvent.broadcast(this,
                PermissionChangeEvent.ChangeType.MENU_DELETED, null, "删除菜单: id=" + id));
        return Result.ok("删除成功", null);
    }

    /**
     * 获取菜单树（**菜单全集**，供「角色管理」给角色勾选可见菜单）。
     *
     * <p><b>权限 = 登录即可，不是 {@code system:menu:list}</b>。理由：</p>
     * <ul>
     *   <li>租户管理员要能管理本租户的角色 —— 给角色勾菜单就必须能读到这棵树
     *       （V11.528.0 定的口径：「租户管理员拥有租户内最高权限，可管理租户内员工与角色」）。
     *       拿平台码把门 ⇒ 租户点「角色管理」一律 403。</li>
     *   <li>返回内容**不含任何租户数据**：{@code SysMenuServiceImpl#getMenuTree} 明确
     *       忽略传入的 tenantId，只返回 {@code tenant_id=0} 的系统级菜单定义。
     *       它暴露的是「系统有哪些功能」，不是「谁的数据」。</li>
     * </ul>
     *
     * <p><b>边界</b>：本控制器里**写**菜单的接口（create/update/delete/sort/status）
     * 必须继续保留 {@code system:menu:*} —— 菜单定义是平台资产，租户不得改动。
     * 这里放宽的只是「读全集」这一个动作。</p>
     */
    @Operation(summary = "获取菜单树")
    @GetMapping("/tree")
    @SaCheckLogin
    public Result<List<SysMenu>> getMenuTree(@RequestParam Long tenantId) {
        List<SysMenu> tree = menuService.getMenuTree(tenantId);
        return Result.ok(tree);
    }

    /**
     * 获取用户菜单树
     */
    @Operation(summary = "获取用户菜单树")
    @GetMapping("/user/tree")
    @SaCheckLogin
    public Result<List<SysMenu>> getUserMenuTree(@RequestParam(required = false) Long userId) {
        if (userId == null) {
            userId = StpUtil.getLoginIdAsLong();
        }
        List<SysMenu> tree = menuService.getUserMenuTree(userId);
        return Result.ok(tree);
    }

    /**
     * 按客户端类型获取菜单树
     */
    @Operation(summary = "按客户端类型获取菜单树")
    @SaCheckPermission("system:menu:list")
    @GetMapping("/client/{clientType}")
    @SaCheckLogin
    public Result<List<SysMenu>> getMenuByClientType(
            @PathVariable String clientType,
            @RequestParam Long tenantId) {
        List<SysMenu> tree = menuService.getMenuByClientType(clientType, tenantId);
        return Result.ok(tree);
    }

    /**
     * 按客户端类型获取用户菜单树
     */
    @Operation(summary = "按客户端类型获取用户菜单树")
    @GetMapping("/user/client/{clientType}")
    @SaCheckLogin
    public Result<List<SysMenu>> getUserMenuByClientType(
            @PathVariable String clientType,
            @RequestParam(required = false) Long userId) {
        if (userId == null) {
            userId = StpUtil.getLoginIdAsLong();
        }
        List<SysMenu> tree = menuService.getUserMenuByClientType(clientType, userId);
        return Result.ok(tree);
    }

    /**
     * 获取子菜单列表
     */
    @Operation(summary = "获取子菜单列表")
    @GetMapping("/children/{parentId}")
    @SaCheckPermission("system:menu:list")
    public Result<List<SysMenu>> getChildrenMenus(
            @PathVariable Long parentId,
            @RequestParam Long tenantId) {
        List<SysMenu> children = menuService.getChildrenMenus(parentId, tenantId);
        return Result.ok(children);
    }

    /**
     * 获取菜单详情
     */
    @Operation(summary = "获取菜单详情")
    @GetMapping("/{id}")
    @SaCheckPermission("system:menu:detail")
    public Result<SysMenu> getMenuDetail(@PathVariable Long id) {
        SysMenu menu = menuService.getMenuDetail(id);
        return Result.ok(menu);
    }

    /**
     * 获取所有菜单列表
     */
    @Operation(summary = "获取所有菜单列表")
    @GetMapping("/list")
    @SaCheckPermission("system:menu:list")
    public Result<List<SysMenu>> listAllMenus(@RequestParam Long tenantId) {
        List<SysMenu> menus = menuService.listAllMenus(tenantId);
        return Result.ok(menus);
    }

    /**
     * 更新菜单排序
     */
    @Operation(summary = "更新菜单排序")
    @PutMapping("/{id}/sort")
    @SaCheckPermission("system:menu:update")
    @OperationLog(module = "菜单管理", type = "UPDATE", desc = "更新菜单排序")
    public Result<Void> updateSort(@PathVariable Long id, @RequestParam Integer sort) {
        menuService.updateMenuSort(id, sort);
        return Result.ok("排序更新成功", null);
    }

    /**
     * 更新菜单状态
     */
    @Operation(summary = "更新菜单状态")
    @PutMapping("/{id}/status")
    @SaCheckPermission("system:menu:update-status")
    public Result<Void> updateStatus(@PathVariable Long id, @RequestParam Integer status) {
        menuService.updateMenuStatus(id, status);
        eventPublisher.publishEvent(PermissionChangeEvent.broadcast(this,
                PermissionChangeEvent.ChangeType.MENU_UPDATED, null, "更新菜单状态: id=" + id));
        return Result.ok("状态更新成功", null);
    }

    /**
     * 获取 Mega Menu 用户菜单树（两级授权 + menuLevel 过滤）
     */
    @Operation(summary = "获取Mega Menu用户菜单树")
    @GetMapping("/user/mega/{clientType}")
    @SaCheckLogin
    public Result<List<SysMenu>> getUserMegaMenus(
            @PathVariable String clientType,
            @RequestParam(required = false) Long userId,
            @RequestParam(defaultValue = "1") Long tenantId) {
        if (userId == null) {
            userId = StpUtil.getLoginIdAsLong();
        }
        List<SysMenu> tree = menuService.getUserMegaMenus(clientType, userId, tenantId);
        return Result.ok(tree);
    }

    /**
     * 检查菜单编码是否存在
     */
    @Operation(summary = "检查菜单编码是否存在")
    @SaCheckPermission("system:menu:check")
    @GetMapping("/check-code")
    public Result<Boolean> checkMenuCodeExists(
            @RequestParam String menuCode,
            @RequestParam Long tenantId,
            @RequestParam(required = false) Long excludeId) {
        boolean exists = menuService.checkMenuCodeExists(menuCode, tenantId, excludeId);
        return Result.ok(exists);
    }
}