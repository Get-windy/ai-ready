/**
 * 统一请求工厂（跨端共用）
 *
 * 设计口径：
 * 1. **不依赖任何 app，也不引入新依赖** —— 本包没有声明 axios，因此工厂接收调用方
 *    传入的 axios 实例（纯函数 + 副作用注入），各端用自己 node_modules 里的 axios。
 *    这样既避免了 pnpm 严格 node_modules 下的「隐式依赖」问题，也不改 package.json。
 * 2. **与 pc-admin 现状行为一致**：默认 baseURL `/api`、超时 30000、token 从
 *    localStorage `token` 读、响应解包 `'data'`（返回 `response.data.data`）、
 *    401 走调用方注入的刷新/跳转回调、业务码 403/4xx 弹错。
 *    目的是让 apps/pc-admin/src/utils/request.ts 换成工厂后，业务调用方零改动。
 * 3. **各端差异全部走配置**：token key、信封策略、超时、403 节流窗口、
 *    额外请求头（租户头等）、提示函数、调试日志、NProgress 等都是可选项。
 *
 * 覆盖目标（后续迭代逐个接入）：
 * - pc-admin      → 解包 'data'、token key 'token'、30s
 * - mobile-admin  → 解包 'none'（保留信封，页面自己 unwrap）、10s、403 提示节流 3s
 * - driver-delivery → 解包 'data'、裸 localStorage token、提示用 vant showToast
 * - partner-portal  → 解包 'data'、token key 'partner_token'、baseURL '/api/partner'
 * - mobile-mall   → 解包 'data'、baseURL '/api/v1/mall'
 */

// ── 类型定义（只依赖 axios 的结构子集，便于跨 axios 版本/多份 axios 实例复用） ──

/** 兼容任意 axios 版本的最小请求配置形状 */
export interface HttpRequestConfig {
  url?: string
  method?: string
  baseURL?: string
  headers?: any
  params?: any
  data?: any
  timeout?: number
  responseType?: string
  [key: string]: any
}

/** 兼容任意 axios 版本的最小响应形状 */
export interface HttpRawResponse {
  data: any
  status: number
  config: HttpRequestConfig
  headers?: any
  [key: string]: any
}

/** 调用方需要注入的 axios 能力（就是 axios 实例本身，或 `axios.create()` 的返回值） */
export interface AxiosLike {
  (config: HttpRequestConfig): Promise<any>
  request<T = any>(config: HttpRequestConfig): Promise<T>
  create?(config?: HttpRequestConfig): AxiosLike
  defaults?: HttpRequestConfig
  interceptors?: any
  // 第二个类型参数对齐 axios 原生签名（`get<T, R = AxiosResponse<T>>`），
  // 工厂内部用 `instance.get!<any, R>` 指定最终返回类型。
  get?<T = any, R = T>(url: string, config?: HttpRequestConfig): Promise<R>
  post?<T = any, R = T>(url: string, data?: any, config?: HttpRequestConfig): Promise<R>
  put?<T = any, R = T>(url: string, data?: any, config?: HttpRequestConfig): Promise<R>
  delete?<T = any, R = T>(url: string, config?: HttpRequestConfig): Promise<R>
  patch?<T = any, R = T>(url: string, data?: any, config?: HttpRequestConfig): Promise<R>
}

/** 响应解包策略 */
export type UnwrapStrategy =
  /** 返回 `response.data.data`（信封里有 data 才取，否则退回整体）；pc-admin 现状 */
  | 'data'
  /** 原样返回整个信封 `response.data`；页面/调用方自行 unwrap */
  | 'envelope'
  /** 完全不解包，返回原始 `response`；调用方自己看 status/data */
  | 'none'

/** 分页/裸对象透传判定用（与 pc-admin 现有口径一致） */
export interface CreateRequestRetryConfig {
  /** 最大重试次数（快捷别名） */
  retry?: number
  /** 最大重试次数 */
  maxRetries?: number
  /** 基础延迟（毫秒，按 2^n 退避） */
  retryDelay?: number
  /** 哪些请求允许重试（默认只重试 GET） */
  shouldRetry?: (config: HttpRequestConfig) => boolean
  /** 哪些错误允许重试（默认 5xx 与网络错误） */
  retryCondition?: (error: any) => boolean
}

