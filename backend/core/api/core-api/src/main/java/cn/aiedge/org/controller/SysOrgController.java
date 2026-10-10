package cn.aiedge.org.controller;

import cn.aiedge.common.permission.RequiresPermission;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.org.dto.MyOrgOptionVO;
import cn.aiedge.org.dto.OrgTreeNodeVO;
import cn.aiedge.org.dto.SysOrgQueryRequest;
import cn.aiedge.org.dto.SysOrgVO;
import cn.aiedge.org.dto.UserOrgAuthRequest;
import cn.aiedge.org.dto.UserOrgAuthVO;
import cn.aiedge.org.service.SysOrgService;
import cn.aiedge.org.service.SysUserOrgService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 组织管理控制器（B7-1）。
 *
 * <p>落点在现有「设置 → 系统配置 → 组织架构」页（菜单 80627），**不新增平行菜单**：
 * 该页把 {@code sys_org}（组织/法人）与 {@code sys_department}（部门）合并成一棵树展示。
 * 部门侧沿用 {@code tenant-admin:department:*} 的既有端点，本控制器只用
 * {@code tenant-admin:org:*} 承载组织/授权专属端点。</p>
 *
 * <p><b>权限码与菜单的关系</b>：本批不新增菜单，故菜单侧无需改动
 * （80627 的 menu_code = {@code tenant-admin:department}，可见性由既有
 * {@code tenant-admin:department:*} 提供，见 MenuPermissionDeriver 前缀规则）。</p>
 */
@Tag(name = "组织管理", description = "组织主数据 / 合并树 / 用户组织授权（B7-1）")
@RestController
@RequestMapping("/api/system/org")
@RequiredArgsConstructor
public class SysOrgController {

    private final SysOrgService sysOrgService;
    private final SysUserOrgService sysUserOrgService;

    @Operation(summary = "组织树（仅组织）")
    @SaCheckPermission("tenant-admin:org:list")
    @RequiresPermission("tenant-admin:org:list")
    @GetMapping("/tree")
    public ApiResponse<List<SysOrgVO>> tree(@RequestParam(required = false) Integer status) {
        return ApiResponse.ok(sysOrgService.listTree(status));
    }

    @Operation(summary = "我的组织（当前用户可选组织；单据头/列表筛选用）")
    @SaCheckLogin
    @GetMapping("/my-orgs")
    public ApiResponse<List<MyOrgOptionVO>> myOrgs() {
        // 只需登录：业务操作员（如销售）没有 tenant-admin:org:* 管理权限，
        // 但需要在单据头选组织 / 列表按组织筛选。可见范围 = 该用户被授权的组织。
        Long userId = StpUtil.getLoginIdAsLong();
        return ApiResponse.ok(sysUserOrgService.listMyOrgs(userId));
    }

    @Operation(summary = "组织+部门合并树（A 案：一棵树展示两条轴）")
    @SaCheckPermission("tenant-admin:org:list")
    @RequiresPermission("tenant-admin:org:list")
    @GetMapping("/merged-tree")
    public ApiResponse<List<OrgTreeNodeVO>> mergedTree(@RequestParam(required = false) Integer status) {
        return ApiResponse.ok(sysOrgService.mergedTree(status));
    }

    @Operation(summary = "组织分页列表")
    @SaCheckPermission("tenant-admin:org:list")
    @RequiresPermission("tenant-admin:org:list")
    @GetMapping("/page")
    public ApiResponse<PageResult<SysOrgVO>> page(SysOrgQueryRequest request) {
        return ApiResponse.ok(sysOrgService.pageList(request));
    }

    @Operation(summary = "组织详情")
    @SaCheckPermission("tenant-admin:org:query")
    @RequiresPermission("tenant-admin:org:query")
    @GetMapping("/{id}")
    public ApiResponse<SysOrgVO> detail(@PathVariable Long id) {
        return ApiResponse.ok(sysOrgService.getDetail(id));
    }

    @Operation(summary = "解析该组织所属法人（一条查询定死）")
    @SaCheckPermission("tenant-admin:org:query")
    @RequiresPermission("tenant-admin:org:query")
    @GetMapping("/{id}/legal-entity")
    public ApiResponse<Long> legalEntity(@PathVariable Long id) {
        return ApiResponse.ok(sysOrgService.resolveLegalEntityId(id));
    }

    @Operation(summary = "创建组织")
    @SaCheckPermission("tenant-admin:org:create")
    @RequiresPermission("tenant-admin:org:create")
    @PostMapping
    public ApiResponse<Long> create(@RequestBody SysOrgVO request) {
        return ApiResponse.ok(sysOrgService.create(request));
    }

    @Operation(summary = "更新组织")
    @SaCheckPermission("tenant-admin:org:edit")
    @RequiresPermission("tenant-admin:org:edit")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @RequestBody SysOrgVO request) {
        sysOrgService.update(id, request);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除组织（引用保护：有子组织/已绑用户则拒绝）")
    @SaCheckPermission("tenant-admin:org:delete")
    @RequiresPermission("tenant-admin:org:delete")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        sysOrgService.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "启用/停用组织")
    @SaCheckPermission("tenant-admin:org:edit")
    @RequiresPermission("tenant-admin:org:edit")
    @PutMapping("/{id}/status")
    public ApiResponse<Void> updateStatus(@PathVariable Long id, @RequestParam Integer status) {
        sysOrgService.updateStatus(id, status);
        return ApiResponse.ok();
    }

    @Operation(summary = "组织排序")
    @SaCheckPermission("tenant-admin:org:edit")
    @RequiresPermission("tenant-admin:org:edit")
    @PutMapping("/{id}/sort")
    public ApiResponse<Void> updateSort(@PathVariable Long id, @RequestParam Integer sortNo) {
        sysOrgService.updateSort(id, sortNo);
        return ApiResponse.ok();
    }

    @Operation(summary = "移动组织到新的上级（防环 + 法人归属级联）")
    @SaCheckPermission("tenant-admin:org:edit")
    @RequiresPermission("tenant-admin:org:edit")
    @PutMapping("/{id}/move")
    public ApiResponse<Void> move(@PathVariable Long id, @RequestParam Long parentId) {
        sysOrgService.move(id, parentId);
        return ApiResponse.ok();
    }

    @Operation(summary = "读取用户组织授权")
    @SaCheckPermission("tenant-admin:org:auth")
    @RequiresPermission("tenant-admin:org:auth")
    @GetMapping("/auth/users/{userId}")
    public ApiResponse<UserOrgAuthVO> getUserOrgs(@PathVariable Long userId) {
        return ApiResponse.ok(sysUserOrgService.getUserOrgs(userId));
    }

    @Operation(summary = "保存用户组织授权（多选 + 默认组织单选）")
    @SaCheckPermission("tenant-admin:org:auth")
    @RequiresPermission("tenant-admin:org:auth")
    @PutMapping("/auth/users/{userId}")
    public ApiResponse<Void> assignUserOrgs(@PathVariable Long userId,
                                            @RequestBody UserOrgAuthRequest request) {
        sysUserOrgService.assignUserOrgs(userId, request.getOrgIds(), request.getDefaultOrgId());
        return ApiResponse.ok();
    }
}
