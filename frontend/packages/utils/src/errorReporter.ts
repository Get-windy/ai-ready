/**
 * 前端错误上报器（匿名版）— 5 个 app 共用
 *
 * 设计口径（2026-10-05）：
 * 1. **匿名上报**：不读取/不携带任何用户身份（token、userId、tenantId、username 等），
 *    请求不设 Authorization、不带 Cookie（fetch credentials: 'omit'）；
 *    载荷仅包含定位缺陷所需的技术信息（类型、消息、堆栈、页面路径、UA、视口）。
 * 2. **本地兜底**：网络失败不丢数据 —— 保留队列、下次 flush 重试；队列设上限防内存无限增长。
 * 3. 保留既有机制：批量队列 + 定时 flush + 页面卸载 sendBeacon。
 *
 * 注意：服务端（ErrorReportController → ErrorLogService.logFrontendError）会对载荷做
 * **二次匿名剥离**；此处客户端脱敏是纵深防御，不是唯一防线。
 */

import type { App } from 'vue'

/** 错误类型 */
export type ErrorType = 'component' | 'global' | 'promise' | 'resource' | 'ajax' | 'manual'

/** 错误上报载荷（客户端内部结构，字段白名单固定，不接受调用方注入身份字段） */
export interface ErrorReport {
  type: ErrorType
  /** 错误对象或错误消息（入队时会归一化为字符串消息） */
  error: Error | string
  componentInfo?: string
  componentInstance?: string
  timestamp?: string
  url?: string
  userAgent?: string
  stack?: string
  extra?: Record<string, unknown>
}

/** 上报配置 */
export interface ErrorReporterConfig {
  enabled: boolean
  endpoint: string
  batchSize: number
  flushInterval: number
  /** 队列上限：超过时丢弃最旧记录，防止长时间离线导致内存膨胀 */
  maxQueueSize: number
  /** 可选捕获钩子（如 pc-admin 转发到 Sentry）；不传则只走本地队列上报 */
  onCapture?: (report: ErrorReport) => void
}

const defaultConfig: ErrorReporterConfig = {
  enabled: true,
  endpoint: '/api/error-report',
  batchSize: 10,
  flushInterval: 5000,
  maxQueueSize: 100
}

/** 当前运行时配置（由 initErrorReporter 写入，供入队/flush 使用） */
let activeConfig: ErrorReporterConfig = { ...defaultConfig }

/** 待上报队列 */
let errorQueue: ErrorReport[] = []
let flushTimer: ReturnType<typeof setInterval> | null = null

/** 需要从载荷中剔除的身份/凭据字段名（大小写不敏感，去掉下划线与连字符后比对） */
const IDENTITY_KEY_PATTERN =
  /^(userid|tenantid|username|user|token|accesstoken|refreshtoken|authtoken|authorization|cookie|sessionid|password|passwd|phone|mobile|email|idcard|openid|unionid)$/

/** 需要从 URL 查询串中剔除的参数名 */
const SENSITIVE_QUERY_PATTERN =
  /^(token|access_token|refresh_token|api_key|apikey|auth|authorization|ticket|session|sid)$/i

/** 用户数据类资源路径（业务附件 / 商品图 / 签名照，均由后端按业务数据下发） */
const USER_DATA_ASSET_PATH = /\/(api\/file\/view|api\/erp\/md\/image\/view)\//

/**
 * 初始化错误上报器
 */
export function initErrorReporter(app: App, config?: Partial<ErrorReporterConfig>): void {
  const finalConfig = { ...defaultConfig, ...config }
  activeConfig = { ...finalConfig }

  if (!finalConfig.enabled) {
    console.warn('[ErrorReporter] Disabled')
    return
  }

  // 1) Vue 全局错误
  app.config.errorHandler = (err: unknown, instance: unknown, info: string) => {
    const error = err instanceof Error ? err : new Error(String(err))
    console.error('[Global Error]', error, info)
    reportError({
      type: 'global',
      error,
      componentInfo: info,
      componentInstance: getComponentName(instance),
      url: window.location.href
    })
  }

  // 2) 未处理的 Promise 拒绝
  window.addEventListener('unhandledrejection', (event) => {
    console.error('[Unhandled Promise]', event.reason)
    const errorObj = event.reason instanceof Error ? event.reason : new Error(String(event.reason))
    reportError({
      type: 'promise',
      error: errorObj,
      url: window.location.href,
      stack: event.reason instanceof Error ? event.reason.stack : undefined
    })
  })

  // 3) 资源加载错误（捕获阶段，能拿到非冒泡的资源 error）
  window.addEventListener(
    'error',
    (event) => {
      if (event.target === window || !event.target) return

      const target = event.target as HTMLElement
      const failedUrl =
        (target as HTMLImageElement).src || (target as HTMLLinkElement).href || ''

      console.error('[Resource Error]', failedUrl)

      // 用户数据类资源（业务附件 / 商品图 / 签名照）加载失败属**数据状态**（文件被删、
      // 历史脏数据、路径不合规），不是应用缺陷：只留控制台日志，不上报，避免刷屏。
      // 脚本、样式、字体等代码资源失败仍照常上报。
      if (isUserDataAsset(target.tagName, failedUrl)) return

      reportError({
        type: 'resource',
        error: `Resource load failed: ${failedUrl}`,
        url: window.location.href,
        extra: {
          tagName: target.tagName,
          src: (target as HTMLImageElement).src,
          href: (target as HTMLLinkElement).href
        }
      })
    },
    true
  )

  startFlushTimer(finalConfig)
  console.warn('[ErrorReporter] Initialized (anonymous)')
}

