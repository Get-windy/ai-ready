package cn.aiedge.base.service;

import cn.aiedge.base.dto.RoleUserVO;
import cn.aiedge.base.entity.SysRole;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 角色服务接口
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
public interface SysRoleService extends IService<SysRole> {

    /**
     * 创建角色
     */
    Long createRole(SysRole role);

    /**
     * 更新角色
     */
    void updateRole(SysRole role);

    /**
     * 删除角色
     */
    void deleteRole(Long roleId);

    /**
     * 分配权限
     */
    void assignPermissions(Long roleId, List<Long> permissionIds);

    /**
     * 分配菜单
     */
    void assignMenus(Long roleId, List<Long> menuIds);

    /**
     * 分页查询角色
     */
    Page<SysRole> pageRoles(Page<SysRole> page, Long tenantId, String roleName, Integer status);

    /**
     * 获取角色权限列表
     */
    List<Long> getRolePermissionIds(Long roleId);

    /**
     * 获取角色菜单列表
     */
    List<Long> getRoleMenuIds(Long roleId);

    /**
     * 获取用户角色列表
     */
    List<SysRole> getUserRoles(Long userId);

    /**
     * 获取角色下的用户成员列表（「谁有这角色」）。
     *
     * <p>只读；租户隔离由 MyBatis-Plus 租户拦截器自动注入，详见
     * {@code SysRoleMapper#selectUsersByRoleId} 的注释。</p>
     *
     * @param roleId 角色ID
     * @return 该角色下的用户精简信息，按用户ID升序；角色不存在或无成员时返回空列表
     */
    List<RoleUserVO> getRoleUsers(Long roleId);

    /**
     * 启用/禁用角色
     */
    void updateRoleStatus(Long roleId, Integer status);

    /**
     * 复制角色权限（从源角色复制到目标角色）
     *
     * @param targetRoleId 目标角色ID
     * @param sourceRoleId 源角色ID
     */
    void copyPermissions(Long targetRoleId, Long sourceRoleId);
}