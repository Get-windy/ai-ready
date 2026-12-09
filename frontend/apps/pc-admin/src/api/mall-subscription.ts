import request from '@/utils/request'

/** 商城订阅状态（GET /api/mall-subscription） */
export interface MallSubscriptionStatus {
  tenantId: string
  enterprise: boolean
  planType: 'FREE' | 'PAID' | 'ENTERPRISE'
  status: number
  skuLimit: number
  skuCount: number
  annualPrice: number
  startTime?: string
  expireTime?: string
  expired: boolean
  daysToExpire?: number
  freeYearsUsed: number
  maxFreeYears: number
  canFreeRenew: boolean
  priceLe1000: number
  priceGt1000: number
}

/** 商城订阅订单 */
export interface MallPurchaseOrder {
  id: string
  orderNo: string
  skuLimit: number
  annualPrice: number
  years: number
  payMode: 'OFFLINE' | 'ONLINE'
  channel?: string
  paymentRequestId?: string
  status: number
  /** 下单租户（列表/确认文案用；历史接口可能返回数字或字符串） */
  tenantId?: number | string
  requestedBy?: string
  confirmedBy?: string
  confirmedTime?: string
  remark?: string
  createTime?: string
  payUrl?: string
}

export const mallSubscriptionApi = {
  status(): Promise<MallSubscriptionStatus> {
    return request.get('/mall-subscription')
  },
  freeRenew(): Promise<any> {
    return request.post('/mall-subscription/free-renew')
  },
  purchase(data: { payMode: 'OFFLINE' | 'ONLINE'; channel?: string }): Promise<MallPurchaseOrder> {
    return request.post('/mall-subscription/purchase', data)
  },
  orders(): Promise<MallPurchaseOrder[]> {
    return request.get('/mall-subscription/orders')
  },
  pendingOrders(): Promise<MallPurchaseOrder[]> {
    return request.get('/mall-subscription/orders/pending')
  },
  confirm(id: string): Promise<void> {
    return request.post(`/mall-subscription/orders/${id}/confirm`)
  },
  reject(id: string, remark?: string): Promise<void> {
    return request.post(`/mall-subscription/orders/${id}/reject`, null, { params: { remark } })
  },
  refund(id: string, reason?: string): Promise<void> {
    return request.post(`/mall-subscription/orders/${id}/refund`, null, { params: { reason } })
  }
}