/**
 * 入队单个错误；达到批量阈值时立即 flush
 */
export function reportError(report: ErrorReport): void {
  // 可选钩子（如 Sentry），失败不影响本地队列
  if (activeConfig.onCapture) {
    try {
      activeConfig.onCapture(report)
    } catch {
      /* 钩子自身异常静默 */
    }
  }

  errorQueue.push(normalizeReport(report))

  // 队列上限：丢最旧，保最新
  if (errorQueue.length > activeConfig.maxQueueSize) {
    errorQueue.splice(0, errorQueue.length - activeConfig.maxQueueSize)
  }

  if (errorQueue.length >= activeConfig.batchSize) {
    void flushErrors()
  }
}

/**
 * 批量上报；失败时保留队列，等待下次 flush 重试
 */
async function flushErrors(): Promise<void> {
  if (errorQueue.length === 0) return

  const errors = [...errorQueue]
  // 先清空，成功即完成；失败再放回队首，避免重复上报同一批
  errorQueue = []

  try {
    const res = await fetch(activeConfig.endpoint, {
      method: 'POST',
      // 匿名上报：不设 Authorization、不带 Cookie
      credentials: 'omit',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(buildPayload(errors))
    })

    if (!res.ok) {
      // 4xx（含 401/403）视为不可重试的服务端拒绝，丢弃本批；5xx 放回重试
      if (res.status >= 400 && res.status < 500) {
        console.debug(`[ErrorReporter] Dropped ${errors.length} errors (HTTP ${res.status})`)
        return
      }
      requeue(errors)
      console.warn(`[ErrorReporter] 上报失败 HTTP ${res.status}，已保留 ${errors.length} 条待重试`)
      return
    }

    console.debug(`[ErrorReporter] Reported ${errors.length} errors`)
  } catch (err: unknown) {
    requeue(errors)
    const msg = err instanceof Error ? err.message : String(err)
    console.warn(`[ErrorReporter] 上报失败（${msg}），已保留 ${errors.length} 条待重试`)
  }
}

/** 失败回队：放回队首，并遵守上限（丢最旧） */
function requeue(errors: ErrorReport[]): void {
  errorQueue = [...errors, ...errorQueue]
  if (errorQueue.length > activeConfig.maxQueueSize) {
    errorQueue.splice(0, errorQueue.length - activeConfig.maxQueueSize)
  }
}

/** 组装上报载荷（字段固定白名单 + 二次脱敏） */
function buildPayload(errors: ErrorReport[]) {
  const pageUrl = sanitizeUrl(window.location.href)
  return {
    errors: errors.map((e) => ({
      type: e.type,
      error: errorMessage(e.error),
      componentInfo: e.componentInfo,
      componentInstance: e.componentInstance,
      stack: e.stack,
      url: sanitizeUrl(e.url || pageUrl),
      userAgent: e.userAgent || navigator.userAgent,
      timestamp: e.timestamp || new Date().toISOString(),
      extra: sanitizeExtra(e.extra)
    })),
    reportedAt: new Date().toISOString(),
    environment: {
      url: pageUrl,
      userAgent: navigator.userAgent,
      viewport: { width: window.innerWidth, height: window.innerHeight },
      timezone: Intl.DateTimeFormat().resolvedOptions().timeZone
    }
  }
}

/** 归一化入队：Error → 消息字符串，避免 JSON.stringify(Error) 变空对象 */
function normalizeReport(report: ErrorReport): ErrorReport {
  return {
    type: report.type,
    error: report.error instanceof Error ? errorMessage(report.error) : String(report.error),
    componentInfo: report.componentInfo,
    componentInstance: report.componentInstance,
    url: report.url || window.location.href,
    userAgent: report.userAgent || navigator.userAgent,
    stack: report.stack || (report.error instanceof Error ? report.error.stack : undefined),
    timestamp: report.timestamp || new Date().toISOString(),
    extra: sanitizeExtra(report.extra)
  }
}