/** 单次请求可传的选项（与 Axios 原生配置合并） */
export interface RequestOptions extends CreateRequestRetryConfig {
  /** 跳过 token 刷新逻辑（登录/登出/验证码等场景） */
  _skipAuthRefresh?: boolean
  /** 自定义请求头 */
  headers?: Record<string, string>
  /** 本次请求超时（毫秒） */
  timeout?: number
  /** 响应类型（如 'blob' 用于文件下载） */
  responseType?: string
  /** URL 查询参数 */
  params?: Record<string, any>
  /** 请求体 */
  data?: any
  /**
   * 原始响应模式：
   * - 不拼实例的 baseURL（调用方传完整路径）
   * - 跳过业务解包，直接返回 `response.data`
   */
  raw?: boolean
}

/** 内置 axios 配置里我们额外挂的字段 */
export interface InternalHttpConfig extends HttpRequestConfig {
  retryConfig?: CreateRequestRetryConfig
  _retryCount?: number
  _skipAuthRefresh?: boolean
  /** 只跳过重试、仍走 401 刷新（app 侧若不需要这种区分可忽略） */
  _skipRetry?: boolean
  /** 原始响应模式（见 RequestOptions.raw） */
  _raw?: boolean
}

export interface CreateRequestOptions {
  /** 调用方的 axios 实例（必需） */
  axios: AxiosLike
  /** 默认 baseURL，默认 `/api` */
  baseURL?: string
  /** 默认超时（毫秒），默认 30000 */
  timeout?: number
  /** 默认请求头，默认 `{ 'Content-Type': 'application/json' }` */
  headers?: Record<string, string>
  /** 读取 token，默认读 localStorage 的 `tokenKey`；返回值空串/null 视为无 token */
  getToken?: () => string | null | undefined
  /** localStorage 里 token 的 key，默认 `'token'` */
  tokenKey?: string
  /** token 注入请求头的方式，默认 `Authorization: Bearer <token>` */
  applyToken?: (config: InternalHttpConfig, token: string) => void
  /** 额外的请求头注入（租户头等），在 token 之后调用 */
  extraHeaders?: (config: InternalHttpConfig) => void
  /** token 即将过期时的预刷新（需配合 shouldRefreshToken） */
  refreshToken?: (onRefreshed: (token: string) => Promise<any> | any) => Promise<any>
  /** 判断 token 是否即将过期（需配合 refreshToken） */
  shouldRefreshToken?: (token: string) => boolean
  /** 401 处理（清会话 + 跳登录），可异步 */
  onUnauthorized?: (ctx: HttpErrorContext) => void | Promise<void>
  /** 便于 401 分支直接清缓存等；在 onUnauthorized 之前调用 */
  beforeUnauthorized?: () => void
  /** 响应解包策略，默认 `'data'` */
  unwrap?: UnwrapStrategy
  /** 统一提示函数（业务错误/HTTP 错误），默认 `console 静默`（无 UI 依赖） */
  showError?: (msg: string) => void
  /** 5xx / 网络错误提示（默认走 showError） */
  showServerError?: (msg: string) => void
  /** 5xx / 网络错误提示节流窗口（毫秒），默认 5000；0 表示不节流 */
  serverErrorThrottle?: number
  /** 403 提示节流窗口（毫秒），默认 3000；0 表示不节流 */
  forbiddenThrottle?: number
  /** 失败上报回调（仅 HTTP < 500 时调用，避免后端重启灌满 Sentry） */
  reportHttpError?: (info: {
    url: string
    method?: string
    status: number
    message: string
    stack?: string
  }) => void
  /** 请求开始/结束钩子（NProgress、埋点等）；结束钩子第二个参数为 HTTP 状态码（网络错误时 undefined） */
  onRequestStart?: (config: InternalHttpConfig) => void
  onRequestEnd?: (config: InternalHttpConfig, status?: number) => void
  /** 调试日志开关（默认关闭） */
  debug?: boolean | (() => boolean)
  /** 默认重试配置 */
  retry?: CreateRequestRetryConfig
}

/** 回调/钩子的上下文 */
export interface HttpErrorContext {
  config?: InternalHttpConfig
  status?: number
  url?: string
  message?: string
  code?: number | string
}

