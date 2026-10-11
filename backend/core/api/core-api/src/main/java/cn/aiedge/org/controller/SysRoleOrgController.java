package cn.aiedge.org.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.org.entity.SysRoleOrg;
import cn.aiedge.org.service.SysRoleOrgService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 角色组织/法人授权控制器（{@code sys_role_org}，B7-3）。
 *
 * <p>照 {@code SysDataScopeController}（部门数据权限轴）范式：按角色读、**全量覆盖**保存。
 * 前端是「角色管理」页的新页签（RoleOrgTab），与已有的「部门数据权限」页签**并列**。</p>
 *
 * <p><b>红线</b>：本控制器只改「授权集合」这一个数据轴，不做报错外的任何业务过滤；
 * 授权是**减权**——保存的集合永远在租户内（租户拦截器保证），绝不跨租户。</p>
 */
@Tag(name = "角色组织授权", description = "角色 × 组织/法人授权（B7-3，与部门数据权限轴并列）")
@RestController
@RequestMapping("/api/role-org")
@RequiredArgsConstructor
public class SysRoleOrgController {

    private final SysRoleOrgService sysRoleOrgService;

    @Operation(summary = "获取角色的组织/法人授权列表")
    @GetMapping("/list")
    @SaCheckPermission("tenant-admin:role-org:list")
    public Result<List<SysRoleOrg>> list(@RequestParam Long roleId) {
        return Result.ok(sysRoleOrgService.listByRole(roleId));
    }

    @Operation(summary = "保存角色的组织/法人授权（全量覆盖）")
    @PostMapping("/save")
    @SaCheckPermission("tenant-admin:role-org:assign")
    public Result<Void> save(@RequestParam Long roleId, @RequestBody List<Long> orgIds) {
        sysRoleOrgService.assignRoleOrgs(roleId, orgIds);
        return Result.ok("保存成功", null);
    }
}