function errorMessage(error: Error | string): string {
  if (typeof error === 'string') return error
  return error?.message || String(error)
}

/**
 * URL 脱敏：剔除查询串里的令牌类参数、去掉 hash（hash 可能带路由参数）
 * 兼容绝对 URL 与相对路径。
 */
function sanitizeUrl(raw: string): string {
  if (!raw) return ''
  try {
    const isAbsolute = /^[a-z][a-z0-9+.-]*:\/\//i.test(raw)
    const parsed = new URL(raw, window.location.origin)
    for (const key of [...parsed.searchParams.keys()]) {
      if (SENSITIVE_QUERY_PATTERN.test(key)) parsed.searchParams.delete(key)
    }
    parsed.hash = ''
    // 相对路径还原为相对形式，保持日志可读
    return isAbsolute ? parsed.toString() : parsed.pathname + (parsed.search || '')
  } catch {
    return raw
  }
}

/** 递归剔除身份/凭据字段 */
function sanitizeExtra(extra?: Record<string, unknown>): Record<string, unknown> | undefined {
  if (!extra || typeof extra !== 'object') return extra
  const out: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(extra)) {
    if (isIdentityKey(key)) continue
    out[key] = sanitizeValue(value)
  }
  return out
}

function sanitizeValue(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sanitizeValue)
  if (value && typeof value === 'object') return sanitizeExtra(value as Record<string, unknown>)
  return value
}

function isIdentityKey(key: string): boolean {
  return IDENTITY_KEY_PATTERN.test(key.toLowerCase().replace(/[_-]/g, ''))
}

/** 用户数据类媒体资源（附件 / 商品图 / 签名照 / 音视频） */
function isUserDataAsset(tagName: string, url: string): boolean {
  const tag = String(tagName || '').toUpperCase()
  if (tag !== 'IMG' && tag !== 'VIDEO' && tag !== 'AUDIO') return false
  if (!url) return false
  try {
    return USER_DATA_ASSET_PATH.test(new URL(url, window.location.origin).pathname)
  } catch {
    return false
  }
}

/** 组件名 */
function getComponentName(instance: unknown): string {
  if (!instance) return 'Unknown'
  const vueInstance = instance as {
    $options?: { name?: string }
    constructor?: { name?: string }
  }
  return vueInstance.$options?.name || vueInstance.constructor?.name || 'Unknown'
}

/**
 * 页面卸载前同步上报（sendBeacon）
 * 用 Blob 指定 application/json，否则 Spring @RequestBody 可能因 text/plain 拒绝。
 */
export function flushErrorsSync(): void {
  if (errorQueue.length === 0) return
  if (typeof navigator === 'undefined' || !navigator.sendBeacon) return

  const errors = [...errorQueue]
  const blob = new Blob([JSON.stringify(buildPayload(errors))], { type: 'application/json' })
  const ok = navigator.sendBeacon(activeConfig.endpoint, blob)
  if (ok) errorQueue = []
}

function startFlushTimer(config: ErrorReporterConfig): void {
  if (flushTimer) clearInterval(flushTimer)
  flushTimer = setInterval(() => {
    void flushErrors()
  }, config.flushInterval)
}

/** 销毁（清理定时器与队列） */
export function destroyErrorReporter(): void {
  if (flushTimer) {
    clearInterval(flushTimer)
    flushTimer = null
  }
  errorQueue = []
}

/** 错误分类（供 UI 展示文案） */
export function categorizeError(error: Error): string {
  const message = (error?.message || '').toLowerCase()
  if (message.includes('network') || message.includes('fetch')) return 'network'
  if (message.includes('timeout')) return 'timeout'
  if (message.includes('auth') || message.includes('unauthorized')) return 'auth'
  if (message.includes('type') || message.includes('undefined') || message.includes('null')) return 'type'
  if (message.includes('syntax') || message.includes('parse')) return 'syntax'
  return 'unknown'
}

/** 格式化错误信息 */
export function formatError(error: Error | unknown): string {
  if (error instanceof Error) return `[${error.name}] ${error.message}`
  if (typeof error === 'string') return error
  return JSON.stringify(error)
}

/** 错误堆栈摘要 */
export function getStackTraceSnippet(error: Error, maxLines = 10): string {
  if (!error.stack) return ''
  return error.stack.split('\n').slice(0, maxLines).join('\n')
}

// 页面卸载时上报剩余错误（浏览器环境才注册）
if (typeof window !== 'undefined') {
  window.addEventListener('beforeunload', () => flushErrorsSync())
}

export default {
  initErrorReporter,
  destroyErrorReporter,
  reportError,
  flushErrorsSync,
  formatError,
  getStackTraceSnippet,
  categorizeError
}
