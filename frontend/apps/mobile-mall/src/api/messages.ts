import axios from 'axios'
import { useUserStore } from '@/stores/user'
import { currentShopTenantId } from '@/utils/shop'

/**
 * 买家消息接口（`/api/v1/mall/messages`，后端 `MallBuyerMessageController`）。
 *
 * <p><b>为什么不复用 `api/index.ts` 的实例</b>：消息模块要求独立成文件、不改动
 * `api/index.ts`，而那边**只导出了 `api` 业务对象，没有导出 axios 实例**。
 * 因此这里按同一口径自建实例（同 baseURL、同 `Authorization: Bearer`、
 * 同 `X-Tenant-Id`、同 401 登出跳登录）。将来若 `api/index.ts` 导出 request，
 * 这里应改为直接复用，避免两份拦截器漂移。</p>
 */

export interface BuyerMessage {
  /** 雪花 ID，后端已序列化为字符串 */
  id: string
  /** ORDER 订单状态 / SYSTEM 系统通知 */
  type: 'ORDER' | 'SYSTEM' | string
  title: string
  content?: string
  /** 关联业务 ID（订单消息即订单 ID） */
  businessId?: string
  /** 关联业务单号（订单消息即订单号） */
  businessNo?: string
  read: boolean
  createdAt?: string
}

export interface MessagePage {
  records: BuyerMessage[]
  total: number
  page: number
  size: number
}

export interface MessageListParams {
  pageNum: number
  pageSize: number
  unreadOnly?: boolean
}

interface HttpClient {
  get<T = any>(url: string, config?: any): Promise<T>
  post<T = any>(url: string, data?: any, config?: any): Promise<T>
  put<T = any>(url: string, data?: any, config?: any): Promise<T>
  delete<T = any>(url: string, config?: any): Promise<T>
}

const axiosInstance = axios.create({
  baseURL: '/api/v1/mall',
  timeout: 10000
})

axiosInstance.interceptors.request.use(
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

axiosInstance.interceptors.response.use(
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

/** resolve 出来就是业务体（拦截器已解包 axios 层，仍保留 {success, code, message, data} 信封） */
const request = axiosInstance as unknown as HttpClient

export const messageApi = {
  /** 消息列表（分页，按时间倒序） */
  list: (params: MessageListParams) =>
    request.get<{ data: MessagePage }>('/messages', { params }),

  /** 未读数（底部 Tab 角标） */
  unreadCount: () => request.get<{ data: { unreadCount: number } }>('/messages/unread-count'),

  /** 单条已读；非本人消息后端返回 404 */
  markRead: (id: string) => request.put(`/messages/${id}/read`),

  /** 全部已读 */
  markAllRead: () => request.put<{ data: { updated: number } }>('/messages/read-all')
}

export default messageApi
