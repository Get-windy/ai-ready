import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { api } from '@/api'

/** 对齐后端 UserInfo（含价格三态依赖的 auditStatus / shopEnabled） */
export interface User {
  id: string
  username: string
  nickname: string
  phone: string
  email: string
  avatar: string
  level: string
  points: number
  balance: number
  userType?: 'MEMBER' | 'ENTERPRISE'
  partyId?: number
  partyName?: string
  companyName?: string
  memberCardNo?: string
  /** 本店准入状态：0 待审 / 1 通过 / 2 驳回 / 3 解除；无关联行时 null */
  auditStatus?: number | null
  /** 本店是否启用（1/0） */
  shopEnabled?: number | null
}

export const useUserStore = defineStore('user', () => {
  const user = ref<User | null>(null)
  const token = ref<string>('')
  const isLoggedIn = computed(() => !!token.value)

  const login = async (username: string, password: string) => {
    const res: any = await api.auth.login({ username, password })
    const payload = res?.data ?? res
    token.value = payload?.token || ''
    user.value = payload?.user || payload || null
    localStorage.setItem('token', token.value)
    if (user.value) {
      localStorage.setItem('user', JSON.stringify(user.value))
    }
    // 登录响应里的 user 不一定带 auditStatus/shopEnabled；
    // 以 /user/info 为准回填，避免已登录用户被误判成「认证后可见价」。
    if (token.value) {
      await fetchUserInfo()
    }
    return res
  }

  const logout = () => {
    user.value = null
    token.value = ''
    localStorage.removeItem('token')
    localStorage.removeItem('user')
    // 异步调用后端退出
    api.auth.logout().catch(() => {})
  }

  const fetchUserInfo = async () => {
    if (!token.value) return
    try {
      const res: any = await api.user.getInfo()
      const info = res?.data ?? res
      if (info) {
        user.value = info
        localStorage.setItem('user', JSON.stringify(info))
      }
    } catch (err: any) {
      // 拉取失败不把已登录用户踢下线；保留登录响应里的用户信息
      console.warn('[用户] 获取用户信息失败', err?.response?.data?.message || err?.message)
    }
  }

  const setUser = (u: User | null) => {
    user.value = u
    if (u) {
      localStorage.setItem('user', JSON.stringify(u))
    } else {
      localStorage.removeItem('user')
    }
  }

  const setToken = (t: string) => {
    token.value = t
    if (t) {
      localStorage.setItem('token', t)
    } else {
      localStorage.removeItem('token')
    }
  }

  const updateProfile = async (data: Partial<User>) => {
    const res: any = await api.user.updateProfile(data)
    const updated = res?.data ?? res
    if (updated) user.value = updated
    return res
  }

  const init = () => {
    const savedToken = localStorage.getItem('token')
    if (savedToken) {
      token.value = savedToken
      const savedUser = localStorage.getItem('user')
      if (savedUser) {
        try { user.value = JSON.parse(savedUser) } catch {}
      }
      fetchUserInfo()
    }
  }

  return {
    user,
    token,
    isLoggedIn,
    login,
    logout,
    fetchUserInfo,
    updateProfile,
    setUser,
    setToken,
    init
  }
})
