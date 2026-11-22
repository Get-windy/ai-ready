import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { api } from '@/api'

export interface User {
  id: string
  username: string
  nickname: string
  phone: string
  email: string
  avatar: string
  department: string
  position: string
  roles: string[]
  permissions: string[]
}

/** 登录入参（对齐登录页表单） */
export interface LoginPayload {
  username: string
  password: string
  /** 后端登录以「用户名+密码验证码」鉴权，企业由服务端按账号可访问范围决定，此字段仅作展示备选 */
  tenantId?: number
  captcha?: string
  captchaKey?: string
}

export const useUserStore = defineStore('user', () => {
  const user = ref<User | null>(null)
  const token = ref<string>('')
  /** 当前租户 ID：登录响应下发；打印任务等接口要求 tenantId 请求头 */
  const tenantId = ref<string>('')
  /** 多企业账号：登录返回的短期选择票据与候选企业 */
  const pendingSelectToken = ref<string>('')
  const pendingTenants = ref<any[]>([])
  const isLoggedIn = computed(() => !!token.value)

  const pendingApprovalCount = ref(0)
  const todayOrderCount = ref(0)
  const customerCount = ref(0)

  /**
   * 登录。后端 AuthController:178 `POST /api/auth/login` 返回：
   *   { token, tokenName, userId, tenantId, tenantName, needSelectTenant, tenants }
   * ⚠️ 不含 user 对象，也不含密码；登录后须再拉 `/api/profile`。
   * ⚠️ 该端点强制图形验证码，且多企业账号会返回 needSelectTenant=true（不签发 token）。
   */
  const login = async (payload: LoginPayload) => {
    const res: any = await api.auth.login({
      username: payload.username,
      password: payload.password,
      captcha: payload.captcha,
      captchaKey: payload.captchaKey
    })
    const data = res?.data ?? {}
    if (data.needSelectTenant) {
      pendingSelectToken.value = String(data.selectToken || '')
      pendingTenants.value = Array.isArray(data.tenants) ? data.tenants : []
      throw new Error('NEED_SELECT_TENANT')
    }
    if (!data.token) {
      throw new Error(res?.message || '登录失败')
    }
    token.value = data.token
    localStorage.setItem('token', data.token)
    if (data.tenantId != null) {
      tenantId.value = String(data.tenantId)
      localStorage.setItem('tenant_id', String(data.tenantId))
    }
    await fetchUserInfo()
    return res
  }

  /** 多企业账号选择企业（selectToken 一次性消费） */
  const selectTenant = async (selectedTenantId: string) => {
    if (!pendingSelectToken.value) {
      throw new Error('登录已超时，请重新登录')
    }
    const res: any = await api.auth.selectTenant({
      selectToken: pendingSelectToken.value,
      // 雪花租户 ID 用字符串承载，避免 JS 大整数精度丢失
      tenantId: String(selectedTenantId)
    })
    const data = res?.data ?? {}
    if (!data.token) {
      throw new Error(res?.message || '选择企业失败')
    }
    token.value = data.token
    localStorage.setItem('token', data.token)
    if (data.tenantId != null) {
      tenantId.value = String(data.tenantId)
      localStorage.setItem('tenant_id', String(data.tenantId))
    }
    pendingSelectToken.value = ''
    pendingTenants.value = []
    await fetchUserInfo()
  }

  const logout = async () => {
    // 没有 token 时调 /auth/logout 会得到 403（未登录），只清本地即可
    if (token.value) {
      try {
        await api.auth.logout()
      } catch {
        // 服务端会话可能已失效；本地仍然要清干净
      }
    }
    clearSession()
  }

  const clearSession = () => {
    user.value = null
    token.value = ''
    tenantId.value = ''
    localStorage.removeItem('token')
    localStorage.removeItem('tenant_id')
  }

  /** 拉取当前用户信息（ProfileController:33 `GET /api/profile`） */
  const fetchUserInfo = async () => {
    if (!token.value) return
    const res: any = await api.user.getInfo()
    const p = res?.data
    if (!p) return
    user.value = {
      id: String(p.id ?? ''),
      username: p.username ?? '',
      nickname: p.nickname ?? '',
      phone: p.phone ?? '',
      email: p.email ?? '',
      avatar: p.avatar ?? '',
      department: p.deptName ?? '',
      position: '',
      roles: Array.isArray(p.roleNames) ? p.roleNames : [],
      permissions: []
    }
  }

  /**
   * 首页 KPI（DashboardController:41 `GET /api/dashboard/stats`）。
   * 后端只提供 todaySales / todayPurchase / pendingApprovals / stockAlerts 四项（均为 {value,...}），
   * 没有「今日订单数」「客户总数」→ 对应字段保持 0，不编造。
   */
  const fetchDashboardData = async () => {
    const res: any = await api.dashboard.getKpiData()
    const d = res?.data ?? {}
    pendingApprovalCount.value = Number(d.pendingApprovals?.value ?? 0) || 0
    todayOrderCount.value = 0
    customerCount.value = 0
  }

  const hasPermission = (permission: string) => {
    return user.value?.permissions?.includes(permission) || false
  }

  const init = () => {
    const savedToken = localStorage.getItem('token')
    if (!savedToken) return
    token.value = savedToken
    tenantId.value = localStorage.getItem('tenant_id') || ''
    // 401 由响应拦截器统一清会话并跳登录；这里只兜住 Promise，避免未处理拒绝
    fetchUserInfo().catch(() => undefined)
    fetchDashboardData().catch(() => undefined)
  }

  return {
    user,
    token,
    tenantId,
    pendingTenants,
    isLoggedIn,
    pendingApprovalCount,
    todayOrderCount,
    customerCount,
    login,
    selectTenant,
    logout,
    clearSession,
    fetchUserInfo,
    fetchDashboardData,
    hasPermission,
    init
  }
})
