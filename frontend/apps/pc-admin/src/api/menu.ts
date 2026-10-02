import request, { type ApiResponse } from '@/utils/request'
import { useUserStore } from '@/stores/user'

// 菜单信息
export interface MenuInfo {
  id: number
  parentId: number
  menuName: string
  menuCode: string
  menuType: number // 0: 目录, 1: 菜单, 2: 按钮
  icon?: string
  path?: string
  component?: string
  permissions?: string
  sortOrder: number
  status: number
  visible: number
  keepAlive?: number
  external?: number
  bizFlowTag?: string
  displayGroup?: number
  linkIcon?: string
  displayMode?: number   // 0=默认, 1=双入口
  listPath?: string      // 双入口列表页路由路径
  tagLabel?: string      // 标签文案：历史/列表/添加
  menuLevel?: number     // 0=租户级, 1=系统级
  remark?: string
  createTime?: string
  updateTime?: string
  children?: MenuInfo[]
}

// 菜单查询参数
export interface MenuQuery {
  menuName?: string
  menuType?: number
  status?: number
}

// 菜单保存请求
export interface MenuSaveRequest {
  parentId: number
  menuName: string
  menuCode: string
  menuType: number
  icon?: string
  path?: string
  component?: string
  permissions?: string
  sortOrder: number
  status: number
  visible: number
  keepAlive?: number
  external?: number
  remark?: string
  bizFlowTag?: string
  displayGroup?: number
  linkIcon?: string
  displayMode?: number
  listPath?: string
  tagLabel?: string
  menuLevel?: number
}

// 菜单更新请求
export interface MenuUpdateRequest extends MenuSaveRequest {
  id: number
}

// 角色菜单分配请求
export interface RoleMenuAssignRequest {
  roleId: number
  menuIds: number[]
}

// 菜单API - 对齐后端 RESTful Controller
export const menuApi = {
  // 获取菜单树（管理用）
  getTree(params?: MenuQuery): Promise<MenuInfo[]> {
    const userStore = useUserStore()
    return request.get('/menu/tree', { ...params, tenantId: userStore.tenantId })
  },

  // 获取菜单列表（扁平）
  getList(tenantId: number | string): Promise<MenuInfo[]> {
    return request.get('/menu/list', { tenantId })
  },

  // 获取菜单详情
  getById(id: number): Promise<ApiResponse<MenuInfo>> {
    return request.get(`/menu/${id}`)
  },

  // 创建菜单
  create(data: MenuSaveRequest): Promise<ApiResponse<MenuInfo>> {
    return request.post('/menu', data)
  },

  // 更新菜单
  update(id: number, data: MenuSaveRequest): Promise<ApiResponse<MenuInfo>> {
    return request.put(`/menu/${id}`, data)
  },

  // 删除菜单
  delete(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/menu/${id}`)
  },

  // 更新菜单状态
  updateStatus(id: number, status: number): Promise<ApiResponse<void>> {
    return request.put(`/menu/${id}/status`, null, { params: { status } })
  },

  // 更新菜单排序
  updateSort(id: number, sort: number): Promise<ApiResponse<void>> {
    return request.put(`/menu/${id}/sort`, null, { params: { sort } })
  },

  // 验证菜单编码是否存在
  validateMenuCode(menuCode: string, tenantId: number, excludeId?: number): Promise<ApiResponse<boolean>> {
    const params: Record<string, any> = { menuCode, tenantId }
    if (excludeId !== undefined) params.excludeId = excludeId
    return request.get('/menu/check-code', params)
  },

  // 获取用户菜单树
  getUserMenus(userId?: number): Promise<ApiResponse<MenuInfo[]>> {
    const params: Record<string, any> = {}
    if (userId) params.userId = userId
    return request.get('/menu/user/tree', params)
  },

  // 按客户端类型获取用户菜单（动态路由用）
  getUserClientMenus(clientType: string, userId?: number, tenantId?: number): Promise<ApiResponse<MenuInfo[]>> {
    const params: Record<string, any> = {}
    if (userId) params.userId = userId
    if (tenantId) params.tenantId = tenantId
    return request.get(`/menu/user/client/${clientType}`, params)
  },

  // 获取子菜单列表
  getChildren(parentId: number, tenantId: number): Promise<ApiResponse<MenuInfo[]>> {
    return request.get(`/menu/children/${parentId}`, { tenantId })
  },

  // Mega Menu: 获取两级授权过滤后的用户菜单树
  getMegaMenus(clientType: string, userId?: number, tenantId?: number): Promise<ApiResponse<MenuInfo[]>> {
    const params: Record<string, any> = {}
    if (userId) params.userId = userId
    if (tenantId) params.tenantId = tenantId
    return request.get(`/menu/user/mega/${clientType}`, params)
  },

  // 租户菜单授权
  // 注意：拦截器已把 `Result` 拆包 → 直接拿到 id 数组本体；且 JacksonConfig 把 Long 序列化为
  // **字符串**（live 实测 id 形如 "90006"），故这里的类型按 string[] 声明，消费方不要 Number()。
  getTenantMenuIds(tenantId: number | string): Promise<string[]> {
    return request.get(`/tenant-menu/${tenantId}`)
  },
  /**
   * 全量覆盖某租户的授权菜单。
   * 入参保持 `number | string` 原样：Jackson 可把 `["80601"]` 反序列化为 `List<Long>`，
   * 用字符串提交可避免 Number() 对雪花 ID 的精度丢失。
   */
  assignTenantMenus(tenantId: number | string, menuIds: Array<number | string>): Promise<void> {
    return request.put(`/tenant-menu/${tenantId}`, menuIds)
  },
  removeTenantMenus(tenantId: number, menuIds: number[]): Promise<ApiResponse<void>> {
    return request.delete(`/tenant-menu/${tenantId}/remove`, { data: menuIds })
  }
}

export default menuApi