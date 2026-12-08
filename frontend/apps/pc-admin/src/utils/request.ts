import axios from 'axios'
import type { AxiosInstance, AxiosRequestConfig, AxiosResponse, InternalAxiosRequestConfig, AxiosRequestHeaders, ResponseType } from 'axios'
import { message } from 'ant-design-vue'
import { useUserStore } from '@/stores/user'
import { refreshTokenAndRetry, getToken, isTokenExpired, clearTokenVerifyCache } from './tokenRefresher'
import { trackApiCall, addSentryBreadcrumb } from './performanceMonitor'
import { reportError } from '@ai-ready/utils'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'

NProgress.configure({ showSpinner: false, minimum: 0.1 })

/**
 * 5xx 全局提示节流。
 *
 * 后端重启的几十秒里，页面上每个轮询接口都会失败并各自重试 2 次 ——
 * 若逐次弹错，会瞬间刷出几十条 toast（2026-12-06 实报「错误提示泄露到页面上」）。
 * 5 秒内只提示一次“服务暂时不可用”，细节留在控制台。
 */
let lastServerErrorToastAt = 0
function showServerUnavailableOnce() {
  const now = Date.now()
  if (now - lastServerErrorToastAt < 5000) return
  lastServerErrorToastAt = now
  message.error('服务暂时不可用，请稍后重试')
}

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
  shouldRetry?: (config: InternalAxiosRequestConfig) => boolean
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
   * - 不拼实例的 `/api` 前缀（调用方传入完整路径，例如 `/api/crm/...`）
   * - 跳过业务解包（直接返回 response.data）
   * 用于后端不返回统一 wrapper 的端点；token / 租户头仍由拦截器统一注入。
   */
  raw?: boolean
}

/** 扩展的 Axios 请求配置 */
interface ExtendedAxiosRequestConfig extends Partial<InternalAxiosRequestConfig> {
  retryConfig?: RetryConfig
  _retryCount?: number
  _skipAuthRefresh?: boolean
  _requestStartTime?: number
  /** 原始响应模式（见 RequestOptions.raw） */
  _raw?: boolean
}

// ── 默认重试配置 ────────────────────────────────────────

export const defaultRetryConfig: Required<Omit<RetryConfig, 'retry'>> = {
  maxRetries: 2,
  retryDelay: 800,
  shouldRetry: (config: InternalAxiosRequestConfig) => {
    const method = config.method?.toUpperCase() || ''
    return method === 'GET'
  },
  retryCondition: (error: any) => {
    if (!error.response) return true
    const status = error.response.status
    return status >= 500 && status < 600
  }
}

// ── 创建 Axios 实例 ─────────────────────────────────────

const service: AxiosInstance = axios.create({
  baseURL: '/api',
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json'
  }
})

// ── 请求拦截器 ──────────────────────────────────────────

const R = '[DEBUG:req]'

/**
 * 请求级调试日志默认关闭 —— 监控页轮询一次就是 5 个请求，开着会把控制台刷满。
 * 需要时在控制台执行 `localStorage.setItem('debug:requests', '1')` 后刷新；
 * 关闭：`localStorage.removeItem('debug:requests')`。
 */
const shouldLogRequest = (): boolean =>
  import.meta.env.DEV &&
  typeof localStorage !== 'undefined' &&
  localStorage.getItem('debug:requests') === '1'

