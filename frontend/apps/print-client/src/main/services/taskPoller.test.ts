/**
 * TaskPoller 单元测试
 *
 * 覆盖：WS 在线跳过、未登录跳过、正常补拉、同一 taskCode 去重、请求失败静默。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import axios from 'axios'
import { mockStore } from '../test-setup'

const handleServerTask = vi.fn()
const wsStatus = { isConnected: false }
const authState: any = { clientId: 7, authKey: 'key' }

vi.mock('./task', () => ({ default: { handleServerTask } }))
vi.mock('./websocket', () => ({ default: { getStatus: () => wsStatus } }))
vi.mock('./auth', () => ({ default: { getAuthState: () => authState } }))

let poller: any

beforeEach(async () => {
  mockStore.clear()
  mockStore.set('serverUrl', 'http://localhost:8080/')
  vi.clearAllMocks()
  wsStatus.isConnected = false
  authState.clientId = 7
  authState.authKey = 'key'
  vi.resetModules()
  poller = (await import('./taskPoller')).default
})

describe('TaskPoller', () => {
  it('WS 在线时不走 REST 轮询', async () => {
    wsStatus.isConnected = true
    await poller.poll()
    expect(axios.post).not.toHaveBeenCalled()
  })

  it('未登录时不轮询', async () => {
    authState.clientId = null
    await poller.poll()
    expect(axios.post).not.toHaveBeenCalled()
  })

  it('补拉到任务后交给 TaskService', async () => {
    const post = axios.post as any
    post.mockResolvedValue({
      data: { data: { tasks: [{ taskId: 1, taskCode: 'T1' }, { taskId: 2, taskCode: 'T2' }] } },
    })
    await poller.poll()
    expect(axios.post).toHaveBeenCalledTimes(1)
    expect(handleServerTask).toHaveBeenCalledTimes(2)
    expect(handleServerTask).toHaveBeenCalledWith(expect.objectContaining({ taskCode: 'T1' }))
  })

  it('同一 taskCode 只处理一次', async () => {
    const post = axios.post as any
    post.mockResolvedValue({
      data: { data: { tasks: [{ taskId: 1, taskCode: 'T1' }] } },
    })
    await poller.poll()
    await poller.poll()
    expect(handleServerTask).toHaveBeenCalledTimes(1)
  })

  it('请求失败时静默，不抛异常', async () => {
    const post = axios.post as any
    post.mockRejectedValue(new Error('offline'))
    await expect(poller.poll()).resolves.toBeUndefined()
    expect(handleServerTask).not.toHaveBeenCalled()
  })
})
