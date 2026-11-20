/**
 * 商城售后 / 发票申请接口（独立模块）。
 *
 * 为什么单独建实例而不复用 `api/index.ts`：该文件与并行任务共管，本期不改它。
 * 请求头/租户头/401 处理与主实例保持同一口径：
 *  · 认证头必须是 `Authorization: Bearer <token>`（后端 sa-token token-name 是 Authorization）；
 *  · 必须带 `X-Tenant-Id`，否则后端无法确定「逛的是哪家店」；
 *  · 响应拦截器把信封解开 —— 调用方拿到的就是 `{ success, code, message, data }`。
 */
import axios from 'axios'
import { useUserStore } from '@/stores/user'
import { currentShopTenantId } from '@/utils/shop'

/** 售后申请（后端 AfterSaleDTO） */
export interface AfterSaleItem {
  id: number | string
  orderId: number | string
  orderNo?: string
  /** RETURN=退货，EXCHANGE=换货 */
  type: string
  reason: string
  description?: string | null
  /** PENDING/PROCESSING/COMPLETED/REJECTED（以后端返回值为准） */
  status: string
  createdAt?: string
}

/** 发票申请（后端 InvoiceDTO） */
export interface InvoiceItem {
  id: number | string
  orderId: number | string
  orderNo?: string
  /** NORMAL=普通发票，SPECIAL=专用发票 */
  invoiceType: string
  title: string
  taxNo?: string | null
  bankAccount?: string | null
  addressPhone?: string | null
  email: string
  amount: number
  /** PENDING/ISSUED/REJECTED（以后端返回值为准） */
  status: string
  createdAt?: string
}

export interface CreateAfterSalePayload {
  orderId: number | string
  type: 'RETURN' | 'EXCHANGE'
  reason: string
  description?: string
}

export interface CreateInvoicePayload {
  orderId: number | string
  invoiceType: 'NORMAL' | 'SPECIAL'
  title: string
  taxNo?: string
  bankAccount?: string
  addressPhone?: string
  email: string
}

interface PageParams {
  pageNum?: number
  pageSize?: number
  status?: string
}

/** 与 api/index.ts 同样的类型对齐：拦截器已解包，resolve 出来就是业务体信封。 */
interface HttpClient {
  get<T = any>(url: string, config?: any): Promise<T>
  post<T = any>(url: string, data?: any, config?: any): Promise<T>
}

const http = axios.create({
  baseURL: '/api/v1/mall',
  timeout: 10000
})

http.interceptors.request.use(
  (config: any) => {
    const userStore = useUserStore()
    if (userStore.token) {
      config.headers.Authorization = `Bearer ${userStore.token}`
    }
    const tenantId = currentShopTenantId()
    if (tenantId) {
      config.headers['X-Tenant-Id'] = tenantId
    }
    return config
  },
  (error: any) => Promise.reject(error)
)

http.interceptors.response.use(
  (response: any) => response.data,
  (error: any) => {
    if (error.response?.status === 401) {
      const userStore = useUserStore()
      userStore.logout()
      const currentPath = window.location.pathname
      if (currentPath !== '/login' && currentPath !== '/register') {
        window.location.href = '/login?redirect=' + encodeURIComponent(currentPath)
      }
    }
    return Promise.reject(error)
  }
)

const request = http as unknown as HttpClient

export const afterSaleApi = {
  /** 售后申请列表：返回 PageResult<AfterSaleDTO> */
  list: (params: PageParams = {}) => request.get('/after-sales', { params }),
  /** 售后申请详情 */
  getDetail: (id: string | number) => request.get(`/after-sales/${id}`),
  /** 提交售后申请（状态以后端返回值为准） */
  create: (data: CreateAfterSalePayload) => request.post('/after-sales', data)
}

export const invoiceApi = {
  /** 发票申请列表：返回 PageResult<InvoiceDTO> */
  list: (params: PageParams = {}) => request.get('/invoices', { params }),
  /** 发票申请详情 */
  getDetail: (id: string | number) => request.get(`/invoices/${id}`),
  /** 提交发票申请：金额由后端按订单总额写入，前端不传 */
  create: (data: CreateInvoicePayload) => request.post('/invoices', data)
}

/** 把后端 `/orders` 的 PageResult 安全取成数组（列表接口翻页结构统一） */
export function readRecords<T = any>(res: any): T[] {
  return res?.data?.records ?? (Array.isArray(res?.data) ? res.data : [])
}

/** 从错误对象里取出后端 message，取不到时用兜底文案 */
export function readErrorMessage(err: any, fallback: string): string {
  return err?.response?.data?.message || err?.message || fallback
}