service.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    const token = getToken()
    const url = `${config.baseURL || ''}${config.url || ''}`
    const skipRefresh = !!(config as ExtendedAxiosRequestConfig)._skipAuthRefresh

    if (shouldLogRequest()) {
      console.warn(`${R} ➡️ ${config.method?.toUpperCase() || 'GET'} ${url}`, { hasToken: !!token, skipRefresh })
    }

    // 检查 Token 是否即将过期，若是则尝试刷新
    if (token && isTokenExpired(token) && !skipRefresh) {
      console.warn(`${R} Token已过期, 尝试刷新: ${url}`)
      return refreshTokenAndRetry((newToken) => {
        config.headers.Authorization = `Bearer ${newToken}`
        return Promise.resolve(config)
      })
    }

    if (token) {
      config.headers.Authorization = `Bearer ${token}`
    }

    // 添加租户请求头（只从 localStorage 取真实值）。
    // 后端唯一消费的是 X-Tenant-Id（TenantHeaderInterceptor），不要再发 tenantId
    // 这种没有消费方的头 —— 只会让后来者以为有两套约定。
    // ⚠️ 不再回落到 '1'：回落会让未初始化的会话以「平台租户」身份发请求，
    // 且后端 TenantHeaderInterceptor 会因头与会话租户不一致而 403（2026-09-20）。
    // 拿不到租户时索性不发该头，交由后端使用会话租户。
    const tenantId = localStorage.getItem('tenantId')
    if (tenantId) {
      config.headers['X-Tenant-Id'] = tenantId
    }

    // FormData 上传（证件/附件/头像等）：必须移除全局默认的 application/json，
    // 交由 axios/浏览器写入 multipart/form-data 与 boundary；
    // 否则后端按非 multipart 解析，报 “Current request is not a multipart request”
    if (typeof FormData !== 'undefined' && config.data instanceof FormData) {
      const headers: any = config.headers
      if (typeof headers.delete === 'function') {
        headers.delete('Content-Type')
      } else {
        delete headers['Content-Type']
      }
    }

    // 请求开始：启动进度条
    NProgress.start()

    // 添加请求时间戳用于性能监控
    ;(config as any)._requestStartTime = Date.now()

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

    return config
  },
  (error) => {
    return Promise.reject(error)
  }
)

// ── 响应拦截器 ──────────────────────────────────────────

/**
 * 从错误响应体里取后端业务文案。
 *
 * <p>后端 `GlobalExceptionHandler` 把 `BusinessException` 按错误码映射成 HTTP 4xx/5xx，
 * 响应体仍是 `{ code, message, data }` —— 可读原因在 `message` 里
 * （例如「该往来单位已被业务单据引用，不能删除；请改用「停用」」）。
 * 错误分支若不取它、只按状态码弹通用文案，业务原因就整段丢失。</p>
 */
function extractServerMessage(data: any): string {
  if (!data) return ''
  if (typeof data === 'string') return data
  if (typeof data === 'object') {
    const m = data.message ?? data.msg
    return typeof m === 'string' ? m : ''
  }
  return ''
}

