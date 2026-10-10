import request from '@/utils/request'

/**
 * 账套（sys_accounting_book，B7-3）。
 *
 * <p>账套是**法人级**的核算主体：必须绑在「公司(法人)」组织上；当前阶段一个租户
 * 只允许启用 1 个账套，其余先建结构、置为未启用。</p>
 */
export interface AccountingBook {
  id: number
  tenantId?: number
  /** 所属法人组织 id（必须是 COMPANY） */
  orgId?: number
  /** 所属法人名称（后端只读给出） */
  orgName?: string
  code: string
  name: string
  /** 会计年度起始（MM-DD，如 01-01） */
  fiscalYearStart?: string
  /** 记账本位币（bas_currency.code） */
  currency?: string
  /** 科目表标识 */
  chartOfAccounts?: string
  /** 状态：1 启用 / 0 未启用 */
  status?: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/**
 * 账套 API（B7-3）。落点在「组织架构」页的「账套管理」页签，不新增平行菜单。
 */
export const accountingBookApi = {
  /** 账套列表（单人单法人阶段通常仅 1 行） */
  list(params?: { status?: number }): Promise<AccountingBook[]> {
    return request.get('/system/accounting-book', params)
  },

  /** 账套详情 */
  getById(id: number): Promise<AccountingBook> {
    return request.get(`/system/accounting-book/${id}`)
  },

  /** 新增账套 */
  create(data: Partial<AccountingBook>): Promise<number> {
    return request.post('/system/accounting-book', data)
  },

  /** 编辑账套 */
  update(id: number, data: Partial<AccountingBook>): Promise<void> {
    return request.put(`/system/accounting-book/${id}`, data)
  },

  /** 启用/停用（后端校验只允许启用 1 个） */
  updateStatus(id: number, status: number): Promise<void> {
    return request.put(`/system/accounting-book/${id}/status`, null, { params: { status } })
  },

  /** 删除账套 */
  delete(id: number): Promise<void> {
    return request.delete(`/system/accounting-book/${id}`)
  },
}

export default accountingBookApi