/** 统一的请求对象（与 pc-admin 现有 `request` 形状一致） */
export interface RequestClient {
  /** 底层 axios 实例（需要直接用时取） */
  service: AxiosLike
  get<T = any, R = any>(url: string, paramsOrOptions?: any, options?: RequestOptions): Promise<R>
  getWithOptions<T = any, R = any>(url: string, options?: RequestOptions): Promise<R>
  post<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  put<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  delete<T = any, R = any>(url: string, options?: RequestOptions): Promise<R>
  patch<T = any, R = any>(url: string, data?: any, options?: RequestOptions): Promise<R>
  request<T = any>(config: HttpRequestConfig & RequestOptions): Promise<T>
}

// ── 默认配置 ────────────────────────────────────────────

export const defaultRetryConfig: Required<Omit<CreateRequestRetryConfig, 'retry'>> = {
  maxRetries: 2,
  retryDelay: 800,
  shouldRetry: (config) => (config.method || '').toUpperCase() === 'GET',
  retryCondition: (error: any) => {
    if (!error?.response) return true
    const status = error.response.status
    return status >= 500 && status < 600
  },
}

/** RequestOptions 的已知键：仅当第二参**全部键**都在此集合内时才判定为 options */
const REQUEST_OPTION_KEYS = new Set([
  'retry', 'maxRetries', 'retryDelay', 'shouldRetry', 'retryCondition',
  '_skipAuthRefresh', 'headers', 'timeout', 'responseType', 'params', 'data', 'raw',
])

/**
 * 判定一个对象是不是 RequestOptions。
 *
 * <p>原先只探测个别键是否存在，业务查询参数里只要出现同名键（如图省事传了 `{ headers: 1 }`）
 * 就会被误判成配置对象、参数整包丢失。改为「全键匹配」后，混合对象一定走 params 分支。</p>
 */
export function isRequestOptions(value: unknown): value is RequestOptions {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) return false
  const keys = Object.keys(value as Record<string, unknown>)
  return keys.length > 0 && keys.every((key) => REQUEST_OPTION_KEYS.has(key))
}

/** 从错误响应体里取后端业务文案（后端 4xx 响应体仍是 `{ code, message, data }`） */
export function extractServerMessage(data: any): string {
  if (!data) return ''
  if (typeof data === 'string') return data
  if (typeof data === 'object') {
    const m = data.message ?? data.msg
    return typeof m === 'string' ? m : ''
  }
  return ''
}

/** 是否为「裸分页对象」（`{ records, total }`，非统一信封），这类响应整体透传 */
function isPageObject(value: any): boolean {
  return (
    !!value &&
    typeof value === 'object' &&
    !Array.isArray(value) &&
    'records' in value &&
    'total' in value
  )
}

/** 安全读取 localStorage（SSR / 隐私模式下可能不可用） */
function safeGetLocalStorage(): Storage | null {
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null
  } catch {
    return null
  }
}

// ── 工厂主体 ────────────────────────────────────────────

/**
 * 创建一个请求客户端。
 *
 * <p>返回的 `RequestClient` 形状与 pc-admin 现有 `request` 一致，业务侧
 * `request.get/post/put/delete/patch/request` 的调用方式与返回语义都不变。</p>
 */
