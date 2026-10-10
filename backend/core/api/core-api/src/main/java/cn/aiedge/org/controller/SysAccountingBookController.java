package cn.aiedge.org.controller;

import cn.aiedge.common.permission.RequiresPermission;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.org.dto.SysAccountingBookVO;
import cn.aiedge.org.service.SysAccountingBookService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 账套管理控制器（B7-3）。
 *
 * <p>落点在现有「组织架构」页（菜单 80627）新增的「账套管理」页签 —— **不新增平行菜单**。
 * 权限码 {@code tenant-admin:accounting-book:*} 归属模块 settings（与 B7-1 的
 * {@code tenant-admin:org:*} 同族，经 {@code sys_module_permission} 的
 * {@code tenant-admin:} 前缀映射）。</p>
 */
@Tag(name = "账套管理", description = "账套 CRUD / 启停（B7-3）")
@RestController
@RequestMapping("/api/system/accounting-book")
@RequiredArgsConstructor
public class SysAccountingBookController {

    private final SysAccountingBookService sysAccountingBookService;

    @Operation(summary = "账套列表")
    @SaCheckPermission("tenant-admin:accounting-book:list")
    @RequiresPermission("tenant-admin:accounting-book:list")
    @GetMapping
    public ApiResponse<List<SysAccountingBookVO>> list(@RequestParam(required = false) Integer status) {
        return ApiResponse.ok(sysAccountingBookService.listBooks(status));
    }

    @Operation(summary = "账套详情")
    @SaCheckPermission("tenant-admin:accounting-book:query")
    @RequiresPermission("tenant-admin:accounting-book:query")
    @GetMapping("/{id}")
    public ApiResponse<SysAccountingBookVO> detail(@PathVariable Long id) {
        return ApiResponse.ok(sysAccountingBookService.getDetail(id));
    }

    @Operation(summary = "新增账套")
    @SaCheckPermission("tenant-admin:accounting-book:create")
    @RequiresPermission("tenant-admin:accounting-book:create")
    @PostMapping
    public ApiResponse<Long> create(@RequestBody SysAccountingBookVO request) {
        return ApiResponse.ok(sysAccountingBookService.create(request));
    }

    @Operation(summary = "编辑账套")
    @SaCheckPermission("tenant-admin:accounting-book:edit")
    @RequiresPermission("tenant-admin:accounting-book:edit")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @RequestBody SysAccountingBookVO request) {
        sysAccountingBookService.update(id, request);
        return ApiResponse.ok();
    }

    @Operation(summary = "启用/停用账套")
    @SaCheckPermission("tenant-admin:accounting-book:toggle")
    @RequiresPermission("tenant-admin:accounting-book:toggle")
    @PutMapping("/{id}/status")
    public ApiResponse<Void> updateStatus(@PathVariable Long id, @RequestParam Integer status) {
        sysAccountingBookService.updateStatus(id, status);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除账套")
    @SaCheckPermission("tenant-admin:accounting-book:delete")
    @RequiresPermission("tenant-admin:accounting-book:delete")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        sysAccountingBookService.delete(id);
        return ApiResponse.ok();
    }
}
