import request, { type ApiResponse, type PageResponse } from '@/utils/request'

// 角色信息
export interface RoleInfo {
  id: number
  tenantId: number
  roleName: string
  roleCode: string
  roleType: number | string
  scope?: string
  dataScope: number
  sort: number
  status: number
  remark: string
  createTime: string
  userCount?: number
}

// 角色查询参数
export interface RoleQuery {
  tenantId?: number
  scope?: string
  roleName?: string
  roleCode?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 继承链节点（depth 0 = 本角色，1 = 直接父角色……） */
export interface RoleLineageNode {
  roleId: string
  roleName?: string
  roleCode?: string
  depth: number
  /** 0=启用 1=停用（sys_role 的 0 是启用） */
  status?: number
  dataScope?: number
}

/**
 * 「有效权限」里的一条授权。
 *
 * ⚠️ 编码/级别等字段的语义**逐维度不同**，由后端按维度填充：
 * · permission：code=权限码，name=权限名，moduleCode=所属模块
 * · menu：code=菜单编码，name=菜单名，extra=下发提示（停用/隐藏）
 * · billType：code=单据类型编码，name=中文名，level=1 查看/2 编辑/3 审核
 * · dataScope：code=规则类型（ALL/DEPT/...），name=目标对象，extra=条件摘要
 * · field：code=表.字段，name=字段名，extra=所属表，visible=1 可见 0 隐藏
 */
export interface EffectiveGrant {
  id?: string
  code?: string
  name?: string
  extra?: string
  moduleCode?: string
  /** null / 缺失 = 本角色直接授权；否则为继承来源角色 */
  sourceRoleId?: string | null
  sourceRoleName?: string
  depth?: number
  /** 来自继承、但运行时并不生效（单据类型 / 数据范围 / 字段权限三个维度专用） */
  inheritedIneffective?: boolean
  level?: number
  visible?: number
}

/** 角色有效权限总览（GET /role/{id}/effective-permission） */
export interface RoleEffectivePermission {
  roleId: string
  roleName?: string
  roleCode?: string
  status?: number
  dataScope?: number
  /** 本角色是否生效：停用角色的有效权限恒为空 */
  effective: boolean
  lineage: RoleLineageNode[]
  permissions: EffectiveGrant[]
  menus: EffectiveGrant[]
  billTypes: EffectiveGrant[]
  dataScopeRules: EffectiveGrant[]
  fieldPermissions: EffectiveGrant[]
}

/**
 * 角色成员（「谁有这角色」——`GET /api/role/{id}/users` 的返回项）。
 *
 * 后端返回的是精简 DTO，**不含密码哈希等敏感字段**；`deptName` 由 `sys_department` LEFT JOIN 得到。
 */
export interface RoleMember {
  id: number | string
  username: string
  realName?: string
  nickname?: string
  phone?: string
  deptId?: number | string
  deptName?: string
  /** sys_user.status：0 = 启用 */
  status?: number
  createTime?: string
}

// 角色API - 修复版
export const roleApi = {
  // 分页查询角色
  getPage(params: RoleQuery): Promise<ApiResponse<PageResponse<RoleInfo>>> {
    return request.get('/role/page', params)
  },

  /**
   * 该角色下的用户成员（「岗位权限」页右栏「谁有这角色」用）。
   *
   * ⚠️ 只读、按角色查人；与「全部操作员」页的分页查询是两条不同口径
   * （那条不支持按角色过滤，故另开此端点）。
   */
  getUsers(id: number): Promise<ApiResponse<RoleMember[]>> {
    return request.get(`/role/${id}/users`)
  },

  // 获取角色详情
  getById(id: number): Promise<ApiResponse<RoleInfo>> {
    return request.get(`/role/${id}`)
  },

  // 创建角色
  create(data: Partial<RoleInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/role', data)
  },

  // 更新角色
  update(id: number, data: Partial<RoleInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/role/${id}`, data)
  },

  // 删除角色
  delete(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/role/${id}`)
  },

  // 更新角色状态
  updateStatus(id: number, status: number): Promise<ApiResponse<boolean>> {
    return request.put(`/role/${id}/status`, null, { params: { status } })
  },

  // 分配权限
  assignPermissions(id: number, permissionIds: number[]): Promise<ApiResponse<boolean>> {
    return request.post(`/role/${id}/permissions`, permissionIds)
  },

  // 分配菜单
  assignMenus(id: number, menuIds: number[]): Promise<ApiResponse<boolean>> {
    return request.post(`/role/${id}/menus`, menuIds)
  },

  // 获取角色权限
  getPermissions(id: number): Promise<ApiResponse<number[]>> {
    return request.get(`/role/${id}/permissions`)
  },

  // 获取角色菜单
  getMenus(id: number): Promise<ApiResponse<number[]>> {
    return request.get(`/role/${id}/menus`)
  },

  // 获取所有角色列表（scope 可选，后端会根据用户上下文自动过滤）
  listAll(scope?: string): Promise<ApiResponse<RoleInfo[]>> {
    const params: Record<string, any> = {}
    if (scope) params.scope = scope
    return request.get('/role/list', params)
  },

  /**
   * 角色「有效权限」总览：该角色最终实际拥有的功能权限/菜单/单据类型/数据范围/字段权限，
   * 并逐条标注来源（本角色 / 继承自哪个角色）。
   *
   * 口径与运行时一致：停用或已删除的祖先角色不参与继承展开，停用角色有效权限恒为空。
   */
  getEffectivePermission(id: number | string): Promise<ApiResponse<RoleEffectivePermission>> {
    return request.get(`/role/${id}/effective-permission`)
  },

  // 从源角色复制权限和菜单
  copyFromRole(id: number, sourceRoleId: number): Promise<ApiResponse<boolean>> {
    return request.post(`/role/${id}/copy-from/${sourceRoleId}`)
  }
}

export default roleApi