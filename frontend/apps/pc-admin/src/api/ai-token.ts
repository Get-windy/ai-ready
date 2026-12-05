import request from '@/utils/request'

export interface AiTokenWallet {
  balanceTokens: number
  balanceAmount: number
  alertThresholdTokens: number
  lastRechargeTokens: number
  lastAlertAt?: string
}

export interface AiTokenTransaction {
  id: string
  txNo: string
  txType: string
  tokens: number
  amount: number
  balanceTokensAfter: number
  remark?: string
  createTime?: string
}

export interface AiTokenOrder {
  id: string
  orderNo: string
  amount: number
  tokens: number
  pricePer1kFen: number
  payMode: string
  channel?: string
  status: number
  createTime?: string
  payUrl?: string
}

export interface AiTokenOverview {
  wallet: AiTokenWallet
  pricePer1kFen: number
  pricePer1kYuan: number
  pricePerMillionYuan: number
  alertPercent: number
  balanceValueFen: number
  lowBalance: boolean
  exhausted: boolean
  transactions: AiTokenTransaction[]
  orders: AiTokenOrder[]
}

export const aiTokenApi = {
  overview(): Promise<AiTokenOverview> {
    return request.get('/ai-token')
  },
  recharge(data: { amountFen: number; payMode: 'OFFLINE' | 'ONLINE'; channel?: string }): Promise<AiTokenOrder> {
    return request.post('/ai-token/recharge', data)
  },
  orders(): Promise<AiTokenOrder[]> {
    return request.get('/ai-token/orders')
  },
  transactions(): Promise<AiTokenTransaction[]> {
    return request.get('/ai-token/transactions')
  },
  pendingOrders(): Promise<AiTokenOrder[]> {
    return request.get('/ai-token/orders/pending')
  },
  confirm(id: string): Promise<void> {
    return request.post(`/ai-token/orders/${id}/confirm`)
  },
  reject(id: string, remark?: string): Promise<void> {
    return request.post(`/ai-token/orders/${id}/reject`, null, { params: { remark } })
  },
  refund(id: string, reason?: string): Promise<void> {
    return request.post(`/ai-token/orders/${id}/refund`, null, { params: { reason } })
  },
  grant(data: { tenantId: string; tokens: number; remark?: string }): Promise<AiTokenOrder> {
    return request.post('/ai-token/admin/grant', data)
  }
}
