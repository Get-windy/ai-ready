/**
 * 移动业务端请求封装。
 *
 * 约定与 mobile-admin 一致：拦截器返回**信封**（`{code,message,data}`），
 * 取载荷用 `unwrap()`；真实前缀 `/api`，开发态由 vite proxy 转发到 core-api。
 *
 * 下面每条路径都已对照后端 Controller 注解核对；后端没有的能力一律不臆造。
 */
import axios from 'axios'
import { useUserStore } from '@/stores/user'

const request = axios.create({
  baseURL: '/api',
  timeout: 15000
})

request.interceptors.request.use(
  (config) => {
    const userStore = useUserStore()
    if (userStore.token) {
      config.headers.Authorization = `Bearer ${userStore.token}`
    }
    return config
  },
  (error) => Promise.reject(error)
)

request.interceptors.response.use(
  (response) => response.data,
  (error) => {
    if (error.response?.status === 401) {
      const userStore = useUserStore()
      userStore.clearSession()
      if (!window.location.pathname.startsWith('/login')) {
        const redirect = window.location.pathname + window.location.search
        window.location.replace(`/login?redirect=${encodeURIComponent(redirect)}`)
      }
    }
    return Promise.reject(error)
  }
)

export const unwrap = (r: any) => (r && r.data !== undefined ? r.data : r)

/** 后端分页返回：{ records, total, current, size } */
export const pageRecords = (r: any): any[] => {
  const d = unwrap(r)
  if (Array.isArray(d)) return d
  return Array.isArray(d?.records) ? d.records : []
}

export const pageTotal = (r: any): number => {
  const d = unwrap(r)
  return Number(d?.total ?? pageRecords(r).length) || 0
}

