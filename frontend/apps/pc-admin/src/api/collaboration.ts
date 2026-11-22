import request, { type ApiResponse, type PageResponse } from '@/utils/request'

/** 跨租户协作：协议、共享数据、协同管道、渠道授权与路由。 */

export interface TenantLink {
  id: string
  partnerTenantId: string
  status: 'PENDING' | 'ACTIVE' | 'REJECTED' | 'REVOKED'
  shareOrders?: boolean
  shareReconciliation?: boolean
  shareInventory?: boolean
  sharePrices?: boolean
  shareProducts?: boolean
  shareCertificates?: boolean
  shareChannel?: boolean
  shareRoute?: boolean
  shareDiversion?: boolean
  orderSince?: string
  orderStatuses?: string
  initiatorTenantId?: string
  initiatorAgreed?: boolean
  partnerAgreed?: boolean
  agreedBy?: string
  agreedAt?: string
  remark?: string
  updateTime?: string
}

export interface ChannelMessage {
  id: string
  senderTenantId: string
  senderName?: string
  msgType: string
  productId?: string
  orderNo?: string
  batchNo?: string
  content?: string
  attachmentUrl?: string
  createTime?: string
}

export interface Certificate {
  id: string
  productId: string
  batchNo?: string
  certType?: string
  title: string
  issuer?: string
  fileUrl: string
  issueDate?: string
  expiryDate?: string
}

export interface Territory {
  id?: string
  code: string
  name: string
  parentId?: string
  regionNames?: string
  status?: number
}

export interface Authorization {
  id?: string
  dealerTenantId: string
  productId: string
  territoryId?: string
  territoryCode?: string
  pricePolicy?: string
  effectiveFrom?: string
  effectiveTo?: string
  status?: number
}

export interface OrderRoute {
  id: string
  sourceTenantId: string
  dealerTenantId: string
  sourceOrderNo?: string
  customerName?: string
  productId?: string
  quantity?: number
  amount?: number
  shipToRegion?: string
  territoryCode?: string
  status: string
  reason?: string
  createTime?: string
}

export interface DiversionAlert {
  id: string
  reporterTenantId: string
  targetTenantId?: string
  sellerTenantId: string
  productId?: string
  orderNo?: string
  shipToRegion?: string
  expectedTerritory?: string
  reporterNote?: string
  evidence?: string
  determination?: string
  determinationNote?: string
  status: string
  createTime?: string
}

export const collaborationApi = {
  // ── 协议 ──
  links: () => request.get<ApiResponse<TenantLink[]>>('/tenant-links'),
  propose: (data: Partial<TenantLink> & { partnerTenantId: string; productIds?: (string | number)[] }) =>
    request.post<ApiResponse<TenantLink>>('/tenant-links/propose', data),
  approve: (id: string) => request.post<ApiResponse<TenantLink>>(`/tenant-links/${id}/approve`),
  reject: (id: string) => request.post<ApiResponse<TenantLink>>(`/tenant-links/${id}/reject`),
  revoke: (id: string) => request.post<ApiResponse<TenantLink>>(`/tenant-links/${id}/revoke`),
  setProducts: (id: string, productIds: (string | number)[]) =>
    request.put(`/tenant-links/${id}/products`, { productIds }),

  // ── 共享数据 ──
  orders: (partnerTenantId: string) =>
    request.get<ApiResponse<any[]>>('/cross-tenant/orders', { partnerTenantId }),
  reconciliation: (partnerTenantId: string) =>
    request.get<ApiResponse<any>>('/cross-tenant/reconciliation', { partnerTenantId }),
  inventory: (partnerTenantId: string, productIds: string) =>
    request.get<ApiResponse<any[]>>('/cross-tenant/inventory', { partnerTenantId, productIds }),
  prices: (partnerTenantId: string, productIds: string) =>
    request.get<ApiResponse<any[]>>('/cross-tenant/prices', { partnerTenantId, productIds }),
  products: (partnerTenantId: string, productIds: string) =>
    request.get<ApiResponse<any[]>>('/cross-tenant/products', { partnerTenantId, productIds }),

  // ── 检测报告 ──
  certificates: () => request.get<ApiResponse<Certificate[]>>('/cross-tenant/certificates/mine'),
  createCertificate: (data: Partial<Certificate>) =>
    request.post<ApiResponse<Certificate>>('/cross-tenant/certificates', data),
  partnerCertificates: (partnerTenantId: string, productIds: string) =>
    request.get<ApiResponse<Certificate[]>>('/cross-tenant/certificates', { partnerTenantId, productIds }),

  // ── 协同管道 ──
  channel: (partnerTenantId: string) =>
    request.get<ApiResponse<any>>('/cross-tenant/channel', { partnerTenantId }),
  channelMessages: (partnerTenantId: string, params: { beforeId?: string; limit?: number } = {}) =>
    request.get<ApiResponse<ChannelMessage[]>>('/cross-tenant/channel/messages', { partnerTenantId, ...params }),
  sendChannelMessage: (data: Partial<ChannelMessage> & { partnerTenantId: string }) =>
    request.post<ApiResponse<ChannelMessage>>('/cross-tenant/channel/messages', data),

  // ── 渠道区域/授权 ──
  territories: () => request.get<ApiResponse<Territory[]>>('/channel-routing/territories'),
  saveTerritory: (data: Territory) => request.post<ApiResponse<Territory>>('/channel-routing/territories', data),
  deleteTerritory: (id: string) => request.delete(`/channel-routing/territories/${id}`),
  authorizations: (dealerTenantId?: string) =>
    request.get<ApiResponse<Authorization[]>>('/channel-routing/authorizations', { dealerTenantId }),
  saveAuthorization: (data: Authorization) =>
    request.post<ApiResponse<Authorization>>('/channel-routing/authorizations', data),
  deleteAuthorization: (id: string) => request.delete(`/channel-routing/authorizations/${id}`),

  // ── 订单路由 ──
  routes: (direction: 'incoming' | 'outgoing') =>
    request.get<ApiResponse<OrderRoute[]>>('/channel-routing/routes', { direction }),
  createRoute: (data: Partial<OrderRoute>) => request.post<ApiResponse<OrderRoute>>('/channel-routing/routes', data),
  acceptRoute: (id: string) => request.post(`/channel-routing/routes/${id}/accept`),
  rejectRoute: (id: string, reason?: string) =>
    request.post(`/channel-routing/routes/${id}/reject`, null, { params: { reason } }),
  deliverRoute: (id: string) => request.post(`/channel-routing/routes/${id}/deliver`),

  // ── 串货：上报与核查（平台不判定） ──
  reportDiversion: (data: Record<string, any>) =>
    request.post<ApiResponse<DiversionAlert>>('/channel-routing/diversion/report', data),
  alerts: () => request.get<ApiResponse<DiversionAlert[]>>('/channel-routing/diversion/alerts'),
  determine: (id: string, determination: string, note?: string) =>
    request.post<ApiResponse<DiversionAlert>>(`/channel-routing/diversion/alerts/${id}/determine`, {
      determination,
      note
    })
}

export default collaborationApi
