import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { api, unwrap } from '@/api'

export interface User {
  id: string
  username: string
  nickname: string
  phone: string
  email: string
  avatar: string
  department: string
  roles: string[]
  permissions: string[]
}

export interface LoginPayload {
  username: string
  password: string
  captcha?: string
  captchaKey?: string
}

export const useUserStore = defineStore('user', () => {
  const user = ref<User | null>(null)
  const token = ref<string>('')
  /** 当前租户 ID：登录响应下发（/profile 也有兜底）。打印任务接口要求 tenantId 请求头 */
  const tenantId = ref<string>('')
  const isLoggedIn = computed(() => !!token.value)

  /** CRM 的「我的数据」口径：后端不按登录人自动过滤，必须显式传 salesPersonId = 当前用户 id */
  const salesPersonId = computed(() => user.value?.id || '')

  const pendingVisitCount = ref(0)
  const followUpTodayCount = ref(0)
  const unreadCount = ref(0)

  const login = async (payload: LoginPayload) => {
    const res: any = await api.auth.login({
      username: payload.username,
      password: payload.password,
      captcha: payload.captcha,
      captchaKey: payload.captchaKey
    })
    const data = res?.data ?? {}
    if (data.needSelectTenant) {
      throw new Error('该账号可访问多个企业，请在 PC 端选择企业后登录')
    }
    if (!data.token) {
      throw new Error(res?.message || '登录失败')
    }
    token.value = data.token
    localStorage.setItem('token', data.token)
    // 雪花 ID 按字符串保存，避免 Number 精度丢失
    if (data.tenantId != null) {
      tenantId.value = String(data.tenantId)
      localStorage.setItem('tenant_id', tenantId.value)
    }
    await fetchUserInfo()
  }

  const logout = async () => {
    if (token.value) {
      try {
        await api.auth.logout()
      } catch {
        // 服务端会话可能已失效；本地仍要清干净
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

  const fetchUserInfo = async () => {
    if (!token.value) return
    const res: any = await api.user.getInfo()
    const p = unwrap(res)
    if (!p) return
    user.value = {
      id: String(p.id ?? ''),
      username: p.username ?? '',
      nickname: p.nickname ?? p.realName ?? '',
      phone: p.phone ?? '',
      email: p.email ?? '',
      avatar: p.avatar ?? '',
      department: p.deptName ?? '',
      roles: Array.isArray(p.roleNames) ? p.roleNames : [],
      permissions: []
    }
    // 登录响应没带 tenantId 时用 /profile 兜底（ProfileController:76）
    if (!tenantId.value && p.tenantId != null) {
      tenantId.value = String(p.tenantId)
      localStorage.setItem('tenant_id', tenantId.value)
    }
    // /profile 不含权限码；单独取一次，供页面隐藏无权入口（失败不阻塞）
    try {
      const info: any = await api.auth.userinfo()
      const d = unwrap(info) ?? {}
      user.value.permissions = Array.isArray(d.permissions) ? d.permissions : []
      if (Array.isArray(d.roles) && d.roles.length) user.value.roles = d.roles
    } catch {
      // 权限码拿不到时按「不隐藏」处理，接口本身仍会做鉴权
    }
  }

  const hasPermission = (permission: string) => {
    const permissions = user.value?.permissions || []
    // 租户超管在 UnifiedPermissionCacheService 里拿的是通配符 "*"，不是逐个权限码
    return permissions.includes(permission) || permissions.includes('*')
  }

  const init = () => {
    const savedToken = localStorage.getItem('token')
    if (!savedToken) return
    token.value = savedToken
    tenantId.value = localStorage.getItem('tenant_id') || ''
    fetchUserInfo().catch(() => undefined)
  }

  return {
    user,
    token,
    tenantId,
    isLoggedIn,
    salesPersonId,
    pendingVisitCount,
    followUpTodayCount,
    unreadCount,
    login,
    logout,
    clearSession,
    fetchUserInfo,
    hasPermission,
    init
  }
})