export const api = {
  auth: {
    /** AuthController:70 `GET /api/auth/captcha` */
    getCaptcha: () => request.get('/auth/captcha'),
    /** AuthController:181 `POST /api/auth/login`（强制图形验证码） */
    login: (data: { username: string; password: string; captcha?: string; captchaKey?: string }) =>
      request.post('/auth/login', data),
    /** AuthController:478 `POST /api/auth/logout` */
    logout: () => request.post('/auth/logout'),
    /** AuthController:535 `GET /api/auth/userinfo` → 角色与权限码 */
    userinfo: () => request.get('/auth/userinfo')
  },

  user: {
    /** ProfileController:48 `GET /api/profile`（返回 id，作为 CRM 的 salesPersonId） */
    getInfo: () => request.get('/profile'),
    /** ProfileController:115 `PUT /api/profile` */
    updateProfile: (data: any) => request.put('/profile', data),
    /** ProfileController:135 `PUT /api/profile/password` */
    changePassword: (data: { oldPassword: string; newPassword: string; confirmPassword: string }) =>
      request.put('/profile/password', data)
  },

  /**
   * ERP 客户档案（同步平台落地的主数据，表 biz_party）。
   * ⚠️ CRM 的 crm_customer 是销售过程主档，移动端客户列表/详情/跟进一律走 crm.customer。
   *    biz_party 是实际交易档案（订单/回款挂它），只能通过 crm_customer.mdPartnerId 关联后查单据。
   * MdCustomerController:154 `GET /api/erp/md/customer/page`
   * MdCustomerController:440 `GET /api/erp/md/customer/{id}`
   */
  mdCustomer: {
    page: (params: any) => request.get('/erp/md/customer/page', { params }),
    detail: (id: string) => request.get(`/erp/md/customer/${id}`),
    search: (keyword: string) =>
      request.get('/erp/md/customer/search', { params: { keyword, partnerType: 'customer' } })
  },

  /**
   * 商品档案（开单选品）。ProductController:62 `GET /api/erp/product/page`
   * 守卫 erp:product:list；返回 `{records}`，字段为 spec（不是 specification）。
   */
  product: {
    page: (params: any) => request.get('/erp/product/page', { params }),
  },

  /**
   * 库存（开单看可用量）。StockController:64 `GET /api/erp/stock/{productId}/{warehouseId}`
   * 守卫 stock:detail；销售员角色已具备。无库存记录时后端返回失败结果，调用方按 0 处理。
   */
  stock: {
    detail: (productId: string, warehouseId: string) =>
      request.get(`/erp/stock/${encodeURIComponent(productId)}/${encodeURIComponent(warehouseId)}`)
  },

  /**
   * 仓库（开单选发货仓库）。
   * 主口径是 ERP 仓库档案（id 即订单 warehouse_id），守卫 wms:list；
   * WMS 映射表为空时由页面回退到 `/wms/warehouse/list-all`（守卫 wms:warehouse:view）。
   */
  warehouse: {
    /** WarehouseController:58 `GET /api/erp/warehouse/list` */
    list: () => request.get('/erp/warehouse/list'),
    /** WMS WarehouseController:78 `GET /api/wms/warehouse/list-all` */
    listAll: () => request.get('/wms/warehouse/list-all'),
  },

  customer: {
    /** CustomerController:37 `GET /api/crm/customer/page` — 支持 salesPersonId/keyword/status/pageNum/pageSize */
    page: (params: any) => request.get('/crm/customer/page', { params }),
    /** CustomerController:51 `GET /api/crm/customer/{id}` */
    getDetail: (id: string) => request.get(`/crm/customer/${id}`),
    /** CustomerController:163 `GET /api/crm/customer/salesPerson/{salesPersonId}`（非分页） */
    bySalesPerson: (salesPersonId: string) => request.get(`/crm/customer/salesPerson/${salesPersonId}`),
    /** CustomerController:232 `GET /api/crm/customer/{customerId}/follows` */
    getFollowUps: (customerId: string) => request.get(`/crm/customer/${customerId}/follows`),
    /** CustomerController:239 `POST /api/crm/customer/{customerId}/follow` */
    addFollowUp: (customerId: string, data: any) =>
      request.post(`/crm/customer/${customerId}/follow`, data),
    /** 公海客户分页：GET /crm/customer/pool/page（未分配，支持区域/渠道） */
    poolPage: (params: any) => request.get('/crm/customer/pool/page', { params }),
    /** 领取公海客户：POST /crm/customer/{id}/claim */
    claim: (id: string) => request.post(`/crm/customer/${id}/claim`)
  },

  followUp: {
    /** CustomerFollowUpController:26 `GET /api/crm/followUp/page` */
    page: (params: any) => request.get('/crm/followUp/page', { params }),
    /** CustomerFollowUpController:52 `POST /api/crm/followUp` */
    create: (data: any) => request.post('/crm/followUp', data)
  },

  opportunity: {
    /** CustomerOpportunityController:32 `GET /api/crm/opportunity/page` */
    page: (params: any) => request.get('/crm/opportunity/page', { params }),
    /** CustomerOpportunityController:46 */
    detail: (id: string) => request.get(`/crm/opportunity/${id}`),
    /** CustomerOpportunityController:203 `customer/{customerId}` */
    byCustomer: (customerId: string) => request.get(`/crm/opportunity/customer/${customerId}`),
    /** CustomerOpportunityController:169 `POST /{id}/advance` */
    advance: (id: string) => request.post(`/crm/opportunity/${id}/advance`),
    /** CustomerOpportunityController:176 `PUT /{id}/stage?stage=` */
    changeStage: (id: string, stage: string) =>
      request.put(`/crm/opportunity/${id}/stage`, null, { params: { stage } }),
    /** CustomerOpportunityController:185 `POST /{id}/win?actualAmount=` */
    win: (id: string, actualAmount?: number) =>
      request.post(`/crm/opportunity/${id}/win`, null, { params: { actualAmount } }),
    /** CustomerOpportunityController:194 `POST /{id}/lose?loseReason=` */
    lose: (id: string, loseReason: string) =>
      request.post(`/crm/opportunity/${id}/lose`, null, { params: { loseReason } }),
    /** CustomerOpportunityController:217 `GET /statistics?salesPersonId=` */
    statistics: (salesPersonId: string) =>
      request.get('/crm/opportunity/statistics', { params: { salesPersonId } })
  },

  quotation: {
    /** QuotationController:37 `GET /api/crm/quotation/page` */
    page: (params: any) => request.get('/crm/quotation/page', { params }),
    /** QuotationController:54 */
    detail: (id: string) => request.get(`/crm/quotation/${id}`),
    /** QuotationController:68 `/{id}/items` */
    items: (id: string) => request.get(`/crm/quotation/${id}/items`),
    /** QuotationController:177 `POST /{id}/submit` */
    submit: (id: string) => request.post(`/crm/quotation/${id}/submit`),
    /** QuotationController:207 `POST /{id}/send?method=`（method 必填：email/wechat/sms/fax/hand_delivery/online） */
    send: (id: string, method = 'email') =>
      request.post(`/crm/quotation/${id}/send`, null, { params: { method } }),
    /** QuotationController:218 `POST /{id}/accept` */
    accept: (id: string) => request.post(`/crm/quotation/${id}/accept`),
    /** QuotationController:334 `GET /statistics` */
    statistics: () => request.get('/crm/quotation/statistics')
  },

  contract: {
    /** ContractController:39 `GET /api/crm/contract/page` */
    page: (params: any) => request.get('/crm/contract/page', { params }),
    /** ContractController:57 */
    detail: (id: string) => request.get(`/crm/contract/${id}`),
    /** ContractController:305 `/{id}/payments` */
    payments: (id: string) => request.get(`/crm/contract/${id}/payments`),
    /** ContractController:377 `GET /statistics` */
    statistics: () => request.get('/crm/contract/statistics')
  },

  visit: {
    /** VisitController:33 `GET /api/crm/visit/plan/page` */
    planPage: (params: any) => request.get('/crm/visit/plan/page', { params }),
    /** VisitController:50 `POST /api/crm/visit/plan` */
    createPlan: (data: any) => request.post('/crm/visit/plan', data),
    /** VisitController:105 `PUT /{id}/cancel` */
    cancelPlan: (id: string) => request.put(`/crm/visit/plan/${id}/cancel`),
    /** VisitController:114 `GET /api/crm/visit/record/page` */
    recordPage: (params: any) => request.get('/crm/visit/record/page', { params }),
    /** VisitController:131 `POST /api/crm/visit/record`（含 location/longitude/latitude） */
    createRecord: (data: any) => request.post('/crm/visit/record', data),
    /** VisitController:171 `GET /api/crm/visit/stats/summary` */
    stats: () => request.get('/crm/visit/stats/summary')
  },

  order: {
    /** SaleOrderController:52 `GET /api/erp/sale/order/page`；无 doc:view-others 时后端自动限本人 */
    page: (params: any) => request.get('/erp/sale/order/page', { params }),
    /** SaleOrderController:91 */
    detail: (id: string) => request.get(`/erp/sale/order/${id}`),
    /**
     * SaleOrderController:104 `POST /api/erp/sale/order`，守卫 sale:order:create。
     * 金额/单价由服务端 PricingService 重新解析；前端传的 unitPrice 只作无价格档案时的兜底。
     */
    create: (data: any) => request.post('/erp/sale/order', data),
    /** SaleOrderController:278 `GET /api/erp/sale/order/pending` */
    pending: (params?: any) => request.get('/erp/sale/order/pending', { params }),
    /** SaleOrderController:223 `POST /{id}/submit`，守卫 sale:order:submit；仅草稿可提交 */
    submit: (id: string) => request.post(`/erp/sale/order/${id}/submit`),
    /** SaleOrderController:250 `POST /{id}/cancel?reason=`，守卫 sale:order:cancel；状态 0~3 可取消 */
    cancel: (id: string, reason?: string) =>
      request.post(`/erp/sale/order/${id}/cancel`, null, { params: { reason } })
  },

  /**
   * 销售出库单（移动端只做「订单转出库」，不重做一套复杂出库表单）。
   * 列表/创建分别守卫 sale:outbound:detail / sale:outbound:create。
   */
  outbound: {
    /** SaleOutboundController:130 `GET /api/erp/sale/outbound/order/{orderId}` */
    byOrder: (orderId: string) => request.get(`/erp/sale/outbound/order/${orderId}`),
    /**
     * SaleOutboundController:156 `POST /api/erp/sale/outbound/from-order/{orderId}`
     * 按「订单量 − 已占用」生成草稿出库单；订单必须已审批(>=2)且未取消(6)。
     */
    createFromOrder: (orderId: string) =>
      request.post(`/erp/sale/outbound/from-order/${orderId}`),
    /** SaleOutboundController:178 `POST /api/erp/sale/outbound/{id}/submit`（草稿→待审批） */
    submit: (id: string) => request.post(`/erp/sale/outbound/${id}/submit`)
  },

  receipt: {
    /** ReceiptController:39 `GET /api/erp/receipt/page` */
    page: (params: any) => request.get('/erp/receipt/page', { params }),
    /** ReceiptController:138 */
    detail: (id: string) => request.get(`/erp/receipt/${id}`),
    /** ReceiptController:179 `GET /api/erp/receipt/order/{orderId}` */
    byOrder: (orderId: string) => request.get(`/erp/receipt/order/${orderId}`)
  },

  /**
   * 打印（与 PC/管理端同一套模板、打印链、任务接口）。
   * 手机端做「本地预览 + 远程打印」，不提供模板编辑；
   * 预览只需 print:format:view，模板列表/打印链/执行各自另有权限。
   */
  print: {
    /** DocumentPrintController:59 `GET /v2/print/documents/{pageCode}/templates` */
    getDocumentTemplates: (pageCode: string) =>
      request.get(`/v2/print/documents/${encodeURIComponent(pageCode)}/templates`),
    /** PrintChainController:101 `GET /v2/print/chains`（page/size + pageCode） */
    getChains: (params: { page: number; size: number; pageCode?: string }) =>
      request.get('/v2/print/chains', { params }),
    /** PrintChainController:92 `GET /v2/print/chains/{id}`（含节点明细） */
    getChain: (id: string) => request.get(`/v2/print/chains/${id}`),
    /**
     * DocumentPrintController:119 `POST /v2/print/documents/{pageCode}/{id}/render`
     * 手机端本地预览：后端按模板渲染完整 HTML，前端用 iframe 呈现，不经过打印客户端。
     * 守卫权限是 print:format:view（基础打印权），不是 print:task:execute。
     * 首次渲染可能触发模板按需补种，给到 30s 余量。
     */
    renderDocument: (pageCode: string, documentId: string, templateId?: number | null) =>
      request.post(
        `/v2/print/documents/${encodeURIComponent(pageCode)}/${encodeURIComponent(documentId)}/render`,
        null,
        { params: templateId ? { templateId } : {}, timeout: 30000 }
      ),
    /**
     * PrintTaskV2Controller:31 `POST /v2/print/tasks/by-chain`
     * ⚠️ 后端要求 tenantId 与 userId 两个请求头**同时**提供，缺一即 400。
     *    两者都是雪花 ID，按字符串透传。
     */
    executeChain: (data: any, userId: string, tenantId: string) =>
      request.post('/v2/print/tasks/by-chain', data, { headers: { userId, tenantId } })
  },

  notification: {
    /** NotificationController:113 `GET /api/notification/page`（参数 type/readStatus/pageNum/pageSize） */
    page: (params: any) => request.get('/notification/page', { params }),
    /** NotificationController:162 → UnreadCountVO，总未读字段是 `total`（不是 count/unreadCount） */
    unreadCount: () => request.get('/notification/unread-count'),
    /** NotificationController:170 `PUT /{id}/read` */
    read: (id: string) => request.put(`/notification/${id}/read`),
    /** NotificationController:181 `PUT /read-all` */
    readAll: () => request.put('/notification/read-all'),
    /** NotificationController:193 `DELETE /{id}` */
    remove: (id: string) => request.delete(`/notification/${id}`)
  }
}

export default api