service.interceptors.response.use(
  (response: AxiosResponse<ApiResponse>) => {
    const url = `${response.config.baseURL || ''}${response.config.url || ''}`
    if (shouldLogRequest()) {
      console.warn(`${R} ⬅️ ${response.config.method?.toUpperCase() || 'GET'} ${url} → ${response.status}`)
    }

    // 请求完成：结束进度条
    NProgress.done()

    // 记录 API 调用耗时
    const startTime = (response.config as any)._requestStartTime
    if (startTime) {
      const duration = Date.now() - startTime
      const url = response.config.url || ''
      const method = response.config.method?.toUpperCase() || 'GET'
      const status = response.status
      trackApiCall(url, method, duration, status)
      if (duration > 2000) {
        console.warn(`[API] 慢请求: ${method} ${url} — ${duration}ms`)
      }
    }

    // 原始响应模式：不解包、不做 code 判断，直接把响应体交给调用方
    if ((response.config as ExtendedAxiosRequestConfig)._raw) {
      return response.data as any
    }

    // Blob 响应直接返回（文件下载等）
    if (response.config.responseType === 'blob') {
      return response.data as any
    }

    const resData = response.data

    // ── 原始数组响应直接返回（非 wrapper 格式） ─────────
    if (Array.isArray(resData)) {
      return resData
    }

    // ── Page 对象响应直接返回（{ records, total } 格式，非 wrapper） ──
    if (resData && typeof resData === 'object' && !Array.isArray(resData) && 'records' in resData && 'total' in resData) {
      return resData
    }

    // ── 标准 wrapper 响应处理 ──────────────────────────
    const { code, message: msg, data } = resData

    // 成功判定：
    //   - 包装响应带 code 字段：200 / '200' / success===true 视为成功
    //   - 裸响应（无 code 字段，如本系统财务模块 Controller 直接返回裸 VO/String/Page）视为成功，
    //     避免 self-自研裸返回被前端误判为业务错误而弹"请求失败"（付款单/预付款单/收款单等）
    const hasCode = resData !== null && typeof resData === 'object' && !Array.isArray(resData) && ('code' in resData)
    const isOk = hasCode
      ? code === 200 || (code as unknown) === '200' || (code as unknown) === 0 || (resData as any).success === true
      : true
    if (isOk) {
      // Map 型响应（无 data 字段）整体返回，包装型返回 data
      return (data !== undefined ? data : resData) as any
    }

    // 业务错误：401 → Token 刷新 或 被踢下线
    if (code === 401) {
      const config = response.config as ExtendedAxiosRequestConfig
      if (config.url?.includes('/auth/login')) {
        message.error(msg || '登录失败')
        return Promise.reject(new Error(msg || '登录失败'))
      }
      // 被踢下线场景：显示具体提示
      const isKicked = msg?.includes('踢下线') || msg?.includes('已过期')
      if (!config._skipAuthRefresh && !isKicked) {
        return refreshTokenAndRetry((newToken) => {
          config.headers.Authorization = `Bearer ${newToken}`
          config._skipAuthRefresh = true
          return service(config)
        })
      }
      message.error(msg || (isKicked ? '账号已在其他设备登录' : '登录已过期'))
      handleUnauthorized()
      return Promise.reject(new Error(msg || '登录已过期'))
    }

    // 403 → 权限不足（不自动登出）
    if (code === 403) {
      message.error(msg || '没有操作权限')
      return Promise.reject(new Error(msg || '权限不足'))
    }

    // [调试] 定位"请求失败"来源：打印触发业务错误的接口与响应体
    console.warn('[REQ_FAIL]', response?.config?.url || '', 'code=', code, 'msg=', msg, 'body=', resData)
    message.error(msg || '请求失败')
    return Promise.reject(new Error(msg))
  },
  async (error) => {
    const config = error.config as ExtendedAxiosRequestConfig
    const url = `${config?.baseURL || ''}${config?.url || ''}`
    console.warn(`[API] ${config?.method?.toUpperCase() || '?'} ${url} → ${error.response?.status || '网络错误'}`, error.message)

    // 通过错误上报系统记录。
    // 5xx / 网络失败（后端重启、断网）不上报 —— 否则一次重启会灌满 Sentry，
    // 且上报请求本身也打向同一下线的后端。
    const httpStatus = error.response?.status
    if (httpStatus && httpStatus < 500) {
      reportError({
        type: 'ajax',
        error: error.message || 'API请求失败',
        timestamp: new Date().toISOString(),
        url,
        stack: error.stack,
        extra: { status: httpStatus, method: config?.method }
      })
    }

    // 请求失败：结束进度条
    NProgress.done()

    // 记录失败的 API 调用耗时
    if (config) {
      const startTime = (config as any)._requestStartTime
      if (startTime) {
        const duration = Date.now() - startTime
        const url = config.url || ''
        const method = config.method?.toUpperCase() || 'GET'
        const status = error.response?.status || 0
        trackApiCall(url, method, duration, status)
      }
    }

    // 网络错误或服务端错误时尝试重试
    if (config && !config._skipAuthRefresh) {
      const userConfig = config.retryConfig || {}
      const maxRetries = userConfig.retry ?? userConfig.maxRetries ?? defaultRetryConfig.maxRetries
      const retryDelay = userConfig.retryDelay ?? defaultRetryConfig.retryDelay
      const shouldRetry = userConfig.shouldRetry ?? defaultRetryConfig.shouldRetry
      const retryCondition = userConfig.retryCondition ?? defaultRetryConfig.retryCondition

      const isRetryAllowed = shouldRetry(config as InternalAxiosRequestConfig)
      const matchesRetryCondition = retryCondition(error)
      const retryCount = config._retryCount || 0

      if (isRetryAllowed && matchesRetryCondition && retryCount < maxRetries) {
        config._retryCount = retryCount + 1
        const delay = retryDelay * Math.pow(2, retryCount) + Math.random() * 1000
        console.warn(`[API] 重试 ${config._retryCount}/${maxRetries}: ${config.method?.toUpperCase() || 'GET'} ${config.url} — ${Math.round(delay)}ms 后重试`)
        await new Promise((resolve) => setTimeout(resolve, delay))
        return service(config)
      }
    }

    // 处理 HTTP 错误
    if (error.response) {
      const { status } = error.response
      // 后端业务拒绝（BusinessException）会按错误码映射成 HTTP 4xx，此时**响应体里带着可读原因**
      // （例如「该往来单位已被业务单据引用，不能删除；请改用「停用」」）。
      // 口径：**服务端有 message 就用它**，没有才回落到通用文案。
      const serverMsg = extractServerMessage(error.response.data)
      if (status >= 500) {
        // 网关/后端不可用：只提示一次，不把 "请求错误 (502)" 这种原始文案铺到页面
        console.error('[API] 服务端错误', status, url, serverMsg)
        showServerUnavailableOnce()
      } else {
        switch (status) {
          case 401:
            if (!config?._skipAuthRefresh) {
              try {
                return await refreshTokenAndRetry((newToken) => {
                  config.headers.Authorization = `Bearer ${newToken}`
                  config._skipAuthRefresh = true
                  return service(config)
                })
              } catch {
                // refreshTokenAndRetry 内部已处理跳转，此处作为安全保障
                handleUnauthorized()
                return Promise.reject(error)
              }
            }
            handleUnauthorized()
            break
          case 403:
            message.error(serverMsg || '拒绝访问')
            break
          case 404:
            message.error(serverMsg || '请求资源不存在')
            break
          default:
            message.error(serverMsg || `请求错误 (${status})`)
        }
      }
    } else if (error.code === 'ECONNABORTED') {
      showServerUnavailableOnce()
    } else {
      showServerUnavailableOnce()
    }

    return Promise.reject(error)
  }
)

