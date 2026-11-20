import { defineStore } from 'pinia'
import { ref, computed, watch } from 'vue'
import { useUserStore } from '@/stores/user'
import { messageApi } from '@/api/messages'

/**
 * 消息中心（「消息」Tab 的列表 + 底部 Tab 未读角标）。
 *
 * <p>数据源是后端买家消息接口（`GET /api/v1/mall/messages`，按 `tenant_id + shop_user.id` 过滤）。
 * 已读状态以服务端为准：本地不再维护 `localStorage` 已读集合 —— 换设备/清缓存后
 * 本地集合与真实状态不一致时，会出现「服务端已读、本地仍红点」或相反的错误。</p>
 *
 * <p>失败时保留真实错误：`error` 原样来自后端 `message` 字段（或网络错误文案），
 * 界面据此显示失败态，不伪造消息、不回落到假数据。</p>
 */

export interface MallMessage {
  /** 雪花 ID（后端序列化为字符串） */
  id: string
  /** ORDER 订单状态 / SYSTEM 系统通知 */
  type: 'ORDER' | 'SYSTEM' | string
  title: string
  content?: string
  /** 关联业务 ID（订单消息即订单 ID） */
  businessId?: string
  /** 关联业务单号（订单消息即订单号） */
  businessNo?: string
  read: boolean
  createdAt?: string
}

const PAGE_SIZE = 20

function resolveError(err: any, fallback: string): string {
  return err?.response?.data?.message || err?.response?.data?.msg || err?.message || fallback
}

export const useMessageStore = defineStore('message', () => {
  const userStore = useUserStore()

  const messages = ref<MallMessage[]>([])
  const loading = ref(false)
  /** 真实错误文案；非空时界面显示失败态 + 重试 */
  const error = ref('')
  /** 已加载到第几页（0 表示尚未加载） */
  const page = ref(0)
  const finished = ref(false)
  /** 服务端未读数（角标唯一来源） */
  const unreadTotal = ref(0)

  const unreadCount = computed(() => (userStore.isLoggedIn ? unreadTotal.value : 0))

  /** 拉未读数；角标失败不打扰用户，但清空旧值避免展示过期数字 */
  async function loadUnreadCount() {
    if (!userStore.isLoggedIn) {
      unreadTotal.value = 0
      return
    }
    try {
      const res: any = await messageApi.unreadCount()
      const payload = res?.data ?? res
      const n = Number(payload?.unreadCount)
      unreadTotal.value = Number.isFinite(n) && n > 0 ? n : 0
    } catch (err) {
      console.warn('[消息] 未读数加载失败', resolveError(err, '未读数加载失败'))
    }
  }

  async function fetchNext() {
    if (loading.value) return
    loading.value = true
    error.value = ''
    const next = page.value + 1
    try {
      const res: any = await messageApi.list({ pageNum: next, pageSize: PAGE_SIZE })
      const payload = res?.data ?? res
      const records: MallMessage[] = Array.isArray(payload?.records) ? payload.records : []
      messages.value = next === 1 ? records : [...messages.value, ...records]
      page.value = next

      const total = Number(payload?.total ?? 0)
      // 两种终止条件取其一：本页不满 / 已拿满 total
      finished.value = records.length < PAGE_SIZE || (total > 0 && messages.value.length >= total)
    } catch (err) {
      error.value = resolveError(err, '消息加载失败')
      // 停止 List 的自动加载，由界面「重试」重新走 refresh()
      finished.value = true
    } finally {
      loading.value = false
    }
  }

  /** App 启动时刷角标（App.vue 调用）；不拉列表 */
  async function load() {
    if (!userStore.isLoggedIn) {
      messages.value = []
      unreadTotal.value = 0
      finished.value = true
      return
    }
    await loadUnreadCount()
  }

  /** 下拉刷新 / 首次进入「消息」Tab：重灌第一页并同步未读数 */
  async function refresh() {
    if (!userStore.isLoggedIn) {
      messages.value = []
      page.value = 0
      finished.value = true
      error.value = ''
      unreadTotal.value = 0
      return
    }
    page.value = 0
    finished.value = false
    error.value = ''
    messages.value = []
    await Promise.all([fetchNext(), loadUnreadCount()])
  }

  /** 上拉加载更多（List 的 @load）；失败时由 error/finished 控制界面 */
  async function loadMore() {
    if (!userStore.isLoggedIn || finished.value || loading.value) return
    await fetchNext()
  }

  /** 单条已读：失败向上抛，由界面用真实错误提示 */
  async function markRead(id: string) {
    const target = messages.value.find(m => m.id === id)
    if (target?.read) return
    await messageApi.markRead(id)
    if (target) target.read = true
    unreadTotal.value = Math.max(0, unreadTotal.value - 1)
  }

  /** 全部已读：失败向上抛；成功后本地全部置读、角标归零 */
  async function markAllRead(): Promise<number> {
    if (!userStore.isLoggedIn) return 0
    const res: any = await messageApi.markAllRead()
    const payload = res?.data ?? res
    messages.value.forEach(m => {
      m.read = true
    })
    unreadTotal.value = 0
    return Number(payload?.updated ?? 0)
  }

  // 登录态变化：退出时清空，避免角标残留上一位买家的数字；
  // 登录成功（含登录页返回）立即刷一次角标，否则要等下次进入消息页才更新。
  watch(
    () => userStore.isLoggedIn,
    loggedIn => {
      if (!loggedIn) {
        messages.value = []
        page.value = 0
        error.value = ''
        finished.value = true
        unreadTotal.value = 0
        return
      }
      loadUnreadCount()
    }
  )

  return {
    messages,
    loading,
    error,
    finished,
    unreadTotal,
    unreadCount,
    load,
    refresh,
    loadMore,
    markRead,
    markAllRead,
    loadUnreadCount
  }
})
