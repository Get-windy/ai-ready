package cn.aiedge.base.controller;

import cn.aiedge.base.dto.BatchAssignRolesRequest;
import cn.aiedge.base.event.PermissionChangeEvent;
import cn.aiedge.base.dto.UserCreateRequest;
import cn.aiedge.base.dto.UserDTO;
import cn.aiedge.base.dto.UserLoginRequest;
import cn.aiedge.base.dto.UserUpdateRequest;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.utils.ClientIpUtils;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Objects;

/**
 * 用户控制器
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Tag(name = "用户管理", description = "用户CRUD接口")
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class SysUserController {

    private final SysUserService userService;
    private final ApplicationEventPublisher eventPublisher;

    /** 平台超级管理员角色码（与 SysMenuServiceImpl、SysUserServiceImpl 同源，不新造判定） */
    private static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";

    /** 单页上限，必须与 MyBatisPlusConfig 分页插件 maxLimit 保持一致 */
    private static final int MAX_PAGE_SIZE = 500;

    /**
     * 校验目标账号与调用方属于同一租户（平台超管豁免）。
     *
     * <p>⚠️ 2026-09-29 更正一处**说反了的前提**：`sys_user` **不在**
     * `MyBatisPlusConfig.IGNORE_TENANT_TABLES` 忽略清单里（清单里的是 `sys_tenant` / `sys_user_tenant` /
     * `sys_menu` 等）。登录之所以能跨租户按用户名/手机号查账号，是因为 `SysUserMapper#selectByUsername` /
     * `#selectListByPhoneForLogin` **各自显式标了 `@InterceptorIgnore(tenantLine = "true")`**，
     * 而不是靠「整张表被忽略」。原注释写反了，会让人误以为 `getById` 不带租户条件。</p>
     *
     * <p>因此真实行为是：按 id 查一个**别租户**的账号时，租户拦截器会把条件加进去 ⇒ 查不到 ⇒ 这里抛
     * {@code notFound("用户不存在")}（实测：租户管理员拿别租户的用户 id 调 {@code PUT /{id}/status} 得到 404，
     * 而不是下面那条 forbidden）。这反而更安全——**不泄露"该 id 在别租户存在"**，
     * 所以这里保留 404 的表现，不去改成明确的 403。</p>
     *
     * <p>那本方法为什么还要存在？两条理由：① `@InterceptorIgnore` 的 mapper 方法（登录链路在用）**没有**租户条件，
     * 谁把这类方法用到「按 id 操作」上就会失守；② 拦截器改写失败/被绕过时它是不依赖框架的第二道防线。
     * 换言之这是**纵深防御**，不是当前唯一的拦截点。下面 `forbidden` 那一支因此正常路径下走不到，属于兜底。</p>
     *
     * <p>口径与列表一致：**超管豁免、其余强制限本租户**。</p>
     */
    private void assertSameTenant(Long targetUserId) {
        if (SecurityUtils.hasRole(SUPER_ADMIN_ROLE)) {
            return;
        }
        SysUser target = userService.getById(targetUserId);
        if (target == null) {
            throw BusinessException.notFound("用户不存在");
        }
        Long currentTenantId = SecurityUtils.getCurrentTenantId();
        if (currentTenantId == null || !Objects.equals(target.getTenantId(), currentTenantId)) {
            throw BusinessException.forbidden("无权操作其它租户的账号");
        }
    }

    /**
     * 创建用户时的归属校验（{@link #createUser} 用）。
     *
     * <p><b>为什么单独一个方法</b>：新建接口没有路径参数 `{id}`，目标账号尚不存在，
     * {@link #assertSameTenant(Long)} 那套「按 id 查目标再比租户」用不上 —— 这是它此前
     * 唯一被漏掉的原因。这里改成**按 DTO 里声明的 tenantId** 判断。</p>
     *
     * <p><b>为什么 null 放行</b>：DTO 未传 tenantId 时，服务层会回退到**会话租户**
     * （{@code SysUserServiceImpl#createUser}），结果必然落在本租户，不存在越权；
     * 若在这里拒绝 null，反倒把「本租户管理员不填租户建号」这个正常用法堵死。</p>
     *
     * <p><b>豁免口径</b>：与 {@link #assertSameTenant(Long)} 一致 —— 平台超管不受限制
     * （它本来就要能替任意企业建号）。</p>
     */
    private void assertCanCreateInTenant(Long requestedTenantId) {
        if (SecurityUtils.hasRole(SUPER_ADMIN_ROLE)) {
            return;
        }
        if (requestedTenantId == null) {
            return;
        }
        Long currentTenantId = SecurityUtils.getCurrentTenantId();
        if (currentTenantId == null || !Objects.equals(requestedTenantId, currentTenantId)) {
            throw BusinessException.forbidden("无权在其它租户下创建账号");
        }
    }

    /**
     * 用户登录
     */
    @Operation(summary = "用户登录")
    @PostMapping("/login")
    public Result<String> login(@RequestBody @Valid UserLoginRequest dto,
                                HttpServletRequest request) {
        String loginIp = ClientIpUtils.getClientIp(request);
        String token = userService.login(dto.getUsername(), dto.getPassword(), dto.getTenantId(), loginIp);
        return Result.ok("登录成功", token);
    }

    /**
     * 用户登出
     */
    @Operation(summary = "用户登出")
    @PostMapping("/logout")
    @SaCheckLogin
    public Result<Void> logout() {
        userService.logout();
        return Result.ok("登出成功", null);
    }

    /**
     * 创建用户
     *
     * <p>越权守卫：按 DTO 里的 tenantId 判定（无 id 可用），见 {@link #assertCanCreateInTenant}。</p>
     */
    @Operation(summary = "创建用户")
    @PostMapping
    @SaCheckPermission("tenant-admin:user:create")
    @OperationLog(module = "用户管理", type = "CREATE", desc = "创建用户")
    public Result<Long> createUser(@RequestBody @Valid UserCreateRequest dto) {
        assertCanCreateInTenant(dto.getTenantId());
        SysUser user = convertToEntity(dto);
        Long userId = userService.createUser(user);
        return Result.ok("创建成功", userId);
    }

    /**
     * 更新用户
     */
    @Operation(summary = "更新用户")
    @PutMapping("/{id}")
    @SaCheckPermission("tenant-admin:user:update")
    public Result<Void> updateUser(@PathVariable Long id, @RequestBody UserUpdateRequest dto) {
        assertSameTenant(id);
        SysUser user = convertToEntity(dto);
        user.setId(id);
        userService.updateUser(user);
        return Result.ok("更新成功", null);
    }

    /**
     * 删除用户
     */
    @Operation(summary = "删除用户")
    @DeleteMapping("/{id}")
    @SaCheckPermission("tenant-admin:user:delete")
    public Result<Void> deleteUser(@PathVariable Long id) {
        assertSameTenant(id);
        userService.deleteUser(id);
        return Result.ok("删除成功", null);
    }

    /**
     * 批量删除用户
     */
    @Operation(summary = "批量删除用户")
    @DeleteMapping("/batch")
    @SaCheckPermission("tenant-admin:user:delete")
    public Result<Void> batchDeleteUsers(@RequestBody List<Long> ids) {
        // 逐个校验归属：批量入口同样不能成为越权的旁路
        if (ids != null) {
            for (Long id : ids) {
                assertSameTenant(id);
            }
        }
        userService.batchDeleteUsers(ids);
        return Result.ok("批量删除成功", null);
    }

    /**
     * 分页查询用户
     */
    @Operation(summary = "分页查询用户")
    @GetMapping("/page")
    @SaCheckPermission("tenant-admin:user:list")
    public Result<Page<SysUser>> pageUsers(UserDTO.Query query) {
        int pageNum = query.pageNum() != null ? query.pageNum() : 1;
        int pageSize = query.pageSize() != null ? query.pageSize() : 10;
        Page<SysUser> page = new Page<>(pageNum, pageSize);
        Page<SysUser> result = userService.pageUsers(page, query.tenantId(),
                query.username(), query.status(), query.deptId());
        return Result.ok(result);
    }

    /**
     * 获取用户列表（返回单页记录，供下拉选择器等场景使用）
     *
     * <p>注意：本接口**不是全量接口**。默认取第 1 页；单页上限 500
     * （= 分页插件 maxLimit，传更大也会被静默截断）。
     * 需要翻页请至少传 pageNum，或改用 {@code /page}（能拿到 total）。</p>
     */
    @Operation(summary = "获取用户列表")
    @GetMapping("/list")
    @SaCheckPermission("tenant-admin:user:list")
    public Result<List<SysUser>> listUsers(UserDTO.Query query) {
        // 原实现固定 Page(1, 默认1000)：既忽略 pageNum（调用方以为在翻页），
        // 又依赖 >maxLimit 的 size（被截断）。这里改为尊重 pageNum 并把默认页大小收到上限内。
        //
        // ⚠️ 默认值不能取 500：那正好等于分页插件 maxLimit，总数 >500 时结果被静默裁剪，
        // 调用方拿到 500 条却无从知道还有数据。默认收到 200，并在截断时在 message 里明示。
        int pageNum = query.pageNum() != null && query.pageNum() > 0 ? query.pageNum() : 1;
        int requestedSize = query.pageSize() != null && query.pageSize() > 0 ? query.pageSize() : 200;
        int pageSize = Math.min(requestedSize, MAX_PAGE_SIZE);
        Page<SysUser> page = new Page<>(pageNum, pageSize);
        Page<SysUser> result = userService.pageUsers(page, query.tenantId(),
                query.username(), query.status(), query.deptId());

        List<SysUser> records = result.getRecords();
        if (result.getTotal() > (long) pageNum * pageSize) {
            log.warn("用户列表单页被截断: pageNum={}, pageSize={}, total={}；调用方应翻页或改用 /page",
                    pageNum, pageSize, result.getTotal());
            return Result.ok("单页最多 " + pageSize + " 条，共 " + result.getTotal()
                    + " 条；请翻页或改用 /page 获取完整数据", records);
        }
        return Result.ok(records);
    }

    /**
     * 获取用户详情
     */
    @Operation(summary = "获取用户详情")
    @GetMapping("/{id}")
    @SaCheckPermission("tenant-admin:user:detail")
    public Result<SysUser> getUserDetail(@PathVariable Long id) {
        assertSameTenant(id);
        SysUser user = userService.getUserDetail(id);
        return Result.ok(user);
    }

    /**
     * 重置密码
     */
    @Operation(summary = "重置密码")
    @PutMapping("/{id}/password/reset")
    @SaCheckPermission("tenant-admin:user:reset-password")
    @OperationLog(module = "用户管理", type = "UPDATE", desc = "重置用户密码")
    public Result<Void> resetPassword(@PathVariable Long id, @RequestParam String newPassword) {
        assertSameTenant(id);
        userService.resetPassword(id, newPassword);
        return Result.ok("密码重置成功", null);
    }

    /**
     * 修改密码
     */
    @Operation(summary = "修改密码")
    @PutMapping("/{id}/password/change")
    @SaCheckLogin
    public Result<Void> changePassword(@PathVariable Long id,
                                        @RequestParam String oldPassword,
                                        @RequestParam String newPassword) {
        // 改密是自助动作：只允许改**自己**的密码（超管除外）；否则等于给了「知道他人旧密码即可代改」的旁路
        boolean isSelf = Objects.equals(id, SecurityUtils.getCurrentUserId());
        if (!isSelf && !SecurityUtils.hasRole(SUPER_ADMIN_ROLE)) {
            throw BusinessException.forbidden("只能修改本人的密码");
        }
        userService.changePassword(id, oldPassword, newPassword);
        return Result.ok("密码修改成功", null);
    }

    /**
     * 分配角色
     */
    @Operation(summary = "分配角色")
    @PostMapping("/{id}/roles")
    @SaCheckPermission("tenant-admin:user:assign-role")
    @OperationLog(module = "用户管理", type = "UPDATE", desc = "分配用户角色", saveParams = true)
    public Result<Void> assignRoles(@PathVariable Long id, @RequestBody List<Long> roleIds) {
        assertSameTenant(id);
        userService.assignRoles(id, roleIds);
        eventPublisher.publishEvent(PermissionChangeEvent.targeted(this,
                PermissionChangeEvent.ChangeType.USER_ROLE_ASSIGNED,
                java.util.Set.of(id), null, "分配用户角色: userId=" + id));
        return Result.ok("角色分配成功", null);
    }

    /**
     * 批量分配角色
     */
    @Operation(summary = "批量分配角色")
    @PostMapping("/batch-assign-roles")
    @SaCheckPermission("tenant-admin:user:assign-role")
    @OperationLog(module = "用户管理", type = "UPDATE", desc = "批量分配角色", saveParams = true)
    public Result<Void> batchAssignRoles(@RequestBody @Valid BatchAssignRolesRequest dto) {
        // 逐个校验归属：与 batchDeleteUsers 同口径 —— 唯一入口是"没有路径参数"，不等于可以跳过校验，
        // 否则「批量分配角色」就成了给其它租户账号授权（甚至授予本方角色）的旁路。
        if (dto.getUserIds() != null) {
            for (Long id : dto.getUserIds()) {
                assertSameTenant(id);
            }
        }
        userService.batchAssignRoles(dto.getUserIds(), dto.getRoleIds());
        eventPublisher.publishEvent(PermissionChangeEvent.targeted(this,
                PermissionChangeEvent.ChangeType.USER_ROLE_ASSIGNED,
                new java.util.HashSet<>(dto.getUserIds()), null, "批量分配角色: users=" + dto.getUserIds()));
        return Result.ok("批量角色分配成功", null);
    }

    /**
     * 更新用户状态
     *
     * <p>越权守卫：与其它「按 id 操作账号」的端点同口径 —— 租户管理员不得跨租户停用/启用账号，
     * 否则只要知道 id 就能把别人企业的管理员停掉（这是比改资料更狠的动作）。
     * 此前漏补，是因为本方法落在控制器的最后一段、与上面一组 CRUD 端点离得远。</p>
     */
    @Operation(summary = "更新用户状态")
    @PutMapping("/{id}/status")
    @SaCheckPermission("tenant-admin:user:update-status")
    @OperationLog(module = "用户管理", type = "UPDATE", desc = "更新用户状态")
    public Result<Void> updateStatus(@PathVariable Long id, @RequestParam Integer status) {
        assertSameTenant(id);
        userService.updateUserStatus(id, status);
        return Result.ok("状态更新成功", null);
    }

    // ==================== 私有方法 ====================

    private SysUser convertToEntity(UserCreateRequest dto) {
        return new SysUser()
                .setTenantId(dto.getTenantId())
                .setUsername(dto.getUsername())
                .setPassword(dto.getPassword())
                .setNickname(dto.getNickname())
                .setEmail(dto.getEmail())
                .setPhone(dto.getPhone())
                .setAvatar(dto.getAvatar())
                .setGender(dto.getGender())
                .setUserType(dto.getUserType())
                .setAiEnabled(dto.getAiEnabled())
                // 状态原样透传（null 由服务层按「启用」兜底），否则表单里的「状态」单选项等于摆设
                .setStatus(dto.getStatus())
                .setDeptId(dto.getDeptId())
                .setPostId(dto.getPostId());
    }

    private SysUser convertToEntity(UserUpdateRequest dto) {
        return new SysUser()
                .setNickname(dto.getNickname())
                .setEmail(dto.getEmail())
                .setPhone(dto.getPhone())
                .setAvatar(dto.getAvatar())
                .setGender(dto.getGender())
                .setDeptId(dto.getDeptId())
                .setPostId(dto.getPostId())
                .setAiEnabled(dto.getAiEnabled());
    }
}