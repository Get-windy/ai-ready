import request from '@/utils/request'

/** 推广伙伴（渠道）平台管理 API */
export interface PartnerInfo {
  id: number
  partnerCode: string
  partnerName: string
  partnerLevel: string
  cooperationStatus: number
  contactPerson?: string
  contactPhone?: string
  contactEmail?: string
  contractStart?: string
  contractEnd?: string
  settlementCycle: string
  taxRate?: number
  minSettlementAmount?: number
  /** INCLUSIVE 含税实收 / EXCLUSIVE 不含税实收 */
  commissionBaseMode?: string
  bankName?: string
  bankAccount?: string
  bankHolder?: string
  remark?: string
  createTime?: string
}

export interface PartnerAccount {
  id: number
  partnerId: number
  username: string
  displayName?: string
  roleCode: string
  status: number
  phone?: string
  email?: string
  lastLoginTime?: string
}

export interface PartnerRule {
  id: number
  partnerId: number
  firstYearRate: number
  renewalRate: number
  effectiveFrom: string
  effectiveTo?: string
  status: number
  remark?: string
}

export interface ReferralCode {
  id: number
  partnerId: number
  code: string
  name?: string
  status: number
  expireTime?: string
  createTime?: string
}

export interface PartnerCommission {
  id: number
  partnerId: number
  tenantId: number
  tenantName?: string
  orderNo?: string
  commissionType: string
  baseAmount: number
  rate: number
  commissionAmount: number
  status: number
  settlementId?: number
  createTime?: string
  remark?: string
}

export interface PartnerSettlement {
  id: number
  settlementNo: string
  partnerId: number
  periodStart: string
  periodEnd: string
  totalAmount: number
  commissionCount: number
  status: number
  invoiceStatus: string
  paymentTime?: string
  createTime?: string
  remark?: string
}

export interface PartnerAssessment {
  id?: number
  partnerId: number
  period: string
  periodStart: string
  periodEnd: string
  targetTenants: number
  actualTenants?: number
  targetRevenue: number
  actualRevenue?: number
  score?: number
  result?: string
  remark?: string
}

/**
 * 分页入参统一转成后端规范 pageNum / pageSize。
 * 页面内部仍用 page/size 维护分页状态，HTTP 边界只发规范字段。
 */
function toPageParams(params: Record<string, any> = {}) {
  const { page, size, ...rest } = params
  const result: Record<string, any> = { ...rest }
  if (page !== undefined) result.pageNum = page
  if (size !== undefined) result.pageSize = size
  return result
}

export const partnerAdminApi = {
  partners(params: Record<string, any>) {
    return request.get('/partner/admin/partners', toPageParams(params))
  },
  createPartner(data: Record<string, any>) {
    return request.post('/partner/admin/partners', data)
  },
  updatePartner(id: number, data: Record<string, any>) {
    return request.put(`/partner/admin/partners/${id}`, data)
  },
  terminatePartner(id: number, reason: string) {
    return request.post(`/partner/admin/partners/${id}/terminate`, { reason })
  },
  accounts(partnerId: number) {
    return request.get(`/partner/admin/partners/${partnerId}/accounts`)
  },
  createAccount(partnerId: number, data: Record<string, any>) {
    return request.post(`/partner/admin/partners/${partnerId}/accounts`, data)
  },
  rules(partnerId: number) {
    return request.get(`/partner/admin/partners/${partnerId}/rules`)
  },
  addRule(partnerId: number, data: Record<string, any>) {
    return request.post(`/partner/admin/partners/${partnerId}/rules`, data)
  },
  referralCodes(partnerId: number) {
    return request.get(`/partner/admin/partners/${partnerId}/referral-codes`)
  },
  createReferralCode(partnerId: number, data: Record<string, any>) {
    return request.post(`/partner/admin/partners/${partnerId}/referral-codes`, data)
  },
  updateReferralCodeStatus(id: number, status: number) {
    return request.put(`/partner/admin/referral-codes/${id}/status`, { status })
  },
  bindings(params: Record<string, any>) {
    return request.get('/partner/admin/bindings', toPageParams(params))
  },
  bindTenant(data: Record<string, any>) {
    return request.post('/partner/admin/bindings', data)
  },
  commissions(params: Record<string, any>) {
    return request.get('/partner/admin/commissions', toPageParams(params))
  },
  auditCommission(id: number, approved: boolean, remark?: string) {
    return request.post(`/partner/admin/commissions/${id}/audit`, { approved, remark })
  },
  settlements(params: Record<string, any>) {
    return request.get('/partner/admin/settlements', toPageParams(params))
  },
  createSettlement(data: Record<string, any>) {
    return request.post('/partner/admin/settlements', data)
  },
  confirmSettlement(id: number) {
    return request.post(`/partner/admin/settlements/${id}/confirm`)
  },
  paySettlement(id: number) {
    return request.post(`/partner/admin/settlements/${id}/pay`)
  },
  assessments(params: Record<string, any>) {
    return request.get('/partner/admin/assessments', toPageParams(params))
  },
  saveAssessment(data: Record<string, any>) {
    return request.post('/partner/admin/assessments', data)
  },
  refreshAssessment(id: number) {
    return request.post(`/partner/admin/assessments/${id}/refresh`)
  }
}

export const PARTNER_STATUS = {
  1: { text: '合作中', color: 'green' },
  0: { text: '已终止', color: 'red' },
  2: { text: '观察期', color: 'orange' }
} as Record<number, { text: string; color: string }>

export const COMMISSION_STATUS = {
  0: { text: '待审核', color: 'gold' },
  1: { text: '可结算', color: 'blue' },
  2: { text: '已结算', color: 'green' },
  3: { text: '已冲回', color: 'red' },
  4: { text: '已驳回', color: 'default' }
} as Record<number, { text: string; color: string }>

export const COMMISSION_TYPE = {
  FIRST_YEAR: '首年佣金',
  RENEWAL: '续费佣金',
  REVERSAL: '退款冲回'
} as Record<string, string>

export const SETTLEMENT_STATUS = {
  0: { text: '待确认', color: 'gold' },
  1: { text: '已确认', color: 'blue' },
  2: { text: '已付款', color: 'green' }
} as Record<number, { text: string; color: string }>

export const ASSESSMENT_RESULT = {
  PENDING: { text: '待评估', color: 'default' },
  PASS: { text: '达标', color: 'green' },
  WATCH: { text: '观察', color: 'orange' },
  TERMINATE: { text: '不达标', color: 'red' }
} as Record<string, { text: string; color: string }>

export function formatMoney(fen?: number | null): string {
  if (fen === null || fen === undefined) return '-'
  return (fen / 100).toFixed(2)
}
