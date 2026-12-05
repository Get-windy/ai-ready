import { portalRequest, setPartnerToken } from './request'

export interface PartnerProfile {
  partnerId: number
  partnerCode: string
  partnerName: string
  partnerLevel: string
  cooperationStatus: number
  contractEnd?: string
  settlementCycle?: string
  userId: number
  username: string
  displayName?: string
  roleCode: string
  phone?: string
  email?: string
}

/** 分页入参统一转成后端规范 pageNum / pageSize（页面内部仍用 page/size 维护状态）。 */
function toPageParams(params: Record<string, any> = {}) {
  const { page, size, ...rest } = params
  const result: Record<string, any> = { ...rest }
  if (page !== undefined) result.pageNum = page
  if (size !== undefined) result.pageSize = size
  return result
}

export const partnerApi = {
  async login(username: string, password: string) {
    const res = await portalRequest.post<{ token: string; profile: PartnerProfile }>('/auth/login', {
      username,
      password
    })
    setPartnerToken(res.token)
    localStorage.setItem('partner_profile', JSON.stringify(res.profile))
    return res
  },
  me() {
    return portalRequest.get<PartnerProfile>('/auth/me')
  },
  logout() {
    return portalRequest.post('/auth/logout')
  },
  dashboard() {
    return portalRequest.get('/portal/dashboard')
  },
  tenants(params: Record<string, any>) {
    return portalRequest.get('/portal/tenants', toPageParams(params))
  },
  commissions(params: Record<string, any>) {
    return portalRequest.get('/portal/commissions', toPageParams(params))
  },
  settlements(params: Record<string, any>) {
    return portalRequest.get('/portal/settlements', toPageParams(params))
  },
  assessments(params: Record<string, any>) {
    return portalRequest.get('/portal/assessments', toPageParams(params))
  },
  materials() {
    return portalRequest.get('/portal/materials')
  },
  createReferralCode(name?: string) {
    return portalRequest.post('/portal/referral-codes', { name })
  }
}

export function formatMoney(fen?: number | null): string {
  if (fen === null || fen === undefined) return '0.00'
  return (fen / 100).toFixed(2)
}

export const COMMISSION_STATUS: Record<number, { text: string; color: string }> = {
  0: { text: '待确认', color: 'gold' },
  1: { text: '可结算', color: 'blue' },
  2: { text: '已结算', color: 'green' },
  3: { text: '已冲回', color: 'red' },
  4: { text: '已驳回', color: 'default' }
}

export const COMMISSION_TYPE: Record<string, string> = {
  FIRST_YEAR: '首年佣金',
  RENEWAL: '续费佣金',
  REVERSAL: '退款冲回'
}

export const SETTLEMENT_STATUS: Record<number, { text: string; color: string }> = {
  0: { text: '待确认', color: 'gold' },
  1: { text: '已确认', color: 'blue' },
  2: { text: '已付款', color: 'green' }
}

export const ASSESSMENT_RESULT: Record<string, { text: string; color: string }> = {
  PENDING: { text: '待评估', color: 'default' },
  PASS: { text: '达标', color: 'green' },
  WATCH: { text: '观察期', color: 'orange' },
  TERMINATE: { text: '不达标', color: 'red' }
}
