import request, { type ApiResponse, type PageResponse } from '@/utils/request'

/**
 * 组织类型词表（与后端 OrgType 一一对应）。
 */
export type OrgTypeCode = 'COMPANY' | 'BRANCH' | 'STORE' | 'WAREHOUSE' | 'DEPT'

/** 组织类型下拉选项（标签与后端 OrgType 的中文名一致）。 */
export const ORG_TYPE_OPTIONS: Array<{ label: string, value: OrgTypeCode }> = [
  { label: '公司(法人)', value: 'COMPANY' },
  { label: '分公司', value: 'BRANCH' },
  { label: '门店', value: 'STORE' },
  { label: '仓库', value: 'WAREHOUSE' },
  { label: '部门', value: 'DEPT' },
]

/**
 * 组织信息（sys_org，B7-1）。
 */
export interface OrgInfo {
  id: number
  tenantId?: number
  code: string
  name: string
  parentId?: number
  parentName?: string
  orgType: OrgTypeCode
  orgTypeLabel?: string
  levelPath?: string
  level?: number
  isLegalEntity?: boolean
  legalEntityId?: number
  legalEntityName?: string
  legalPerson?: string
  taxNo?: string
  regAddress?: string
  invoiceTitle?: string
  bankName?: string
  bankAccount?: string
  status?: number
  sortNo?: number
  remark?: string
  children?: OrgInfo[]
  createTime?: string
  updateTime?: string
}

/**
 * 「组织 + 部门」合并树节点（后端 OrgTreeNodeVO）。
 *
 * <p>A 案：sys_org 与 sys_department 各有父子关系、两表间无外键，合并树用一个虚拟根
 * （nodeType=ROOT）同时挂两棵子树；key 带类型前缀区分同号 id。</p>
 */
export interface OrgTreeNode {
  key: string
  id: number
  nodeType: 'ROOT' | 'ORG' | 'DEPT'
  name: string
  code?: string
  orgType?: OrgTypeCode
  orgTypeLabel?: string
  isLegalEntity?: boolean
  legalEntityId?: number
  legalEntityName?: string
  status?: number
  sortNo?: number
  parentKey?: string
  children?: OrgTreeNode[]
}

/** 「我的组织」下拉选项（B7-2）。 */
export interface MyOrgOption {
  id: number
  name: string
  code?: string
  orgType?: OrgTypeCode
  isDefault?: boolean
}

/** 组织查询参数（分页固定 pageNum/pageSize）。 */
export interface OrgQuery {
  code?: string
  name?: string
  orgType?: OrgTypeCode
  parentId?: number
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 用户组织授权。 */
export interface UserOrgAuth {
  userId: number
  orgIds: number[]
  defaultOrgId?: number
  items: Array<{
    orgId: number
    orgName?: string
    orgCode?: string
    orgType?: OrgTypeCode
    isDefault?: boolean
  }>
}

/**
 * 组织 API（B7-1）。
 *
 * <p>落点在既有「组织架构」页（菜单 80627），不新增平行菜单。</p>
 */
export const orgApi = {
  /** 组织树（仅组织） */
  getTree(params?: { status?: number }): Promise<OrgInfo[]> {
    return request.get('/system/org/tree', params)
  },

  /**
   * 我的组织（当前用户可选的业务组织，B7-2）。
   *
   * <p>与 getTree 不同：只需登录，不要求「组织管理」权限 —— 业务操作员（如销售）
   * 在单据头选组织 / 列表按组织筛选时使用；可见范围 = 该用户被授权的组织。</p>
   */
  getMyOrgs(): Promise<MyOrgOption[]> {
    return request.get('/system/org/my-orgs')
  },

  /** 组织 + 部门合并树 */
  getMergedTree(params?: { status?: number }): Promise<OrgTreeNode[]> {
    return request.get('/system/org/merged-tree', params)
  },

  /** 组织分页 */
  getPage(params: OrgQuery): Promise<ApiResponse<PageResponse<OrgInfo>>> {
    return request.get('/system/org/page', params)
  },

  /** 组织详情 */
  getById(id: number): Promise<OrgInfo> {
    return request.get(`/system/org/${id}`)
  },

  /** 解析所属法人（一条查询定死） */
  resolveLegalEntity(id: number): Promise<number> {
    return request.get(`/system/org/${id}/legal-entity`)
  },

  /** 新建组织 */
  create(data: Partial<OrgInfo>): Promise<number> {
    return request.post('/system/org', data)
  },

  /** 更新组织 */
  update(id: number, data: Partial<OrgInfo>): Promise<void> {
    return request.put(`/system/org/${id}`, data)
  },

  /** 删除组织（引用保护在后端） */
  delete(id: number): Promise<void> {
    return request.delete(`/system/org/${id}`)
  },

  /** 启停 */
  updateStatus(id: number, status: number): Promise<void> {
    return request.put(`/system/org/${id}/status`, null, { params: { status } })
  },

  /** 排序 */
  updateSort(id: number, sortNo: number): Promise<void> {
    return request.put(`/system/org/${id}/sort`, null, { params: { sortNo } })
  },

  /** 移动组织到新的上级 */
  move(id: number, parentId: number): Promise<void> {
    return request.put(`/system/org/${id}/move`, null, { params: { parentId } })
  },

  /** 读取用户组织授权 */
  getUserOrgs(userId: number): Promise<UserOrgAuth> {
    return request.get(`/system/org/auth/users/${userId}`)
  },

  /** 保存用户组织授权 */
  assignUserOrgs(userId: number, data: { orgIds: number[], defaultOrgId?: number }): Promise<void> {
    return request.put(`/system/org/auth/users/${userId}`, data)
  },
}

export default orgApi
