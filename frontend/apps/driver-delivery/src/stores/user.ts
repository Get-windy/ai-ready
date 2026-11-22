import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { fetchMyTasks } from '@/api/dms'

interface User {
  /** 雪花 ID 必须保持字符串，禁止转 Number（会丢精度） */
  id: string | number
  phone: string
  nickname: string
  avatar: string
  token?: string
}

interface DeliveryStats {
  todayDeliveries: number
  todayCompleted: number
  todayIncome: number
  totalDeliveries: number
  totalIncome: number
}

export const useUserStore = defineStore('delivery-user', () => {
  const user = ref<User | null>(null)
  const token = ref<string>('')
  const isLoggedIn = computed(() => !!token.value)
  const stats = ref<DeliveryStats>({
    todayDeliveries: 0,
    todayCompleted: 0,
    todayIncome: 0,
    totalDeliveries: 0,
    totalIncome: 0
  })

  /**
   * 登录流程是「先 setToken 再 setUser」，而登录接口返回的用户档案里没有 token。
   * 因此这里只在显式传入 token 时更新 token；否则沿用 setToken 写入的现有 token，
   * 不能把 token 清空（否则登录成功但「我的」页仍显示未登录）。
   */
  const setUser = (userData: User) => {
    const nextToken = userData.token || token.value
    user.value = { ...userData, token: nextToken }
    if (userData.token) {
      token.value = userData.token
      // ⚠️ `utils/request` 读取的是 `token`；早期只写 `delivery_token`，
      //    导致真实登录后所有 /api/dms/** 不带 Authorization（E2E 因直接注入 token 才没暴露）
      localStorage.setItem('token', userData.token)
      localStorage.setItem('delivery_token', userData.token)
    }
    if (nextToken) {
      localStorage.setItem('delivery_user', JSON.stringify(user.value))
    }
  }

  const setToken = (newToken: string) => {
    token.value = newToken
    localStorage.setItem('token', newToken)
    localStorage.setItem('delivery_token', newToken)
  }

  const logout = () => {
    user.value = null
    token.value = ''
    localStorage.removeItem('token')
    localStorage.removeItem('delivery_token')
    localStorage.removeItem('delivery_user')
  }

  const init = () => {
    const savedToken = localStorage.getItem('token') || localStorage.getItem('delivery_token')
    const savedUser = localStorage.getItem('delivery_user')
    if (savedToken && savedUser) {
      token.value = savedToken
      try {
        user.value = JSON.parse(savedUser)
      } catch {
        user.value = null
      }
    }
  }

  /**
   * 用真实 DMS 任务聚合「今日/累计」数据。
   *
   * 后端目前没有司机维度统计端点，这里按已签收/已完成任务（status 5/6）聚合；
   * 单次取最近 500 条，够个人司机使用，避免为了两个数字新增一个统计接口。
   */
  const loadStats = async () => {
    try {
      const { records } = await fetchMyTasks({ statusList: '5,6', size: 500 })
      const today = new Date().toISOString().slice(0, 10)
      const todayRecords = records.filter((t: any) => String(t.completedTime || t.deliveryTime || '').slice(0, 10) === today)
      const income = (list: any[]) => list.reduce((sum, t) => sum + Number(t.deliveryFee || 0), 0)
      stats.value = {
        todayDeliveries: todayRecords.length,
        todayCompleted: todayRecords.length,
        todayIncome: income(todayRecords),
        totalDeliveries: records.length,
        totalIncome: income(records)
      }
    } catch (err) {
      console.error('获取统计数据失败:', err)
    }
  }

  return {
    user,
    token,
    isLoggedIn,
    stats,
    setUser,
    setToken,
    logout,
    init,
    loadStats
  }
})
