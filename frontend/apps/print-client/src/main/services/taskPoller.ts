import axios from 'axios'
import Store from 'electron-store'
import AuthService from './auth'
import WebSocketService from './websocket'
import TaskService from './task'

/**
 * 离线兜底轮询。
 *
 * WebSocket 断开（网络抖动、服务端重启）期间，服务端任务不会主动推过来。
 * 这里在 WS 未连接时每 30 秒走一次 REST 轮询，把积压任务补拉下来；
 * WS 恢复后立即停止轮询，避免两条通道重复取任务。
 *
 * 服务端 poll 接口会把取到的任务置为 PRINTING，重复拉取仍会返回同一批任务，
 * 因此按 taskCode 做本地去重（只保留最近 500 个键）。
 */
class TaskPoller {
  private store = new Store()
  private timer: NodeJS.Timeout | null = null
  private pollIntervalMs = 30_000
  private seen = new Set<string>()
  private seenOrder: string[] = []

  start(): void {
    if (this.timer) return
    this.timer = setInterval(() => void this.poll(), this.pollIntervalMs)
    void this.poll()
  }

  stop(): void {
    if (this.timer) {
      clearInterval(this.timer)
      this.timer = null
    }
  }

  private async poll(): Promise<void> {
    // WS 在线时以推送为准，避免同一任务被两条通道重复取
    if (WebSocketService.getStatus().isConnected) return

    const auth = AuthService.getAuthState()
    if (!auth?.clientId || !auth?.authKey) return

    const serverUrl = (this.store.get('serverUrl') as string | undefined)?.replace(/\/+$/, '')
    if (!serverUrl) return

    try {
      const res = await axios.post(
        `${serverUrl}/api/v2/print/client/tasks/poll`,
        null,
        {
          params: { clientId: auth.clientId, authKey: auth.authKey, limit: 10 },
          timeout: 15_000,
        },
      )
      const body = res.data?.data || res.data || {}
      const tasks = body.tasks || []
      for (const task of tasks) {
        const key = String(task.taskCode || task.taskId)
        if (!key || this.seen.has(key)) continue
        this.remember(key)
        TaskService.handleServerTask(task)
      }
    } catch {
      // 离线/服务不可达：下一轮继续，不打扰用户
    }
  }

  private remember(key: string): void {
    this.seen.add(key)
    this.seenOrder.push(key)
    if (this.seenOrder.length > 500) {
      const oldest = this.seenOrder.shift()
      if (oldest) this.seen.delete(oldest)
    }
  }
}

const instance = new TaskPoller()
export default instance
