import axios from 'axios'
import type { AxiosInstance, AxiosRequestConfig, ResponseType } from 'axios'
import { message } from 'ant-design-vue'
import { useUserStore } from '@/stores/user'
import { refreshTokenAndRetry, getToken, isTokenExpired, clearTokenVerifyCache } from './tokenRefresher'
import { trackApiCall, addSentryBreadcrumb } from './performanceMonitor'
import { reportError, createRequest } from '@ai-ready/utils'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'

NProgress.configure({ showSpinner: false, minimum: 0.1 })

/**
 * 统一请求层（pc-admin 接入版）
 *
 * <p>拦截器/重试/解包/wrapper 判定的通用逻辑已经下沉到 `@ai-ready/utils` 的
 * `createRequest` 工厂（供 8 个端共用）。本文件只保留 pc-admin 特有的部分，通过
 * 工厂的回调/钩子注入：</p>
 * - token 来源与「即将过期先刷新」的预判（tokenRefresher）
 * - 租户头 `X-Tenant-Id`
 * - NProgress、请求耗时埋点、Sentry 面包屑、错误上报
 * - 401/403 的提示与跳登录（useUserStore + handleUnauthorized）
 * - `raw` 模式、Page/裸响应透传等业务解包口径
 *
 * <p>对外契约保持不变：默认导出 `request` 的方法集合、`request.get(url, params)` 的
 * 参数探测规则、命名导出的类型与 `handleUnauthorized` 都与改造前一致，业务页面零改动。</p>
 */

// ── 类型定义 ────────────────────────────────────────────

/** 统一响应结构（支持透传后端返回的额外字段如 records/total 等） */
export interface ApiResponse<T = any> {
  success: boolean
  code: number
  message: string
  data: T
  timestamp: number
  /** 允许后端透传分页等额外字段（拦截器对 records+total 格式透传不拆包） */
  [key: string]: any
}

/** 分页响应 */
export interface PageResponse<T = any> {
  records: T[]
  total: number
  current: number
  size: number
  pages: number
}

/** 重试配置 */
export interface RetryConfig {
  /** 最大重试次数（快捷别名），默认 3 */
  retry?: number
  /** 最大重试次数，默认 3 */
  maxRetries?: number
  /** 基础延迟（毫秒），默认 1000 */
  retryDelay?: number
  /** 判断是否应重试该请求（默认只重试 GET） */
  shouldRetry?: (config: any) => boolean
  /** 自定义重试条件（默认：5xx 和网络错误） */
  retryCondition?: (error: any) => boolean
}

/**
 * 请求选项（调用方可传入的配置）
 * 同时支持重试配置 + Axios 原生配置
 */
export interface RequestOptions extends RetryConfig {
  /** 跳过 Token 刷新逻辑（登录/登出/验证码等场景） */
  _skipAuthRefresh?: boolean
  /** 自定义请求头 */
  headers?: Record<string, string>
  /** 请求超时（毫秒）；不传则用实例默认值 30000 */
  timeout?: number
  /** 响应类型（如 'blob' 用于文件下载） */
  responseType?: ResponseType
  /** URL 查询参数（仅用于 post/put/patch/delete 的 URL 参数） */
  params?: Record<string, any>
  /** 请求体（用于 delete 方法） */
  data?: any
  /**
   * 原始响应模式：
   * - 不拼实例的 baseURL（调用方传入完整路径，例如 `/api/crm/...`）
   * - 跳过业务解包（直接返回 response.data）
   * 用于后端不返回统一 wrapper 的端点；token / 租户头仍由拦截器统一注入。
   */
  raw?: boolean
}

// ── 未授权处理（业务特有：清 store + 跳登录） ──────────

/** 清除登录状态并跳转登录页 */
export function handleUnauthorized() {
  console.warn('[Auth] handleUnauthorized - 清除登录状态并跳转登录页')
  clearTokenVerifyCache() // 清除 token 验证缓存，防止使用过期缓存
  try {
    const userStore = useUserStore()
    userStore.token = ''
    userStore.userId = 0
    userStore.tenantId = 0
    userStore.userInfo = null
    userStore.permissions = []
    userStore.roles = []
    userStore.menus = []
  } catch (e) {
    console.error('清除用户状态失败:', e)
  }
  localStorage.removeItem('token')
  localStorage.removeItem('tenantId')
  if (window.location.pathname !== '/login') {
    window.location.href = '/login'
  }
}

/**
 * 请求级调试日志默认关闭 —— 监控页轮询一次就是 5 个请求，开着会把控制台刷满。
 * 需要时在控制台执行 `localStorage.setItem('debug:requests', '1')` 后刷新；
 * 关闭：`localStorage.removeItem('debug:requests')`。
 */
const shouldLogRequest = (): boolean =>
  import.meta.env.DEV &&
  typeof localStorage !== 'undefined' &&
  localStorage.getItem('debug:requests') === '1'

/** 供工厂用的内部配置字段（token/耗时等挂在 config 上） */
interface PcAdminConfig extends AxiosRequestConfig {
  _requestStartTime?: number
  _skipAuthRefresh?: boolean
  _raw?: boolean
  _retryCount?: number
  headers?: any
}

// ── 用工厂构建实例 ─────────────────────────────────────

const R = '[DEBUG:req]'

