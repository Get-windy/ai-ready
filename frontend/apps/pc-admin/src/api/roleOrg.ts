import request, { type ApiResponse } from '@/utils/request'

/**
 * 角色 × 组织/法人授权（sys_role_org，B7-3）
 *
 * 与 sys_data_scope（部门轴）**并列**的第二条数据轴：部门轴管「行级可见范围」，
 * 本轴管「该角色能在哪些组织/法人下作业」。
 *
 * 两种角色形态 = 同一集合的两种大小：
 *   · 授多个法人 ⇒ 多法人角色（单据页内可切换法人）
 *   · 只授 1 个 ⇒ 单法人角色（页内法人字段锁定只读）
 */
export interface RoleOrgGrant {
  id?: number
  roleId?: number
  /** 组织 id（sys_org.id） */
  orgId: number
  /** 是否可操作：1 可开单/过账 / 0 仅可见（一期统一 1，预留） */
  canOperate?: number
}

export const roleOrgApi = {
  /** 读取角色的组织/法人授权 */
  list(roleId: number | string): Promise<ApiResponse<RoleOrgGrant[]>> {
    return request.get('/role-org/list', { roleId })
  },

  /** 保存角色的组织/法人授权（**全量覆盖**） */
  save(roleId: number | string, orgIds: number[]): Promise<ApiResponse<void>> {
    return request.post(`/role-org/save?roleId=${roleId}`, orgIds)
  },
}

export default roleOrgApi
