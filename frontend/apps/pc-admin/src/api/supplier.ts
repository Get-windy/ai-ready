/**
 * 供应商管理 API
 */
import request from '@/utils/request'

export interface Supplier {
  id: number
  tenantId: number
  supplierCode: string
  supplierName: string
  shortName?: string
  supplierType?: number
  supplierLevel: string
  cooperationStatus: number
  contactPerson?: string
  contactPhone?: string
  email?: string
  address?: string
  province?: string
  city?: string
  bankName?: string
  bankAccount?: string
  taxNumber?: string
  comprehensiveScore: number
  totalPoints: number
  portalStatus: number
  portalAccountId?: string
  createTime?: string
  updateTime?: string
  remark?: string
}

export interface SupplierQuery {
  tenantId?: number
  pageNum?: number
  pageSize?: number
  keyword?: string
  supplierLevel?: string
  cooperationStatus?: number
  portalStatus?: number
}

/**
 * 分页返回体。
 * ⚠️ 后端 `R<PageResult<SupplierDTO>>` 的 PageResult 字段名是 **`list`**（不是 `records`）。
 * 历史上这里写的是 `records`，导致发票表单 / 对账管理的供应商下拉**恒空**
 *（读取 `res.records` 得到 undefined）。两个名字都声明，消费方按 `list || records` 取。
 */
export interface SupplierPageResult {
  list: Supplier[]
  /** @deprecated 后端不返回该字段，仅为兼容旧代码保留 */
  records?: Supplier[]
  total: number
  pageNum?: number
  pageSize?: number
}

export const supplierApi = {
  /** 分页查询供应商 */
  page(params: SupplierQuery): Promise<SupplierPageResult> {
    return request.post('/supplier/page', params)
  },

  /** 获取供应商详情（id 是后端 Long 的字符串形态，故用 number | string） */
  getById(id: number | string): Promise<Supplier> {
    return request.get(`/supplier/${id}`)
  },

  /** 创建供应商 */
  create(data: Partial<Supplier>): Promise<Supplier> {
    return request.post('/supplier', data)
  },

  /**
   * 更新供应商。
   *
   * ⚠️ 后端是 `@PutMapping`（**不带路径变量**）+ `@RequestBody SupplierDTO`，id 走请求体
   * （见 SupplierController#updateSupplier）。原先这里打的是 `PUT /supplier/{id}`，
   * 后端没有该路由 ⇒ 每次「编辑供应商」保存都是 404/405（审计 07 模块 P1 死链）。
   */
  update(id: number | string, data: Partial<Supplier>): Promise<Supplier> {
    return request.put('/supplier', { ...data, id })
  },

  /** 删除供应商 */
  delete(id: number | string): Promise<void> {
    return request.delete(`/supplier/${id}`)
  },

  /**
   * 激活门户。
   *
   * ⚠️ 后端签名是 `@RequestParam String portalAccountId`（query 参数），原先发的是 JSON body
   * ⇒ 必报 400「缺少必填参数 portalAccountId」（审计 07 模块 P1）。同理见 disablePortal。
   */
  activatePortal(id: number | string, portalAccountId?: string): Promise<void> {
    return request.post(`/supplier/${id}/activate-portal`, null, { params: { portalAccountId } })
  },

  /** 禁用门户（后端 `@RequestParam String reason`，走 query；见 activatePortal 注释） */
  disablePortal(id: number | string, reason?: string): Promise<void> {
    return request.post(`/supplier/${id}/disable-portal`, null, { params: { reason } })
  },

  /** 获取供应商绩效记录 */
  getPerformanceHistory(id: number | string): Promise<any> {
    return request.get(`/supplier/${id}/performance/history`)
  },

  /** 获取供应商询价记录 */
  getInquiries(id: number | string): Promise<any> {
    return request.get(`/supplier-portal/inquiries/supplier/${id}`)
  },

  /** 获取供应商积分记录 */
  getPointsRecords(id: number | string): Promise<any> {
    return request.get(`/supplier-portal/points/${id}/records`)
  },

  /** 获取供应商统计信息 */
  getStatistics(): Promise<{
    totalSuppliers: number
    levelACount: number
    activeCooperationCount: number
    portalActivatedCount: number
  }> {
    return request.get('/supplier/statistics')
  },

  /** 导入供应商（批量上传） */
  importSuppliers(data: FormData | any[]): Promise<void> {
    return request.post('/supplier/import', data)
  }
}
