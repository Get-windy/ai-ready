package cn.aiedge.base.security;

import cn.aiedge.base.config.SuperAdminConfig;
import cn.aiedge.base.entity.SysPermission;
import cn.aiedge.base.mapper.SysDeptMapper;
import cn.aiedge.base.service.SysPermissionService;
import cn.aiedge.base.service.SysRoleService;
import cn.aiedge.base.service.SysUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * RBAC 权限服务
 * 基于角色的访问控制核心业务逻辑
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class RbacService {

    private final SysUserService userService;
    private final SysRoleService roleService;
    private final SysPermissionService permissionService;
    private final SysDeptMapper deptMapper;
    private final SecurityContext securityContext;
    private final SuperAdminConfig superAdminConfig;

    /**
     * 检查用户是否有权限访问指定 API
     * 
     * @param userId 用户ID
     * @param apiPath API路径
     * @param method HTTP方法
     * @return 是否有权限
     */
    public boolean hasApiPermission(Long userId, String apiPath, String method) {
        // 获取用户所有权限
        List<String> permissionCodes = userService.getUserPermissionCodes(userId);

        // 获取匹配的权限
        // ⚠️ `SysPermission.status` 是「0-正常 / 1-禁用」——这里原写 `1` 并注释成「status=1启用」，
        //    与实际语义相反（见实体字段注释 + `PermissionInitializationConfig:534` 的
        //    `permission.setStatus(0); // 启用`），会让本方法恒判 false。已于 2026-09-19 更正。
        // 📌 现状：**本方法目前没有任何调用方**（全仓 grep 仅此定义），真实鉴权走
        //    `StpInterfaceImpl → UnifiedPermissionCacheService → SysUserServiceImpl#getUserPermissionCodes`。
        //    保留是历史遗留；若确认无用可整体删除。
        List<SysPermission> permissions = permissionService.lambdaQuery()
                .eq(SysPermission::getApiPath, apiPath)
                .eq(SysPermission::getMethod, method)
                .eq(SysPermission::getStatus, 0)
                .list();

        // 检查是否匹配
        return permissions.stream()
                .anyMatch(p -> permissionCodes.contains(p.getPermissionCode()));
    }

    /**
     * 获取用户的所有权限编码
     * 
     * @param userId 用户ID
     * @return 权限编码集合
     */
    public Set<String> getUserPermissionCodes(Long userId) {
        return userService.getUserPermissionCodes(userId).stream()
                .collect(Collectors.toSet());
    }

    /**
     * 获取用户的所有角色编码
     * 
     * @param userId 用户ID
     * @return 角色编码集合
     */
    public Set<String> getUserRoleCodes(Long userId) {
        return userService.getUserRoleCodes(userId).stream()
                .collect(Collectors.toSet());
    }

    /**
     * 检查用户是否是超级管理员
     * 
     * @param userId 用户ID
     * @return 是否是超级管理员
     */
    public boolean isSuperAdmin(Long userId) {
        Set<String> roles = getUserRoleCodes(userId);
        return superAdminConfig.hasSuperAdminRole(roles);
    }

    /**
     * 检查用户是否可以访问指定租户的数据
     * 
     * @param userId 用户ID
     * @param tenantId 租户ID
     * @return 是否可以访问
     */
    public boolean canAccessTenant(Long userId, Long tenantId) {
        // 超级管理员可以访问所有租户
        if (isSuperAdmin(userId)) {
            return true;
        }
        
        // 普通用户只能访问自己所属租户
        Long userTenantId = securityContext.getCurrentTenantId();
        return userTenantId != null && userTenantId.equals(tenantId);
    }

    /**
     * 验证数据权限
     * 
     * @param userId 用户ID
     * @param dataTenantId 数据所属租户ID
     * @param dataCreateBy 数据创建人
     * @param dataScope 数据权限范围 (0-全部 1-本部门 2-本部门及下级 3-仅本人)
     * @return 是否有权限
     */
    public boolean checkDataPermission(Long userId, Long dataTenantId, Long dataCreateBy, Integer dataScope) {
        // 1. 检查租户权限
        if (!canAccessTenant(userId, dataTenantId)) {
            return false;
        }

        // 2. 超级管理员有全部权限
        if (isSuperAdmin(userId)) {
            return true;
        }

        // 3. 根据数据权限范围判断
        if (dataScope == null || dataScope == 0) {
            return true; // 全部数据权限
        }

        // 4. 仅本人数据权限
        if (dataScope == 3) {
            return userId.equals(dataCreateBy);
        }

        // 本部门/本部门及下级需要 dataDeptId 才能判定。
        // 2026-10-01：原先此处「缺参数即放行」是 fail-open —— 拿不到部门就当作有权限，
        // 与「范围越小越安全」的取向相反。改为由创建人反查其部门后交给带 dataDeptId 的重载，
        // 查不到部门时由重载按拒绝处理（dataDeptId 为 null ⇒ 不相等 ⇒ false）。
        Long dataDeptId = null;
        if (dataCreateBy != null) {
            cn.aiedge.base.entity.SysUser creator = userService.getById(dataCreateBy);
            if (creator != null) {
                dataDeptId = creator.getDeptId();
            }
        }
        return checkDataPermission(userId, dataTenantId, dataCreateBy, dataScope, dataDeptId);
    }

    /**
     * 检查数据权限（带数据所属部门）
     *
     * @param userId 当前用户ID
     * @param dataTenantId 数据所属租户ID
     * @param dataCreateBy 数据创建者ID
     * @param dataScope 数据权限范围 (0-全部 1-本部门 2-本部门及下级 3-仅本人)
     * @param dataDeptId 数据所属部门ID
     * @return 是否有权限
     */
    public boolean checkDataPermission(Long userId, Long dataTenantId, Long dataCreateBy, Integer dataScope, Long dataDeptId) {
        // 1. 租户权限 + 管理员检查
        if (!canAccessTenant(userId, dataTenantId)) return false;
        if (isSuperAdmin(userId)) return true;

        // 2. 全部数据权限
        if (dataScope == null || dataScope == 0) return true;

        // 3. 仅本人
        if (dataScope == 3) return userId.equals(dataCreateBy);

        // 4. 本部门数据权限
        if (dataScope == 1) {
            cn.aiedge.base.entity.SysUser user = userService.getById(userId);
            return user != null && dataDeptId != null && dataDeptId.equals(user.getDeptId());
        }

        // 5. 本部门及下级数据权限
        if (dataScope == 2) {
            cn.aiedge.base.entity.SysUser user = userService.getById(userId);
            if (user == null || dataDeptId == null) return false;
            if (dataDeptId.equals(user.getDeptId())) return true;
            // 检查dataDeptId是否为user部门的子部门
            return isDescendantDept(user.getDeptId(), dataDeptId);
        }

        // 4=自定义（需表上下文，本方法无从判定）或未知取值：一律拒绝，不再 fail-open
        log.debug("无法判定的数据权限范围，按拒绝处理: userId={}, dataScope={}", userId, dataScope);
        return false;
    }

    /**
     * 判断子部门是否为目标部门的子孙部门
     */
    private boolean isDescendantDept(Long parentDeptId, Long childDeptId) {
        if (parentDeptId == null || childDeptId == null) return false;
        try {
            // 通过SysDeptMapper查询部门祖先链
            List<cn.aiedge.base.entity.SysDept> depts = deptMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.base.entity.SysDept>()
                    .eq(cn.aiedge.base.entity.SysDept::getParentId, parentDeptId)
                    .eq(cn.aiedge.base.entity.SysDept::getDeleted, 0));
            if (depts == null || depts.isEmpty()) return false;
            for (cn.aiedge.base.entity.SysDept dept : depts) {
                if (dept.getId().equals(childDeptId)) return true;
                if (isDescendantDept(dept.getId(), childDeptId)) return true;
            }
        } catch (Exception e) {
            log.warn("查询部门层级关系失败: parent={}, child={}", parentDeptId, childDeptId, e);
        }
        return false;
    }

    /**
     * 获取用户的菜单树（用于前端路由）
     * 
     * @param userId 用户ID
     * @return 菜单列表
     */
    public List<?> getUserMenus(Long userId) {
        // 获取用户角色
        Set<String> roles = getUserRoleCodes(userId);
        
        // 超级管理员获取所有菜单
        if (superAdminConfig.hasSuperAdminRole(roles)) {
            return permissionService.getPermissionTree(securityContext.getCurrentTenantId());
        }

        // 普通用户获取分配的权限菜单
        return permissionService.getUserPermissions(userId);
    }

    /**
     * 刷新用户权限缓存
     * 
     * @param userId 用户ID
     */
    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public void refreshUserPermissionCache(Long userId) {
        // Sa-Token 会自动刷新权限缓存
        // 如果需要手动清除，可以调用：
        // StpUtil.getSessionByLoginId(userId).delete("Permission_List");
        // StpUtil.getSessionByLoginId(userId).delete("Role_List");
        log.info("用户 {} 权限缓存已刷新", userId);
    }
}