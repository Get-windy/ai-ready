package cn.aiedge.base.service.impl;

import cn.aiedge.base.dto.RoleUserVO;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysRoleMenu;
import cn.aiedge.base.entity.SysRolePermission;
import cn.aiedge.base.entity.SysUserRole;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysRoleMenuMapper;
import cn.aiedge.base.mapper.SysRolePermissionMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.security.StpInterfaceImpl;
import cn.aiedge.base.service.SysRoleService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色服务实现类
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class SysRoleServiceImpl extends ServiceImpl<SysRoleMapper, SysRole> 
        implements SysRoleService {

    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysRoleMenuMapper roleMenuMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final StpInterfaceImpl stpInterface;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createRole(SysRole role) {
        role.setCreateTime(LocalDateTime.now());
        role.setUpdateTime(LocalDateTime.now());
        role.setCreateBy(StpUtil.getLoginIdAsLong());
        save(role);
        log.info("创建角色成功: roleId={}, roleName={}", role.getId(), role.getRoleName());
        return role.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRole(SysRole role) {
        // 预置（系统内置）角色保护：除系统级超级管理员外任何人不得修改。
        // ⚠️ 必须按 id 回查库取真实 isSystem —— 不能信请求体（否则传 isSystem=0 即可绕过）
        assertNotPresetRole(role.getId());
        role.setUpdateTime(LocalDateTime.now());
        updateById(role);
        log.info("更新角色成功: roleId={}", role.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(Long roleId) {
        // 预置（系统内置）角色保护：除系统级超级管理员外任何人不得删除
        assertNotPresetRole(roleId);
        // ⚠️ 审计 08 模块 P1：原实现只清 sys_role_permission / sys_role_menu，
        //    **不清 sys_user_role、也不拒绝"已分配给用户"的角色** ⇒ 删完后
        //    用户与角色之间留一批指向不存在角色的孤儿行，`StpInterfaceImpl` 拿它们去查权限
        //    只得到空集，表现为"这个人突然什么都没权限了"却查不出原因。
        //    口径：**已分配给用户的角色不允许删**（提示先移出用户），比静默剥夺权限可控。
        Long assigned = sysUserRoleMapper.selectCount(new LambdaQueryWrapper<SysUserRole>()
                .eq(SysUserRole::getRoleId, roleId));
        if (assigned != null && assigned > 0) {
            throw BusinessException.badRequest("该角色还分配给 " + assigned + " 个用户，不能删除；请先在用户里改绑其它角色");
        }
        // 删除角色前先删除关联数据（sys_role_permission 无 deleted 列 → 物理删除；租户条件由拦截器注入）
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, roleId));
        roleMenuMapper.deleteByRoleId(roleId);
        // 兜底：历史数据里可能有指向已删用户的 sys_user_role 残留行，一并清掉，避免下一次统计又命中
        sysUserRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>()
                .eq(SysUserRole::getRoleId, roleId));
        removeById(roleId);
        log.info("删除角色成功: roleId={}", roleId);
    }

    /**
     * 预置（系统内置）角色保护：**除系统级超级管理员外，任何人不得修改/删除/停用**。
     *
     * <p>对标 Oracle 的 {@code ORACLE_MAINTAINED}（系统维护对象不得修改）、
     * 金蝶预置「系统角色」、用友 T+ 预置「老板」角色（权限不允许修改）。</p>
     *
     * <p>为什么需要：预置角色是**权限模板**，被租户管理员改坏后会造成
     * 「同一角色名在不同租户/不同时间权限不一致」，且事后无法判断是配置失误还是刻意改动。</p>
     */
    private void assertNotPresetRole(Long roleId) {
        if (roleId == null) {
            return;
        }
        SysRole role = getById(roleId);
        if (role == null || !Integer.valueOf(1).equals(role.getIsSystem())) {
            return;
        }
        if (!isCurrentUserSuperAdmin()) {
            throw BusinessException.forbidden(
                    "预置角色「" + role.getRoleName() + "」为系统内置，仅系统级超级管理员可修改");
        }
    }

    /** 当前登录用户是否持有 SUPER_ADMIN 角色。 */
    private boolean isCurrentUserSuperAdmin() {
        if (!StpUtil.isLogin()) {
            return false;
        }
        Long userId = StpUtil.getLoginIdAsLong();
        return sysUserRoleMapper.selectCount(new LambdaQueryWrapper<SysUserRole>()
                .eq(SysUserRole::getUserId, userId)
                .inSql(SysUserRole::getRoleId,
                        "SELECT id FROM sys_role WHERE role_code = 'SUPER_ADMIN' AND deleted = 0")) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignPermissions(Long roleId, List<Long> permissionIds) {
        // 参数校验
        if (roleId == null) {
            throw new IllegalArgumentException("角色ID不能为空");
        }
        if (permissionIds == null || permissionIds.isEmpty()) {
            // 清空角色权限
            rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                    .eq(SysRolePermission::getRoleId, roleId));
            // 清除所有拥有该角色的用户权限缓存
            List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
            for (Long uid : userIds) {
                stpInterface.clearUserPermissionCache(uid);
            }
            log.info("清空角色权限: roleId={}", roleId);
            return;
        }

        // 获取角色信息用于租户ID
        SysRole role = getById(roleId);
        if (role == null) {
            throw new RuntimeException("角色不存在");
        }

        // 删除原有权限关联（覆盖式保存）
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, roleId));

        // 批量插入新的权限关联
        List<SysRolePermission> rolePermissions = permissionIds.stream()
                .distinct()
                .map(permissionId -> {
                    SysRolePermission rp = new SysRolePermission();
                    rp.setRoleId(roleId);
                    rp.setPermissionId(permissionId);
                    rp.setTenantId(role.getTenantId());
                    return rp;
                })
                .toList();

        if (!rolePermissions.isEmpty()) {
            // 逐条 insert：本 Mapper 原有的 batchInsert **从来没有 SQL 绑定**（调用即 Invalid bound statement）
            rolePermissions.forEach(rolePermissionMapper::insert);
        }

        // 清除所有拥有该角色的用户权限缓存
        List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
        for (Long uid : userIds) {
            stpInterface.clearUserPermissionCache(uid);
        }
        if (!userIds.isEmpty()) {
            log.info("已清除 {} 个用户的权限缓存: roleId={}", userIds.size(), roleId);
        }

        log.info("分配权限成功: roleId={}, permissionIds={}", roleId, permissionIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignMenus(Long roleId, List<Long> menuIds) {
        // 参数校验
        if (roleId == null) {
            throw new IllegalArgumentException("角色ID不能为空");
        }
        if (menuIds == null || menuIds.isEmpty()) {
            // 清空角色菜单
            roleMenuMapper.deleteByRoleId(roleId);
            // 清除所有拥有该角色的用户权限缓存
            List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
            for (Long uid : userIds) {
                stpInterface.clearUserPermissionCache(uid);
            }
            log.info("清空角色菜单: roleId={}", roleId);
            return;
        }

        // 获取角色信息用于租户ID
        SysRole role = getById(roleId);
        if (role == null) {
            throw new RuntimeException("角色不存在");
        }

        // 删除原有菜单关联
        roleMenuMapper.deleteByRoleId(roleId);

        // 批量插入新的菜单关联
        List<SysRoleMenu> roleMenus = menuIds.stream()
                .distinct()
                .map(menuId -> {
                    SysRoleMenu rm = new SysRoleMenu();
                    rm.setRoleId(roleId);
                    rm.setMenuId(menuId);
                    rm.setTenantId(role.getTenantId());
                    return rm;
                })
                .toList();

        if (!roleMenus.isEmpty()) {
            roleMenuMapper.batchInsert(roleMenus);
        }

        // 清除所有拥有该角色的用户权限缓存（菜单变更影响路由访问）
        List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
        for (Long uid : userIds) {
            stpInterface.clearUserPermissionCache(uid);
        }
        if (!userIds.isEmpty()) {
            log.info("已清除 {} 个用户的权限缓存: roleId={}", userIds.size(), roleId);
        }

        log.info("分配菜单成功: roleId={}, menuIds={}", roleId, menuIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void copyPermissions(Long targetRoleId, Long sourceRoleId) {
        // 1. 校验两个角色都存在
        SysRole targetRole = getById(targetRoleId);
        if (targetRole == null) {
            throw new RuntimeException("目标角色不存在");
        }
        SysRole sourceRole = getById(sourceRoleId);
        if (sourceRole == null) {
            throw new RuntimeException("源角色不存在");
        }

        // 2. 获取源角色的权限ID列表
        List<Long> permissionIds = baseMapper.selectPermissionIdsByRoleId(sourceRoleId);

        // 3. 获取源角色的菜单ID列表
        List<Long> menuIds = baseMapper.selectMenuIdsByRoleId(sourceRoleId);

        // 4. 删除目标角色原有权限和菜单关联
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, targetRoleId));
        roleMenuMapper.deleteByRoleId(targetRoleId);

        // 5. 复制权限
        if (permissionIds != null && !permissionIds.isEmpty()) {
            List<SysRolePermission> rolePermissions = permissionIds.stream()
                    .distinct()
                    .map(permissionId -> {
                        SysRolePermission rp = new SysRolePermission();
                        rp.setRoleId(targetRoleId);
                        rp.setPermissionId(permissionId);
                        rp.setTenantId(targetRole.getTenantId());
                        return rp;
                    })
                    .toList();
            // 逐条 insert：本 Mapper 原有的 batchInsert **从来没有 SQL 绑定**（调用即 Invalid bound statement）
            rolePermissions.forEach(rolePermissionMapper::insert);
        }

        // 6. 复制菜单
        if (menuIds != null && !menuIds.isEmpty()) {
            List<SysRoleMenu> roleMenus = menuIds.stream()
                    .distinct()
                    .map(menuId -> {
                        SysRoleMenu rm = new SysRoleMenu();
                        rm.setRoleId(targetRoleId);
                        rm.setMenuId(menuId);
                        rm.setTenantId(targetRole.getTenantId());
                        return rm;
                    })
                    .toList();
            roleMenuMapper.batchInsert(roleMenus);
        }

        // 7. 清除目标角色所有用户的权限缓存
        List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(targetRoleId);
        for (Long uid : userIds) {
            stpInterface.clearUserPermissionCache(uid);
        }
        if (!userIds.isEmpty()) {
            log.info("已清除 {} 个用户的权限缓存: roleId={}", userIds.size(), targetRoleId);
        }

        log.info("复制角色权限成功: targetRoleId={}, sourceRoleId={}, permissions={}, menus={}",
                targetRoleId, sourceRoleId, permissionIds.size(), menuIds.size());
    }

    @Override
    public Page<SysRole> pageRoles(Page<SysRole> page, Long tenantId, String roleName, Integer status) {
        LambdaQueryWrapper<SysRole> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysRole::getTenantId, tenantId)
                .like(roleName != null, SysRole::getRoleName, roleName)
                .eq(status != null, SysRole::getStatus, status)
                .orderByDesc(SysRole::getCreateTime).orderByDesc(SysRole::getId);
        return page(page, wrapper);
    }

    @Override
    public List<Long> getRolePermissionIds(Long roleId) {
        return baseMapper.selectPermissionIdsByRoleId(roleId);
    }

    @Override
    public List<Long> getRoleMenuIds(Long roleId) {
        return baseMapper.selectMenuIdsByRoleId(roleId);
    }

    @Override
    public List<SysRole> getUserRoles(Long userId) {
        return baseMapper.selectRolesByUserId(userId);
    }

    @Override
    public List<RoleUserVO> getRoleUsers(Long roleId) {
        // 纯读、零副作用；租户隔离由租户拦截器自动注入（查证结论见 SysRoleMapper#selectUsersByRoleId）。
        // 这里不做「角色是否存在」的显式校验：不存在时 SQL 自然返回空列表，
        // 而 getById 在跨租户角色 id 上会因租户条件返回 null，反而会把「无权限看」与「无成员」
        // 混成同一个 404/报错，前端「谁有这角色」区块只需空列表即可。
        return baseMapper.selectUsersByRoleId(roleId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRoleStatus(Long roleId, Integer status) {
        // 预置（系统内置）角色保护：停用同样属于「修改」，一并拦截
        assertNotPresetRole(roleId);
        SysRole role = new SysRole();
        role.setId(roleId);
        role.setStatus(status);
        role.setUpdateTime(LocalDateTime.now());
        updateById(role);
        log.info("更新角色状态成功: roleId={}, status={}", roleId, status);
    }
}