export function createRequest(options: CreateRequestOptions): RequestClient {
  const {
    axios,
    baseURL = '/api',
    timeout = 30000,
    headers = { 'Content-Type': 'application/json' },
    tokenKey = 'token',
    unwrap = 'data',
    serverErrorThrottle = 5000,
    forbiddenThrottle = 3000,
  } = options

  const isDebug = (): boolean => {
    if (typeof options.debug === 'function') return options.debug()
    return options.debug === true
  }

  const getToken = (): string => {
    if (options.getToken) return (options.getToken() || '') as string
    return safeGetLocalStorage()?.getItem(tokenKey) || ''
  }

  const applyToken =
    options.applyToken ??
    ((config: InternalHttpConfig, token: string) => {
      config.headers = config.headers || {}
      config.headers.Authorization = `Bearer ${token}`
    })

  const showError = (msg: string) => {
    if (options.showError) options.showError(msg)
    else console.warn('[http]', msg)
  }

  // ── 提示节流 ──
  let lastServerErrorAt = 0
  const showServerUnavailableOnce = (msg = '服务暂时不可用，请稍后重试') => {
    const now = Date.now()
    if (serverErrorThrottle > 0 && now - lastServerErrorAt < serverErrorThrottle) return
    lastServerErrorAt = now
    if (options.showServerError) options.showServerError(msg)
    else showError(msg)
  }

  let lastForbiddenAt = 0
  const showForbiddenOnce = (msg: string) => {
    const now = Date.now()
    if (forbiddenThrottle > 0 && now - lastForbiddenAt < forbiddenThrottle) return
    lastForbiddenAt = now
    showError(msg)
  }

  const unauthorized = (ctx: HttpErrorContext) => {
    try {
      options.beforeUnauthorized?.()
    } catch (e) {
      console.error('[http] beforeUnauthorized 失败:', e)
    }
    return options.onUnauthorized?.(ctx)
  }

  const instance: AxiosLike =
    typeof axios.create === 'function'
      ? axios.create({ baseURL, timeout, headers })
      : axios

  instance.interceptors?.request?.use?.(
    (config: InternalHttpConfig) => {
      const token = getToken()
      const skipRefresh = !!config._skipAuthRefresh

      if (isDebug()) {
        const url = `${config.baseURL ?? baseURL}${config.url || ''}`
        console.warn(`[http] -> ${(config.method || 'GET').toUpperCase()} ${url}`, {
          hasToken: !!token,
          skipRefresh,
        })
      }

      // token 即将过期：先刷新再用新 token 继续，刷新逻辑由 app 注入
      if (
        token &&
        !skipRefresh &&
        options.refreshToken &&
        options.shouldRefreshToken?.(token)
      ) {
        return options.refreshToken((newToken: string) => {
          config.headers = config.headers || {}
          applyToken(config, newToken)
          return Promise.resolve(config)
        })
      }

      if (token) applyToken(config, token)

      // 额外请求头（租户头等）：拿不到就不发，交由后端用会话信息
      options.extraHeaders?.(config)

      // FormData 上传：必须移除全局默认的 application/json，
      // 交由 axios/浏览器写入 multipart/form-data 与 boundary
      if (
        typeof FormData !== 'undefined' &&
        config.data instanceof FormData &&
        config.headers
      ) {
        const h: any = config.headers
        if (typeof h.delete === 'function') h.delete('Content-Type')
        else delete h['Content-Type']
      }

      options.onRequestStart?.(config)
      return config
    },
    (error: any) => Promise.reject(error),
  )

  /** 按策略解包成功响应 */
  const unwrapSuccess = (response: HttpRawResponse): any => {
    const config = response.config as InternalHttpConfig
    // 原始模式 / blob 下载 / none 策略：不碰响应体
    if (config._raw || unwrap === 'none' || config.responseType === 'blob') {
      return unwrap === 'none' ? response : response.data
    }

    const resData = response.data
    if (unwrap === 'envelope') return resData

    // 'data' 策略（pc-admin 现状）
    // ① 原始数组、Page 对象（`{ records, total }`）整体透传
    if (Array.isArray(resData)) return resData
    if (isPageObject(resData)) return resData

    // ② 无 code 字段的裸响应（Controller 直接返回 VO/String/Page）视为成功
    const hasCode =
      resData !== null && typeof resData === 'object' && !Array.isArray(resData) && 'code' in resData
    const isOk = hasCode
      ? resData.code === 200 ||
        (resData.code as unknown) === '200' ||
        (resData.code as unknown) === 0 ||
        resData.success === true
      : true

    if (isOk) return resData?.data !== undefined ? resData.data : resData
    return undefined // 交给错误分支（业务码失败）
  }

  instance.interceptors?.response?.use?.(
    async (response: HttpRawResponse) => {
      const config = response.config as InternalHttpConfig
      const url = `${config.baseURL ?? baseURL}${config.url || ''}`

      if (isDebug()) {
        console.warn(
          `[http] <- ${(config.method || 'GET').toUpperCase()} ${url} -> ${response.status}`,
        )
      }
      options.onRequestEnd?.(config, response.status)

      // 业务错误：只有 'data' 策略会因业务 code 失败而拒绝
      if (unwrap === 'data' && !config._raw && config.responseType !== 'blob') {
        const resData = response.data
        const hasCode =
          resData !== null &&
          typeof resData === 'object' &&
          !Array.isArray(resData) &&
          'code' in resData
        const isOk = hasCode
          ? resData.code === 200 ||
            (resData.code as unknown) === '200' ||
            (resData.code as unknown) === 0 ||
            resData.success === true
          : true

        if (!isOk) {
          const msg: string = resData.message
          const code = resData.code

          // 401：登录接口直接报错；被踢下线直接跳登录；其余尝试刷新后重放
          if (code === 401) {
            if (config.url?.includes('/auth/login')) {
              showError(msg || '登录失败')
              return Promise.reject(new Error(msg || '登录失败'))
            }
            const isKicked = !!msg && (msg.includes('踢下线') || msg.includes('已过期'))
            if (!config._skipAuthRefresh && !isKicked && options.refreshToken) {
              return options.refreshToken((newToken: string) => {
                config.headers = config.headers || {}
                applyToken(config, newToken)
                config._skipAuthRefresh = true
                return instance(config)
              })
            }
            showError(msg || (isKicked ? '账号已在其他设备登录' : '登录已过期'))
            await unauthorized({ config, status: 401, url, message: msg, code })
            return Promise.reject(new Error(msg || '登录已过期'))
          }

          // 403：权限不足，不自动登出
          if (code === 403) {
            showError(msg || '没有操作权限')
            return Promise.reject(new Error(msg || '权限不足'))
          }

          if (isDebug()) console.warn('[http] 业务失败', url, code, msg, resData)
          showError(msg || '请求失败')
          return Promise.reject(new Error(msg))
        }
      }

      return unwrapSuccess(response)
    },
    async (error: any) => {
      const config = error.config as InternalHttpConfig | undefined
      const url = `${config?.baseURL ?? baseURL}${config?.url || ''}`
      const httpStatus: number | undefined = error.response?.status

      // 重试（默认只重试 GET + 5xx/网络错误）。
      // 放在「结束钩子/上报」之前 —— 重试尝试不应各自 done()/上报一次，
      // 否则一次后端重启会触发 N 倍的上报与进度条抖动。
      if (config && !config._skipAuthRefresh && !config._skipRetry) {
        const userCfg = config.retryConfig || {}
        const maxRetries =
          userCfg.retry ?? userCfg.maxRetries ?? options.retry?.maxRetries ?? defaultRetryConfig.maxRetries
        const retryDelay =
          userCfg.retryDelay ?? options.retry?.retryDelay ?? defaultRetryConfig.retryDelay
        const shouldRetry =
          userCfg.shouldRetry ?? options.retry?.shouldRetry ?? defaultRetryConfig.shouldRetry
        const retryCondition =
          userCfg.retryCondition ?? options.retry?.retryCondition ?? defaultRetryConfig.retryCondition

        const retryCount = config._retryCount || 0
        if (shouldRetry(config) && retryCondition(error) && retryCount < maxRetries) {
          config._retryCount = retryCount + 1
          const delay = retryDelay * Math.pow(2, retryCount) + Math.random() * 1000
          if (isDebug()) {
            console.warn(
              `[http] 重试 ${config._retryCount}/${maxRetries}: ${config.method} ${config.url} — ${Math.round(delay)}ms`,
            )
          }
          await new Promise((resolve) => setTimeout(resolve, delay))
          return instance(config)
        }
      }

      options.onRequestEnd?.(config || {}, httpStatus)

      // 5xx / 网络失败不上报：后端重启时上报请求本身也打向同一下线的后端
      if (httpStatus && httpStatus < 500) {
        options.reportHttpError?.({
          url,
          method: config?.method,
          status: httpStatus,
          message: error.message || 'API请求失败',
          stack: error.stack,
        })
      }

      if (error.response) {
        const status: number = error.response.status
        // 口径：服务端有 message 就用它，没有才回落通用文案
        const serverMsg = extractServerMessage(error.response.data)
        if (status >= 500) {
          console.error('[http] 服务端错误', status, url, serverMsg)
          showServerUnavailableOnce()
        } else {
          switch (status) {
            case 401:
              if (!config?._skipAuthRefresh && options.refreshToken) {
                try {
                  return await options.refreshToken((newToken: string) => {
                    config!.headers = config!.headers || {}
                    applyToken(config!, newToken)
                    config!._skipAuthRefresh = true
                    return instance(config!)
                  })
                } catch {
                  await unauthorized({ config, status, url, message: serverMsg })
                  return Promise.reject(error)
                }
              }
              await unauthorized({ config, status, url, message: serverMsg })
              break
            case 403:
              showForbiddenOnce(serverMsg || '拒绝访问')
              break
            case 404:
              showError(serverMsg || '请求资源不存在')
              break
            default:
              showError(serverMsg || `请求错误 (${status})`)
          }
        }
      } else if (error.code === 'ECONNABORTED') {
        showServerUnavailableOnce()
      } else {
        showServerUnavailableOnce()
      }

      return Promise.reject(error)
    },
  )

  // ── 选项 → axios 配置 ──

  function buildConfig(opts?: RequestOptions): InternalHttpConfig {
    const config: InternalHttpConfig = {}
    if (!opts) return config

    if (
      opts.retry !== undefined ||
      opts.maxRetries !== undefined ||
      opts.retryDelay !== undefined ||
      opts.shouldRetry !== undefined ||
      opts.retryCondition !== undefined
    ) {
      config.retryConfig = {
        retry: opts.retry,
        maxRetries: opts.maxRetries,
        retryDelay: opts.retryDelay,
        shouldRetry: opts.shouldRetry,
        retryCondition: opts.retryCondition,
      }
    }

    if (opts.headers) config.headers = { ...opts.headers }
    if (opts.timeout !== undefined) config.timeout = opts.timeout
    if (opts.responseType) config.responseType = opts.responseType
    if (opts.params) config.params = opts.params
    if (opts.data !== undefined) config.data = opts.data
    if (opts._skipAuthRefresh) config._skipAuthRefresh = true
    if (opts.raw) {
      // raw 模式用调用方给的完整路径，不再拼实例的 baseURL
      config.baseURL = ''
      config._raw = true
    }
    return config
  }

  const client: RequestClient = {
    service: instance,

    /**
     * GET 请求。三种写法都兼容：
     *   get(url, params)               — 仅查询参数
     *   get(url, params, options)      — 查询参数 + 选项
     *   get(url, undefined, options)   — 仅选项
     *   get(url, options)              — 历史写法（第二参全键都属于 RequestOptions 时生效）
     */
    get<T = any, R = any>(url: string, paramsOrOptions?: any, opts?: RequestOptions): Promise<R> {
      let params: any
      let options2: RequestOptions | undefined

      if (paramsOrOptions !== undefined) {
        if (isRequestOptions(paramsOrOptions)) {
          options2 = paramsOrOptions
        } else {
          params = paramsOrOptions
          options2 = opts
        }
      } else {
        options2 = opts
      }

      const config = buildConfig(options2)
      // options.params 优先（与 pc-admin 旧行为一致）
      if (params !== undefined && !options2?.params) config.params = params
      if (options2?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.get!<any, R>(url, config)
    },

    getWithOptions<T = any, R = any>(url: string, opts?: RequestOptions): Promise<R> {
      const config = buildConfig(opts)
      if (opts?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.get!<any, R>(url, config)
    },

    post<T = any, R = any>(url: string, data?: any, opts?: RequestOptions): Promise<R> {
      const config = buildConfig(opts)
      if (opts?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.post!<any, R>(url, data, config)
    },

    put<T = any, R = any>(url: string, data?: any, opts?: RequestOptions): Promise<R> {
      const config = buildConfig(opts)
      if (opts?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.put!<any, R>(url, data, config)
    },

    delete<T = any, R = any>(url: string, opts?: RequestOptions): Promise<R> {
      const config = buildConfig(opts)
      if (opts?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.delete!<any, R>(url, config)
    },

    patch<T = any, R = any>(url: string, data?: any, opts?: RequestOptions): Promise<R> {
      const config = buildConfig(opts)
      if (opts?._skipAuthRefresh) config._skipAuthRefresh = true
      return instance.patch!<any, R>(url, data, config)
    },

    /** 通用请求方法（直接调用 axios） */
    request<T = any>(config: HttpRequestConfig & RequestOptions): Promise<T> {
      const finalConfig = buildConfig(config)
      if (config?._skipAuthRefresh) finalConfig._skipAuthRefresh = true
      // 保留调用方的 method/url 等原生字段
      const { retry, maxRetries, retryDelay, shouldRetry, retryCondition, _skipAuthRefresh, raw, ...rest } =
        config as any
      return instance.request<T>({ ...rest, ...finalConfig })
    },
  }

  return client
}

export default createRequest
