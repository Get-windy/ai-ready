import request, { type ApiResponse } from '@/utils/request'

/** 角色 ID：可能与雪花 ID 同量级，**一律按字符串传递**，避免 JS Number 丢精度 */
type RoleId = string | number

/**
 * 角色继承（Odoo 的 `res.groups.implied_ids` 等价物）。
 *
 * <p>语义：`childRoleId` **继承** `parentRoleId` 的全部权限 —— 子角色自身不配这些权限，
 * 也能拿到。后端接口早已存在（`RoleInheritanceController`），2026-09-27 才补上前端入口。</p>
 *
 * <p>后端在写入侧做了**环检测**（A→B 再加 B→A 会 400），因为继承链是递归展开的，
 * 成环会让鉴权栈溢出。</p>
 */
export const roleInheritanceApi = {
  /** 该角色继承的全部父角色 ID */
  getParents(childRoleId: RoleId): Promise<ApiResponse<RoleId[]>> {
    return request.get(`/role-inheritance/parents/${childRoleId}`)
  },

  /** 该角色被哪些角色继承（子角色） */
  getChildren(parentRoleId: RoleId): Promise<ApiResponse<RoleId[]>> {
    return request.get(`/role-inheritance/children/${parentRoleId}`)
  },

  /** 设置「childRoleId 继承 parentRoleId」。后端用 @RequestParam，故参数走 query string */
  set(parentRoleId: RoleId, childRoleId: RoleId): Promise<ApiResponse<null>> {
    return request.post(
      `/role-inheritance?parentRoleId=${encodeURIComponent(String(parentRoleId))}&childRoleId=${encodeURIComponent(String(childRoleId))}`,
    )
  },

  /** 取消继承 */
  remove(parentRoleId: RoleId, childRoleId: RoleId): Promise<ApiResponse<null>> {
    return request.delete(
      `/role-inheritance?parentRoleId=${encodeURIComponent(String(parentRoleId))}&childRoleId=${encodeURIComponent(String(childRoleId))}`,
    )
  },
}
