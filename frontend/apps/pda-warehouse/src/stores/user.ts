import { defineStore } from 'pinia'
import { ref, computed } from 'vue'

interface User {
  id: number
  phone: string
  nickname: string
  avatar: string
  token: string
}

/** 与其他端统一的 token 键；旧键仅用于兼容升级前的会话 */
const TOKEN_KEY = 'token'
const LEGACY_TOKEN_KEY = 'warehouse_token'
const USER_KEY = 'warehouse_user'

export const useUserStore = defineStore('warehouse-user', () => {
  const user = ref<User | null>(null)
  const token = ref<string>('')
  const isLoggedIn = computed(() => !!token.value)

  const setUser = (userData: User) => {
    user.value = userData
    token.value = userData.token || ''
    if (userData.token) {
      localStorage.setItem(TOKEN_KEY, userData.token)
      localStorage.setItem(USER_KEY, JSON.stringify(userData))
    }
  }

  const setToken = (newToken: string) => {
    token.value = newToken
    localStorage.setItem(TOKEN_KEY, newToken)
  }

  const logout = () => {
    user.value = null
    token.value = ''
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(LEGACY_TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
  }

  const init = () => {
    // 兼容旧版本：曾经存在 warehouse_token
    const savedToken = localStorage.getItem(TOKEN_KEY) || localStorage.getItem(LEGACY_TOKEN_KEY)
    const savedUser = localStorage.getItem(USER_KEY)
    if (savedToken) {
      token.value = savedToken
      // 升级后统一写回新键，避免后续守卫/请求读不到
      localStorage.setItem(TOKEN_KEY, savedToken)
      localStorage.removeItem(LEGACY_TOKEN_KEY)
    }
    if (savedUser) {
      try {
        user.value = JSON.parse(savedUser)
      } catch {
        user.value = null
      }
    }
  }

  return {
    user,
    token,
    isLoggedIn,
    setUser,
    setToken,
    logout,
    init,
  }
})
