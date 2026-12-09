import request from '@/utils/request'

export interface TenantPackage {
  id: string
  packageName: string
  packageCode: string
  purchaseType?: string
  price?: number
  firstYearPrice?: number
  extraUserPrice?: number
  maxUsers?: number
  storageQuota?: number
  apiCallLimit?: number
  status?: number
  description?: string
  sortOrder?: number
}

export interface TenantQuota {
  maxUsers?: number
  extraUsers?: number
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
  trial?: boolean
  trialEndTime?: string
  trialRemainingDays?: number
  currentExtraUsers?: number
  currentPackage?: TenantPackage | null
  quota?: TenantQuota | null
  packages: TenantPackage[]
}

export interface TenantPlanOrder {
  id: string
  orderNo: string
  orderType?: string
  fromLevel?: string
  toLevel: string
  price: number
  firstYear?: number
  basePrice?: number
  extraUsers?: number
  includedUsers?: number
  extraUserPrice?: number
  years: number
  months?: number
  payMode: 'OFFLINE' | 'ONLINE' | 'GRANT'
  channel?: string
  paymentRequestId?: string
  status: number
  /** 下单租户（列表/确认文案用；历史接口可能返回数字或字符串） */
  tenantId?: number | string
  remark?: string
  createTime?: string
  confirmedTime?: string
  payUrl?: string
}

export const tenantPlanApi = {
  overview(): Promise<TenantPlanOverview> {
    return request.get('/tenant-plan')
  },
  purchase(data: {
    packageCode: string
    payMode: 'OFFLINE' | 'ONLINE'
    channel?: string
    extraUsers?: number
  }): Promise<TenantPlanOrder> {
    return request.post('/tenant-plan/purchase', data)
  },
  purchaseSeats(data: {
    extraUsers: number
    payMode: 'OFFLINE' | 'ONLINE'
    channel?: string
  }): Promise<TenantPlanOrder> {
    return request.post('/tenant-plan/seats', data)
  },
  grant(data: {
    tenantId: string
    packageCode: string
    months?: number
    extraUsers?: number
    remark?: string
  }): Promise<TenantPlanOrder> {
    return request.post('/tenant-plan/grant', data)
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
