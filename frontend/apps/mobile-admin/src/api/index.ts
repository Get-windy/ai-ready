/**
 * 移动端统一请求封装
 *
 * ⚠️ 2026-10-02 修正：原 baseURL 指向一个后端并不存在的旧版管理端前缀
 *    （形如 v1/admin，backend 全仓 grep `@RequestMapping` 无命中），导致移动端除审批列表外的所有接口 404。
 *    这里 baseURL 改为真实的 `/api`，与 pc-admin 的 utils/request.ts 一致；开发态由 vite proxy
 *    把 `/api` 转发到 core-api。
 *
 * 下列每条路径均逐条核对后端 Controller 注解（非经验猜测）；无对应能力的端点已显式标注，
 * 并在调用时抛出错误，绝不伪造返回、绝不打到不存在的路径上假装成功。
 */

import axios from 'axios'
import { showToast } from 'vant'
import { useUserStore } from '@/stores/user'

const request = axios.create({
  baseURL: '/api',
  timeout: 10000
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

/** 403 toast 节流时间戳（跨请求共享） */
let last403ToastAt = 0

request.interceptors.response.use(
  (response) => response.data,
  (error) => {
    if (error.response?.status === 401) {
      // 401 只清本地会话，**不要**再调 /auth/logout：
      // 未登录时该端点本身会 403，会形成「401 → logout → 403」的连锁报错。
      const userStore = useUserStore()
      userStore.clearSession()
      if (!window.location.pathname.startsWith('/login')) {
        const redirect = window.location.pathname + window.location.search
        window.location.replace(`/login?redirect=${encodeURIComponent(redirect)}`)
      }
    } else if (error.response?.status === 403) {
      // 403 统一提示“没有权限”，不让页面把权限不足吞成“暂无数据”。
      // 节流 3 秒，避免一个页面并发多个请求时刷屏；页面 catch 仍可自行处理。
      const now = Date.now()
      if (now - last403ToastAt > 3000) {
        last403ToastAt = now
        const body = error.response?.data
        const msg = (typeof body === 'string' ? body : body?.message) || '没有权限执行该操作'
        showToast(msg)
      }
    }
    return Promise.reject(error)
  }
)

/** 后端确实没有对应能力时的统一显式失败：宁可报错，也不静默假成功 */
function notImplemented(name: string): never {
  throw new Error(`[mobile-admin] 后端未提供该接口能力：${name}（详见 api/index.ts 注释）`)
}

/**
 * 取响应载荷。本模块的拦截器返回的是**信封**（`{code, message, data}`）而不是 data 本身
 * —— 与 pc-admin 的 `utils/request.ts`（已解包）**约定相反**，两处不要串用。
 *
 * 之所以写成防御式的"有 data 就取 data、没有就用原值"：本仓既有接口都带信封，
 * 但 `dashboard/index.vue` 早已这么写（`unwrap`），沿用同一写法可避免某天后端
 * 改成直接返回载荷时静默拿到 `undefined`（本仓被"再写一层 .data"咬过多次）。
 */
export const unwrap = (r: any) => (r && r.data !== undefined ? r.data : r)

/** 分页载荷：兼容 `{records}` / 裸数组 / 信封 */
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
    /**
     * 后端 AuthController:178 `POST /api/auth/login`。
     * 该端点强制校验图形验证码（AuthController:187，缺 captcha/captchaKey 直接 401），
     * 移动端登录页已补「获取验证码」流程。
     */
    login: (data: { username: string; password: string; captcha?: string; captchaKey?: string }) =>
      request.post('/auth/login', data),
    /** AuthController `GET /api/auth/captcha` → { img, uuid } */
    getCaptcha: () => request.get('/auth/captcha'),
    /** AuthController:376 `POST /api/auth/select-tenant`（多企业账号：selectToken + tenantId） */
    selectTenant: (data: { selectToken: string; tenantId: string }) =>
      request.post('/auth/select-tenant', data),
    /** AuthController:475 `POST /api/auth/logout` */
    logout: () => request.post('/auth/logout'),
    /** AuthController:503 `POST /api/auth/refresh`（原 `/auth/refresh-token` 后端不存在） */
    refreshToken: () => request.post('/auth/refresh')
  },

  /**
   * 审批端点：后端没有 `/api/approvals/**`，真实能力全部在 WorkflowController（@RequestMapping("/api/workflow")）。
   * 更完整的封装见 `@/api/workflow`，这里保留同名方法仅为兼容既有调用点。
   */
  approval: {
    /** WorkflowController:302 `GET /api/workflow/pending`（我的待办） */
    getList: (params?: any) => request.get('/workflow/pending', { params }),
    /** WorkflowController:284 `GET /api/workflow/instance/detail?instanceId=`（按实例 ID） */
    getDetail: (id: string) => request.get('/workflow/instance/detail', { params: { instanceId: id } }),
    /** WorkflowController:495 `POST /api/workflow/{instanceId}/approve` */
    approve: (id: string, data?: any) => request.post(`/workflow/${id}/approve`, data ?? {}),
    /** WorkflowController:514 `POST /api/workflow/{instanceId}/reject`，body `{ comment }` */
    reject: (id: string, reason: string) => request.post(`/workflow/${id}/reject`, { comment: reason }),
    /** WorkflowController:358 `GET /api/workflow/pending/count` */
    getPendingCount: () => request.get('/workflow/pending/count'),
    /** WorkflowController:340 `GET /api/workflow/my-applications`（我发起的） */
    getMyApprovals: (params?: any) => request.get('/workflow/my-applications', { params }),
    /** WorkflowController:322 `GET /api/workflow/approved`（我的已办） */
    getHistory: (params?: any) => request.get('/workflow/approved', { params })
  },

  /**
   * ERP 客户档案（外链同步平台落地的 biz_party，当前库有 3496 个客户）。
   * ⚠️ `/crm/customer/page` 读的是 crm_customer，同步平台并不写这张表 ⇒ 移动端客户页
   *    必须改读这里，否则永远显示“没有符合条件的客户”。
   * MdCustomerController:154 `GET /api/erp/md/customer/page`（partnerType=customer）
   * MdCustomerController:440 `GET /api/erp/md/customer/{id}`
   */
  mdCustomer: {
    page: (params?: any) => request.get('/erp/md/customer/page', { params }),
    detail: (id: string) => request.get(`/erp/md/customer/${id}`),
    /** MdCustomerController:563 `POST /api/erp/md/customer/{id}/follow`（ERP 客户跟进） */
    addFollow: (id: string, data: any) => request.post(`/erp/md/customer/${id}/follow`, data)
  },

  customer: {
    /** CustomerController:37 `GET /api/crm/customer/page` */
    getList: (params?: any) => request.get('/crm/customer/page', { params }),
    /** CustomerController:51 `GET /api/crm/customer/{id}` */
    getDetail: (id: string) => request.get(`/crm/customer/${id}`),
    /** CustomerController:232 `GET /api/crm/customer/{customerId}/follows` */
    getFollowUps: (id: string) => request.get(`/crm/customer/${id}/follows`),
    /** CustomerController:239 `POST /api/crm/customer/{customerId}/follow` */
    addFollowUp: (id: string, data: any) => request.post(`/crm/customer/${id}/follow`, data),
    /** CustomerOpportunityController:203 `GET /api/crm/opportunity/customer/{customerId}` */
    getOpportunities: (id: string) => request.get(`/crm/opportunity/customer/${id}`),
    /** CustomerController:251 `GET /api/crm/customer/{customerId}/orders` */
    getOrders: (id: string) => request.get(`/crm/customer/${id}/orders`),
    /**
     * CustomerController:37 `GET /api/crm/customer/page?keyword=`。
     * 说明：后端 `/crm/customer/list` 虽接收 keyword 但未透传（等于全量），故这里改用 page 端点。
     */
    search: (keyword: string) => request.get('/crm/customer/page', { params: { keyword, pageNum: 1, pageSize: 20 } })
  },

  order: {
    /** SaleOrderController:45 `GET /api/erp/sale/order/page` */
    getList: (params?: any) => request.get('/erp/sale/order/page', { params }),
    /** SaleOrderController:79 `GET /api/erp/sale/order/{id}` */
    getDetail: (id: string) => request.get(`/erp/sale/order/${id}`),
    /** SaleOrderController:63 `GET /api/erp/sale/order/stats` */
    getStatistics: (params?: any) => request.get('/erp/sale/order/stats', { params }),
    /** ⚠️ 后端无「今日订单」专用端点（已核实 SaleOrderController 全部映射） */
    getTodayOrders: () => notImplemented('GET 今日订单'),
    /** SaleOrderController:172 `GET /api/erp/sale/order/pending` */
    getPendingOrders: (params?: any) => request.get('/erp/sale/order/pending', { params }),
    /** SaleOrderController:223 `POST /{id}/submit` */
    submit: (id: string) => request.post(`/erp/sale/order/${id}/submit`),
    /** SaleOrderController:232 `POST /{id}/approve` */
    approve: (id: string) => request.post(`/erp/sale/order/${id}/approve`),
    /** SaleOrderController:244 `POST /{id}/reject?reason=`（后端是 RequestParam，不是 body） */
    reject: (id: string, reason: string) =>
      request.post(`/erp/sale/order/${id}/reject`, null, { params: { reason } }),
    /** SaleOrderController:253 `POST /{id}/cancel?reason=`（reason 可选） */
    cancel: (id: string, reason?: string) =>
      request.post(`/erp/sale/order/${id}/cancel`, null, { params: reason ? { reason } : {} }),
    /** SaleOrderController:262 `POST /{id}/ship?warehouseId=`（warehouseId 必填） */
    ship: (id: string, warehouseId: string) =>
      request.post(`/erp/sale/order/${id}/ship`, null, { params: { warehouseId } }),
    /** SaleOrderController:268 `POST /{id}/payment?amount=` */
    payment: (id: string, amount: number) =>
      request.post(`/erp/sale/order/${id}/payment`, null, { params: { amount } })
  },

  dashboard: {
    /** DashboardController:41 `GET /api/dashboard/stats`（原 `/dashboard/kpi` 不存在） */
    getKpiData: () => request.get('/dashboard/stats'),
    /**
     * `GET /api/dashboard/trend`（销售/采购/毛利按日趋势）。
     * @param days 天数（含今天），1~92，默认 7；2026-10-02 起后端支持该入参
     */
    getSalesData: (params?: { days?: number }) => request.get('/dashboard/trend', { params }),
    /** `GET /api/dashboard/rankings`（商品/客户/员工销售排行；2026-10-02 Layer 3 新增） */
    getRankings: (params: { type: 'product' | 'customer' | 'employee'; range?: 'today' | 'month'; limit?: number }) =>
      request.get('/dashboard/rankings', { params }),
    /** DashboardController:187 `GET /api/dashboard/todos`（含待审批 + 库存预警，非纯审批） */
    getPendingApprovals: () => request.get('/dashboard/todos'),
    /** ⚠️ 后端无「最近动态」端点（DashboardController 仅 stats/trend/todos/alerts/rankings） */
    getRecentActivities: () => notImplemented('GET 最近动态'),
    /** DashboardController:229 `GET /api/dashboard/alerts` */
    getAlerts: () => request.get('/dashboard/alerts')
  },

  /**
   * ⚠️ 后端没有 `/api/statistics/**` 能力。报表侧真实端点是：
   *   ReportController:44 `GET /api/report/list`、:63 `GET /api/report/{reportId}`、:279 `/categories`
   *   ReportAnalyticsController:193 `GET /api/report/analytics/{reportId}/overview`
   * 移动端「统计分析」页当前为纯本地假数据，未接后端；此处不臆造端点。
   */
  statistics: {
    getSalesStats: (_params?: any) => notImplemented('销售统计'),
    getCustomerStats: (_params?: any) => notImplemented('客户统计'),
    getOrderStats: (_params?: any) => notImplemented('订单统计'),
    getPerformanceStats: (_params?: any) => notImplemented('业绩统计')
  },

  /**
   * 打印（与 PC 端同一套模板/打印链/任务接口）。
   * 手机端做「本地预览 + 远程打印」，不提供模板编辑。
   */
  print: {
    /** 该页面已发布模板：GET /v2/print/documents/{pageCode}/templates */
    getDocumentTemplates: (pageCode: string) =>
      request.get(`/v2/print/documents/${encodeURIComponent(pageCode)}/templates`),
    /** 打印链分页：GET /v2/print/chains（page/size + pageCode） */
    getChains: (params: { page: number; size: number; pageCode?: string }) =>
      request.get('/v2/print/chains', { params }),
    /** 打印链详情（含节点/打印机） */
    getChain: (id: string) => request.get(`/v2/print/chains/${id}`),
    /** 按单据渲染打印内容（先预览再打印）：POST /v2/print/documents/{pageCode}/{id}/render */
    renderDocument: (pageCode: string, documentId: string, templateId?: number | null) =>
      request.post(
        `/v2/print/documents/${encodeURIComponent(pageCode)}/${encodeURIComponent(documentId)}/render`,
        null,
        // 首次渲染可能触发模板按需补种，默认 10s 容易把预览误判为失败
        { params: templateId ? { templateId } : {}, timeout: 30000 }
      ),
    /** 执行打印链：POST /v2/print/tasks/by-chain（需 userId 请求头） */
    executeChain: (data: any, userId: string, tenantId: string) =>
      request.post('/v2/print/tasks/by-chain', data, { headers: { userId, tenantId } })
  },

  /** 站内消息（NotificationController） */
  notification: {
    page: (params?: any) => request.get('/notification/page', { params }),
    unreadCount: () => request.get('/notification/unread-count'),
    read: (id: string) => request.put(`/notification/${id}/read`),
    readAll: () => request.put('/notification/read-all')
  },

  user: {
    /**
     * SysUserController:195 `GET /api/user/page`（租户用户分页）。
     * 返回字段有限：id/username/nickname/realName/phone/avatar/status/deptId/isTenantAdmin
     * —— **不含角色名与部门名**（列表 DTO 就没有），故页面不能按角色/部门名筛选或展示。
     */
    getList: (params?: any) => request.get('/user/page', { params }),
    /** SysUserController:223 `GET /api/user/{id}` */
    getDetail: (id: string) => request.get(`/user/${id}`),
    /** ProfileController:33 `GET /api/profile`（原 `/user/info` 不存在；返回 id/username/nickname/avatar/phone/roleNames） */
    getInfo: () => request.get('/profile'),
    /** ProfileController:60 `PUT /api/profile` */
    updateProfile: (data: any) => request.put('/profile', data),
    /** ProfileController:134 `PUT /api/profile/password` */
    changePassword: (data: { oldPassword: string; newPassword: string; confirmPassword: string }) =>
      request.put('/profile/password', data),
    /** SysUserController:143 `POST /api/user` */
    create: (data: any) => request.post('/user', data),
    /** SysUserController:157 `PUT /api/user/{id}` */
    update: (id: string, data: any) => request.put(`/user/${id}`, data),
    /** SysUserController:333 `PUT /api/user/{id}/status?status=` */
    updateStatus: (id: string, status: number) =>
      request.put(`/user/${id}/status`, null, { params: { status } }),
    /** SysUserController:260 `PUT /api/user/{id}/password/reset?newPassword=` */
    resetPassword: (id: string, newPassword: string) =>
      request.put(`/user/${id}/password/reset`, null, { params: { newPassword } }),
    /** ProfileController:158/180 个人偏好 */
    getPreferences: () => request.get('/profile/preferences'),
    updatePreferences: (data: any) => request.put('/profile/preferences', data),
    /** PermissionController:36 `GET /api/user-permission/current/permissions` */
    getPermissions: () => request.get('/user-permission/current/permissions'),
    /** ⚠️ 后端无当前用户统计端点 */
    getStatistics: () => notImplemented('当前用户统计')
  }
}

export default api