const client = createRequest({
  axios: axios as any,
  baseURL: '/api',
  timeout: 30000,
  headers: { 'Content-Type': 'application/json' },
  /** 解包策略与改造前一致：返回 `response.data.data`（裸响应/Page 透传） */
  unwrap: 'data',
  /**
   * 重试口径与改造前一致：默认 2 次、只重试 GET、只重试 5xx 与网络错误。
   * 差异保留一处 —— `_skipAuthRefresh` 的请求（登录/登出/验证码等）不再重试。
   */
  retry: {
    maxRetries: 2,
    retryDelay: 800,
    shouldRetry: (config) => (config.method || '').toUpperCase() === 'GET',
    retryCondition: (error) => {
      if (!error?.response) return true
      const status = error.response.status
      return status >= 500 && status < 600
    },
  },
  /**
   * 5xx/网络错误提示节流 5 秒。
   *
   * <p>后端重启的几十秒里，页面上每个轮询接口都会失败并各自重试 2 次 ——
   * 若逐次弹错，会瞬间刷出几十条 toast（2026-12-06 实报「错误提示泄露到页面上」）。
   * 5 秒内只提示一次“服务暂时不可用”，细节留在控制台。</p>
   */
  serverErrorThrottle: 5000,
  /** 403 提示沿用原行为：不节流，逐次提示后端原因 */
  forbiddenThrottle: 0,
  getToken,
  shouldRefreshToken: isTokenExpired,
  refreshToken: refreshTokenAndRetry,
  showError: (msg: string) => {
    message.error(msg)
  },
  showServerError: () => {
    message.error('服务暂时不可用，请稍后重试')
  },
  onUnauthorized: () => {
    handleUnauthorized()
  },
  beforeUnauthorized: () => {
    clearTokenVerifyCache()
  },

  debug: shouldLogRequest,

  /** 租户头：只从 localStorage 取真实值 */
  extraHeaders: (config: any) => {
    // 后端唯一消费的是 X-Tenant-Id（TenantHeaderInterceptor），不要再发 tenantId
    // 这种没有消费方的头 —— 只会让后来者以为有两套约定。
    // ⚠️ 不再回落到 '1'：回落会让未初始化的会话以「平台租户」身份发请求，
    // 且后端 TenantHeaderInterceptor 会因头与会话租户不一致而 403（2026-09-20）。
    // 拿不到租户时索性不发该头，交由后端使用会话租户。
    const tenantId = localStorage.getItem('tenantId')
    if (tenantId) {
      config.headers = config.headers || {}
      config.headers['X-Tenant-Id'] = tenantId
    }
  },

  onRequestStart: (config: any) => {
    const url = `${config.baseURL || ''}${config.url || ''}`
    if (shouldLogRequest()) {
      console.warn(
        `${R} ➡️ ${config.method?.toUpperCase() || 'GET'} ${url}`,
        { hasToken: !!getToken(), skipRefresh: !!config._skipAuthRefresh }
      )
    }
    // 请求开始：启动进度条
    NProgress.start()
    // 请求时间戳，用于性能监控
    ;(config as PcAdminConfig)._requestStartTime = Date.now()
    // Sentry 面包屑：记录 API 请求开始
    addSentryBreadcrumb(
      `API ${config.method?.toUpperCase() || 'GET'} ${config.url || ''}`,
      {
        method: config.method?.toUpperCase(),
        url: config.url,
        baseURL: config.baseURL,
      },
      'api'
    )
  },

  onRequestEnd: (config: any) => {
    // 请求完成/失败：结束进度条
    NProgress.done()

    const startTime = config?._requestStartTime as number | undefined
    if (!startTime) return
    const duration = Date.now() - startTime
    const url = config.url || ''
    const method = config.method?.toUpperCase() || 'GET'
    // 失败时 axios 的 error.config 里没有 status，交给 error 分支之外的守卫处理
    trackApiCall(url, method, duration, (config as any)._responseStatus ?? 200)
    if (duration > 2000) {
      console.warn(`[API] 慢请求: ${method} ${url} — ${duration}ms`)
    }
  },

  /** HTTP 4xx 上报 Sentry（5xx/网络失败不报，避免后端重启灌满 Sentry） */
  reportHttpError: (info) => {
    reportError({
      type: 'ajax',
      error: info.message || 'API请求失败',
      timestamp: new Date().toISOString(),
      url: info.url,
      stack: info.stack,
      extra: { status: info.status, method: info.method },
    })
  },
}) as any

/** 底层 axios 实例（保持与原 `service` 等价的可用性） */
const service: AxiosInstance = client.service

// ── 导出：保持与改造前完全一致的调用方式 ────────────────

export const defaultRetryConfig = {
  maxRetries: 2,
  retryDelay: 800,
  shouldRetry: (config: any) => {
    const method = config.method?.toUpperCase() || ''
    return method === 'GET'
  },
  retryCondition: (error: any) => {
    if (!error.response) return true
    const status = error.response.status
    return status >= 500 && status < 600
  }
}

/**
 * 请求对象。方法签名与改造前一致（工厂实现）：
 *   request.get(url, params) / request.get(url, params, options) / request.getWithOptions(url, options)
 *   request.post/put/delete/patch(url, data?, options?)
 *   request.request(config)
 */
export const request = client as {
  get<T = any, R = any>(url: string, paramsOrOptions?: any, options?: RequestOptions): Promise<R>
  getWithOptions<T = any, R = any>(url: string, options?: RequestOptions): Promise<R>
  post<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  put<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  delete<T = any, R = any>(url: string, options?: RequestOptions): Promise<R>
  patch<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  request<T = any>(config: AxiosRequestConfig & RequestOptions): Promise<T>
}

/** 底层 axios 实例（少数直接使用它的调用方仍可用） */
export { service }

export default request
