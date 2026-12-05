import request from '@/utils/request'

export interface ProfessionalService {
  id: string
  serviceCode: string
  serviceName: string
  description?: string
  price: number
  durationDays?: number
  serviceType?: string
  status?: number
  sortOrder?: number
}

export interface TenantServiceOrder {
  id: string
  orderNo: string
  serviceId: string
  serviceCode?: string
  serviceName?: string
  price: number
  payMode: 'OFFLINE' | 'ONLINE' | 'GRANT'
  channel?: string
  status: number
  contactName?: string
  contactPhone?: string
  scheduledDate?: string
  remark?: string
  createTime?: string
  confirmedTime?: string
  payUrl?: string
}

export interface ServicePurchase {
  serviceId: string
  payMode: 'OFFLINE' | 'ONLINE'
  channel?: string
  contactName?: string
  contactPhone?: string
  scheduledDate?: string
  remark?: string
}

export const professionalServiceApi = {
  catalog(): Promise<ProfessionalService[]> {
    return request.get('/professional-service/catalog')
  },
  purchase(data: ServicePurchase): Promise<TenantServiceOrder> {
    return request.post('/professional-service/orders', data)
  },
  orders(): Promise<TenantServiceOrder[]> {
    return request.get('/professional-service/orders')
  },
  pendingOrders(): Promise<TenantServiceOrder[]> {
    return request.get('/professional-service/orders/pending')
  },
  confirm(id: string): Promise<void> {
    return request.post(`/professional-service/orders/${id}/confirm`)
  },
  reject(id: string, remark?: string): Promise<void> {
    return request.post(`/professional-service/orders/${id}/reject`, null, { params: { remark } })
  },
  refund(id: string, reason?: string): Promise<void> {
    return request.post(`/professional-service/orders/${id}/refund`, null, { params: { reason } })
  },
  adminCatalog(): Promise<ProfessionalService[]> {
    return request.get('/professional-service/admin/catalog')
  },
  saveCatalog(data: Partial<ProfessionalService>): Promise<ProfessionalService> {
    return request.post('/professional-service/admin/catalog', data)
  },
  deleteCatalog(id: string): Promise<void> {
    return request.delete(`/professional-service/admin/catalog/${id}`)
  },
  grant(data: {
    tenantId: string
    serviceId: string
    contactName?: string
    contactPhone?: string
    scheduledDate?: string
    remark?: string
  }): Promise<TenantServiceOrder> {
    return request.post('/professional-service/admin/grant', data)
  }
}
