import axios from 'axios'
import { useUserStore } from '@/stores/user'
import { currentShopTenantId } from '@/utils/shop'

/**
 * 客户会话（`/api/v1/mall/chat`，后端 `MallChatController`）。
 *
 * 买家、人工客服、AI 同事共用同一条消息流；前端不传 buyerId / tenantId，
 * 身份由后端会话解析（与 `api/messages.ts` 同口径的自建 axios 实例）。
 */

export interface ChatMessage {
  /** 雪花 ID，后端已序列化为字符串 */
  id: string
  /** IN 买家发来 / OUT 店铺发出 */
  direction: 'IN' | 'OUT'
  senderType: 'BUYER' | 'STAFF' | 'AI' | 'SYSTEM' | string
  senderName?: string
  content: string
  read: boolean
  createdAt?: string
}

export interface ChatConversation {
  id: string
  buyerName?: string
  status?: string
  lastMessagePreview?: string
  lastMessageAt?: string
  buyerUnread?: number
}

export interface ChatMessagePage {
  records: ChatMessage[]
  total: number
  page: number
  size: number
}

interface HttpClient {
  get<T = any>(url: string, config?: any): Promise<T>
  post<T = any>(url: string, data?: any, config?: any): Promise<T>
  put<T = any>(url: string, data?: any, config?: any): Promise<T>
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

const request = axiosInstance as unknown as HttpClient

export const chatApi = {
  /** 当前会话；没有会话时 data 为 null（首次发送创建） */
  conversation: () => request.get<{ data: ChatConversation | null }>('/chat/conversation'),

  /** 未读数（客服 Tab 角标） */
  unreadCount: () => request.get<{ data: { unreadCount: number } }>('/chat/conversation/unread-count'),

  /** 历史消息（倒序）；beforeId 用于向上翻页 */
  messages: (params: { beforeId?: string; pageSize?: number } = {}) =>
    request.get<{ data: ChatMessagePage }>('/chat/conversation/messages', { params }),

  /** 发送；clientMsgId 幂等 */
  send: (content: string, clientMsgId: string) =>
    request.post<{ data: ChatMessage }>('/chat/conversation/messages', { content, clientMsgId }),

  /** 把店铺/AI 发来的消息标记为已读 */
  markRead: () => request.put('/chat/conversation/read')
}

export default chatApi