// ── 未授权处理 ──────────────────────────────────────────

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

// ── 工具：从 RequestOptions 构建 ExtendedAxiosRequestConfig ──

function buildConfig(options?: RequestOptions): ExtendedAxiosRequestConfig {
  const config: ExtendedAxiosRequestConfig = {}
  if (!options) return config

  // 提取重试配置
  if (options.retry !== undefined || options.maxRetries !== undefined ||
      options.retryDelay !== undefined || options.shouldRetry !== undefined ||
      options.retryCondition !== undefined) {
    config.retryConfig = {
      retry: options.retry,
      maxRetries: options.maxRetries,
      retryDelay: options.retryDelay,
      shouldRetry: options.shouldRetry,
      retryCondition: options.retryCondition,
    }
  }

  // 提取 Axios 原生配置
  if (options.headers) config.headers = options.headers as AxiosRequestHeaders
  if (options.timeout !== undefined) config.timeout = options.timeout
  if (options.responseType) config.responseType = options.responseType
  if (options.params) config.params = options.params
  if (options.data !== undefined) config.data = options.data
  if (options._skipAuthRefresh) config._skipAuthRefresh = true
  if (options.raw) {
    // raw 模式使用调用方给的完整路径，不再拼实例的 /api 前缀
    config.baseURL = ''
    config._raw = true
  }

  return config
}

