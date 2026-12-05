import request from '@/utils/request'

export interface TenantPackage {
  id: string
  packageName: string
  packageCode: string
  purchaseType?: string
  price?: number
  maxUsers?: number
  storageQuota?: number
  apiCallLimit?: number
  status?: number
  description?: string
  sortOrder?: number
}

export interface TenantQuota {
  maxUsers?: number
  maxStorage?: string
  maxApiCalls?: number
  usedUsers?: number
  usedStorage?: string
  usedApiCalls?: number
}

export interface TenantPlanOverview {
  tenantId: string
  tenantName?: string
  level?: string
  expireTime?: string
  remainingDays?: number
  currentPackage?: TenantPackage | null
  quota?: TenantQuota | null
  packages: TenantPackage[]
}

export interface TenantPlanOrder {
  id: string
  orderNo: string
  fromLevel?: string
  toLevel: string
  price: number
  years: number
  payMode: 'OFFLINE' | 'ONLINE'
  channel?: string
  paymentRequestId?: string
  status: number
  remark?: string
  createTime?: string
  confirmedTime?: string
  payUrl?: string
}

export const tenantPlanApi = {
  overview(): Promise<TenantPlanOverview> {
    return request.get('/tenant-plan')
  },
  purchase(data: { packageCode: string; payMode: 'OFFLINE' | 'ONLINE'; channel?: string }): Promise<TenantPlanOrder> {
    return request.post('/tenant-plan/purchase', data)
  },
  orders(): Promise<TenantPlanOrder[]> {
    return request.get('/tenant-plan/orders')
  },
  pendingOrders(): Promise<TenantPlanOrder[]> {
    return request.get('/tenant-plan/orders/pending')
  },
  confirm(id: string): Promise<void> {
    return request.post(`/tenant-plan/orders/${id}/confirm`)
  },
  reject(id: string, remark?: string): Promise<void> {
    return request.post(`/tenant-plan/orders/${id}/reject`, null, { params: { remark } })
  },
  refund(id: string, reason?: string): Promise<void> {
    return request.post(`/tenant-plan/orders/${id}/refund`, null, { params: { reason } })
  }
}
