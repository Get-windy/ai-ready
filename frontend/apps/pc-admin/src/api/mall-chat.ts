import request, { type ApiResponse, type PageResponse } from '@/utils/request'

/**
 * 商城客户会话（客服工作台）。
 *
 * 买家、人工、AI 同一条消息流；人工回复后 AI 未完成的委托会被自动关闭。
 */

export interface ChatConversation {
  id: string
  buyerId?: string
  buyerName?: string
  status?: string
  assignedUserId?: string
  lastMessagePreview?: string
  lastMessageAt?: string
  buyerUnread?: number
  staffUnread?: number
}

export interface ChatMessage {
  id: string
  direction: 'IN' | 'OUT'
  senderType: 'BUYER' | 'STAFF' | 'AI' | 'SYSTEM' | string
  senderName?: string
  content: string
  read: boolean
  createdAt?: string
}

export interface ChatAiRule {
  enabled?: boolean
  workStart?: string
  workEnd?: string
  workDelaySeconds?: number
  offDelaySeconds?: number
  humanWaitSeconds?: number
  offHoursNotice?: string | null
}

export interface ChatConversationQuery {
  pageNum?: number
  pageSize?: number
  keyword?: string
  unreadOnly?: boolean
}

export const mallChatApi = {
  conversations(params: ChatConversationQuery): Promise<ApiResponse<PageResponse<ChatConversation>>> {
    return request.get('/erp/mall/chat/conversations', params)
  },

  unreadCount(): Promise<ApiResponse<{ unreadCount: number }>> {
    return request.get('/erp/mall/chat/unread-count')
  },

  messages(
    conversationId: string,
    params: { beforeId?: string; pageSize?: number } = {}
  ): Promise<ApiResponse<PageResponse<ChatMessage>>> {
    return request.get(`/erp/mall/chat/conversations/${conversationId}/messages`, params)
  },

  reply(conversationId: string, content: string): Promise<ApiResponse<ChatMessage>> {
    return request.post(`/erp/mall/chat/conversations/${conversationId}/messages`, { content })
  },

  markRead(conversationId: string): Promise<ApiResponse<void>> {
    return request.put(`/erp/mall/chat/conversations/${conversationId}/read`)
  },

  getRule(): Promise<ApiResponse<ChatAiRule>> {
    return request.get('/erp/mall/chat/rule')
  },

  saveRule(rule: ChatAiRule): Promise<ApiResponse<void>> {
    return request.put('/erp/mall/chat/rule', rule)
  }
}

export default mallChatApi