// ── 封装请求方法 ────────────────────────────────────────

/**
 * RequestOptions 的已知键。仅当第二参的**全部键**都在此集合内时才判定为 options。
 *
 * <p>原先只探测 `_skipAuthRefresh/headers/responseType/...` 是否存在，业务查询参数里
 * 只要出现同名键（例如 `{ headers: 1 }`）就会被误判成配置对象，参数整包丢失。
 * 改为「全键匹配」后，混合对象（查询参数）一定走 params 分支。</p>
 */
const REQUEST_OPTION_KEYS = new Set([
  'retry', 'maxRetries', 'retryDelay', 'shouldRetry', 'retryCondition',
  '_skipAuthRefresh', 'headers', 'timeout', 'responseType', 'params', 'data', 'raw',
])

function isRequestOptions(value: unknown): value is RequestOptions {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    return false
  }
  const keys = Object.keys(value as Record<string, unknown>)
  return keys.length > 0 && keys.every(key => REQUEST_OPTION_KEYS.has(key))
}

export const request = {
  /**
   * GET 请求。
   *
   * 推荐写法：
   *   request.get(url, params)                  — 仅查询参数
   *   request.get(url, params, options)         — 查询参数 + 选项
   *   request.get(url, undefined, options)      — 仅选项
   *   request.getWithOptions(url, options)      — 仅选项（语义最明确，新代码请用这个）
   *
   * 历史写法 `request.get(url, options)` 仍兼容（第二参全部键都属于 RequestOptions 时生效）。
   */
  get<T = any, R = any>(url: string, paramsOrOptions?: any, options?: RequestOptions): Promise<R> {
    let params: any
    let opts: RequestOptions | undefined

    if (paramsOrOptions !== undefined) {
      if (isRequestOptions(paramsOrOptions)) {
        opts = paramsOrOptions
      } else {
        params = paramsOrOptions
        opts = options
      }
    } else {
      opts = options
    }

    const config = buildConfig(opts)
    // options 里没带 params 时才使用第二参；options.params 优先（与旧行为一致）
    if (params !== undefined && !opts?.params) {
      config.params = params
    }
    if (opts?._skipAuthRefresh) config._skipAuthRefresh = true

    // 第二个类型参数 R 对齐 axios 的「解包后的响应体」语义（不传时仍为 any，与旧行为一致）
    return service.get<any, R>(url, config)
  },

  /** GET 请求（仅选项，无查询参数）。语义明确，不会被参数对象误判。 */
  getWithOptions<T = any, R = any>(url: string, options?: RequestOptions): Promise<R> {
    const config = buildConfig(options)
    if (options?._skipAuthRefresh) config._skipAuthRefresh = true
    return service.get<any, R>(url, config)
  },

  post<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R> {
    const config = buildConfig(options)
    if (options?._skipAuthRefresh) config._skipAuthRefresh = true
    return service.post<any, R>(url, data, config)
  },

  put<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R> {
    const config = buildConfig(options)
    if (options?._skipAuthRefresh) config._skipAuthRefresh = true
    return service.put<any, R>(url, data, config)
  },

  delete<T = any, R = any>(url: string, options?: RequestOptions): Promise<R> {
    const config = buildConfig(options)
    if (options?._skipAuthRefresh) config._skipAuthRefresh = true
    return service.delete<any, R>(url, config)
  },

  /** PATCH 方法 */
  patch<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R> {
    const config = buildConfig(options)
    if (options?._skipAuthRefresh) config._skipAuthRefresh = true
    return service.patch<any, R>(url, data, config)
  },

  /** 通用请求方法（直接调用 axios） */
  request<T = any>(config: AxiosRequestConfig & RequestOptions): Promise<T> {
    const finalConfig = buildConfig(config)
    if (config?._skipAuthRefresh) finalConfig._skipAuthRefresh = true
    return service.request(finalConfig)
  }
}

export default request
