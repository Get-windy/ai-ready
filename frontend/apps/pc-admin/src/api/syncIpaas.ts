/**
 * 外链同步 —— iPaaS 控制台接口
 *
 * 与老同步链路的区别：iPaaS 把「连接器 / 任务 / 错误 / 调度 / 指标」拆成独立的可观测面，
 * 前端只做展示与少量操作（触发任务、重试/忽略错误），不参与任何数据搬运。
 *
 * 约定：本模块只封装路径与类型，不做业务判断；状态文案与颜色、时间格式化放在组件层。
 * 注意 `request` 的 baseURL 已是 `/api`，故这里不要再写 `/api` 前缀。
 */
import request from '@/utils/request'

/** iPaaS 接口根路径 */
const BASE = '/v1/sync-ipaas'

/**
 * 过滤掉空查询参数。
 *
 * 后端按 `status=` 这类空串参数会走到「等值匹配空」，把结果筛成 0 条，
 * 所以「没选」的筛选项必须**不发**，而不是发空串。
 */
function compact<T extends object>(params?: T): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  if (!params) return out
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    out[k] = v
  }
  return out
}

// ────────────────────────── 类型 ──────────────────────────

/** 任务状态（引擎侧枚举的宽松写法：后端可能新增终态，故保留 string 兜底） */
export type IpaasJobStatus = 'pending' | 'running' | 'success' | 'partial' | 'failed' | 'skipped' | string

/** 错误队列条目状态 */
export type IpaasErrorStatus = 'pending' | 'retrying' | 'dead' | 'resolved' | 'ignored' | string

/** 连接器 */
export interface IpaasConnector {
  id: number | string
  connectorCode: string
  connectorName: string
  /** SOURCE = 来源，TARGET = 目标 */
  connectorType: string
  /** 适配器实现，如 ql361 / http / db */
  adapter: string
  version?: string
  /** 能力标签，后端可能是数组或 JSON 字符串 */
  capabilities?: string[] | string | null
  /** 连接器 schema，后端可能是对象或 JSON 字符串 */
  schemaJson?: Record<string, unknown> | string | null
  /** 1 启用 / 0 停用，也可能直接是 ENABLED/DISABLED */
  status?: number | string
}

/** 任务（同步作业） */
export interface IpaasJob {
  id: number | string
  tenantId?: number
  configId?: number | string
  /** 引擎生成的作业号 */
  jobId?: string
  sourceType?: string
  syncType?: string
  triggerType?: string
  status?: IpaasJobStatus
  /** 单据类型，后端可能是数组或 JSON 字符串 */
  billTypes?: string[] | string | null
  totalSteps?: number
  finishedSteps?: number
  recordsTotal?: number
  recordsSynced?: number
  recordsCreated?: number
  recordsUpdated?: number
  recordsSkipped?: number
  recordsFailed?: number
  startedAt?: string
  finishedAt?: string
  durationMs?: number
  errorMessage?: string
}

/** 任务步骤（详情抽屉里展示） */
export interface IpaasJobStep {
  id?: number | string
  jobId?: string
  stepNo?: number
  stepName?: string
  billType?: string
  status?: string
  recordsTotal?: number
  recordsSynced?: number
  recordsFailed?: number
  startedAt?: string
  finishedAt?: string
  durationMs?: number
  errorMessage?: string
  /** 后端可能透传额外步骤字段（步长、批次号等），保留扩展位 */
  [key: string]: unknown
}

/** 任务详情 */
export interface IpaasJobDetail {
  job: IpaasJob | null
  steps: IpaasJobStep[]
}

/** 错误队列条目 */
export interface IpaasErrorItem {
  id: number | string
  tenantId?: number
  configId?: number | string
  jobId?: string
  billType?: string
  pageNo?: number
  billId?: string
  errorType?: string
  errorMessage?: string
  errorDetail?: string
  /** 原始报文，可能是对象或 JSON 字符串 */
  payload?: unknown
  attempts?: number
  status?: IpaasErrorStatus
  createdAt?: string
  lastAttemptAt?: string
  nextRetryAt?: string
  resolvedAt?: string
}

/** 调度（按同步配置一行） */
export interface IpaasSchedule {
  configId: number | string
  configName?: string
  sourceType?: string
  syncCron?: string
  /** 1 开 / 0 关，也可能是布尔 */
  autoSyncEnabled?: number | boolean | string
  status?: number | string
  lastRunAt?: string
  /**
   * 下次触发时间。后端可能给 ISO 串或 `yyyy-MM-dd HH:mm:ss`（无时区后缀 = UTC）。
   * 有值才显示；引擎没注册作业时通常为空。
   */
  nextRunAt?: string
  /**
   * Cron 非法时的原因。
   *
   * <p>⚠️ 非空表示**这条配置不会被调度器注册**（写错一个字段就永远不跑），
   * 界面上必须用错误色明确提示，而不是静默忽略。</p>
   */
  cronError?: string
}

/** 按天指标 */
export interface IpaasMetricPoint {
  date: string
  jobs: number
  success: number
  failed: number
  records: number
  errors: number
}

/** 控制台健康度 */
export interface IpaasHealth {
  running: boolean
  paused: boolean
  rps?: number
}

/** 分页结果（后端 Page 结构） */
export interface IpaasPage<T> {
  records: T[]
  total: number
  current: number
  size: number
  pages: number
}

/** 控制台总览 */
export interface IpaasDashboard {
  configCount: number
  runningJobs: number
  todayJobs: number
  todaySuccess: number
  todayFailed: number
  todayRecords: number
  errorOpen: number
  errorDead: number
  /** 成功率，后端可能是 0~1 的小数或 0~100 的百分数 */
  successRate: number
  recentJobs: IpaasJob[]
  recentErrors: IpaasErrorItem[]
}

/** 任务列表查询参数 */
export interface IpaasJobQuery {
  status?: string
  from?: string
  to?: string
  configId?: number | string
  pageNum?: number
  pageSize?: number
}

/** 错误列表查询参数 */
export interface IpaasErrorQuery {
  status?: string
  configId?: number | string
  billType?: string
  pageNum?: number
  pageSize?: number
}

/** 手动触发任务的入参 */
export interface IpaasTriggerPayload {
  configId: number | string
  /** full = 全量，incremental = 增量 */
  syncType: string
  billTypes?: string[]
  /** 是否强制重跑（跳过「上次已同步」判断） */
  force?: boolean
}

/** 手动触发任务的回执 */
export interface IpaasTriggerResult {
  jobId?: string
  status?: string
  message?: string
  success?: boolean
}

// ────────────────────────── 接口 ──────────────────────────

export const syncIpaasApi = {
  /** 控制台总览指标 */
  dashboard(): Promise<IpaasDashboard> {
    return request.get(`${BASE}/dashboard`)
  },

  /** 连接器清单 */
  connectors(): Promise<IpaasConnector[]> {
    return request.get(`${BASE}/connectors`)
  },

  /** 任务分页列表 */
  jobs(params?: IpaasJobQuery): Promise<IpaasPage<IpaasJob>> {
    return request.get(`${BASE}/jobs`, compact(params))
  },

  /** 任务详情（含步骤） */
  jobDetail(jobId: string): Promise<IpaasJobDetail> {
    return request.get(`${BASE}/jobs/${encodeURIComponent(jobId)}`)
  },

  /** 手动触发一次同步 */
  triggerJob(payload: IpaasTriggerPayload): Promise<IpaasTriggerResult> {
    return request.post(`${BASE}/jobs/trigger`, payload)
  },

  /** 错误队列分页列表 */
  errors(params?: IpaasErrorQuery): Promise<IpaasPage<IpaasErrorItem>> {
    return request.get(`${BASE}/errors`, compact(params))
  },

  /** 重试一条错误 */
  retryError(id: number | string): Promise<unknown> {
    return request.post(`${BASE}/errors/${id}/retry`)
  },

  /** 忽略一条错误（不再自动重试） */
  ignoreError(id: number | string): Promise<unknown> {
    return request.post(`${BASE}/errors/${id}/ignore`)
  },

  /** 调度列表 */
  schedules(): Promise<IpaasSchedule[]> {
    return request.get(`${BASE}/schedules`)
  },

  /** 按天指标（默认近 7 天） */
  metrics(days = 7): Promise<IpaasMetricPoint[]> {
    return request.get(`${BASE}/metrics`, { days })
  },

  /** 控制台健康度 */
  health(): Promise<IpaasHealth> {
    return request.get(`${BASE}/health`)
  },
}

// ────────────────────────── 工具 ──────────────────────────

/** 把后端可能返回的数组 / JSON 字符串 / 逗号分隔串统一成字符串数组 */
export function toStringArray(value: unknown): string[] {
  if (!value) return []
  if (Array.isArray(value)) return value.map(v => String(v)).filter(Boolean)
  if (typeof value === 'string') {
    const text = value.trim()
    if (!text) return []
    if (text.startsWith('[')) {
      try {
        const parsed = JSON.parse(text)
        if (Array.isArray(parsed)) return parsed.map(v => String(v)).filter(Boolean)
      } catch {
        return []
      }
    }
    return text.split(',').map(s => s.trim()).filter(Boolean)
  }
  return []
}

/** 把 payload / schemaJson 这类「对象或 JSON 字符串」格式化成可读文本 */
export function prettyJson(value: unknown): string {
  if (value === undefined || value === null || value === '') return ''
  if (typeof value === 'string') {
    try {
      return JSON.stringify(JSON.parse(value), null, 2)
    } catch {
      return value
    }
  }
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

/** 时间格式化：统一成 `YYYY-MM-DD HH:mm:ss`（后端可能给 ISO 串，也可能给已格式化串） */
export function formatTime(value?: string | number | null): string {
  if (value === undefined || value === null || value === '') return '-'
  if (typeof value === 'number') {
    const d = new Date(value)
    return Number.isNaN(d.getTime()) ? '-' : formatDate(d)
  }
  const text = String(value).trim()
  if (!text) return '-'
  // 已是 `YYYY-MM-DD HH:mm:ss` 或 `YYYY-MM-DD`：原样返回（避免时区二次换算）
  if (/^\d{4}-\d{2}-\d{2}( \d{2}:\d{2}(:\d{2})?)?$/.test(text)) return text
  const d = new Date(text)
  return Number.isNaN(d.getTime()) ? text : formatDate(d)
}

function formatDate(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    + ` ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

/**
 * 后端 LocalDateTime 的**本地时区**展示。
 *
 * <p>与 {@link formatTime} 的区别：后者对 `yyyy-MM-dd HH:mm:ss` 原样返回（业务台账用，避免二次换算），
 * 但调度时间（`nextRunAt` / `lastRunAt`）是「几点几分触发」的语义，服务器按 UTC 存、JSON 又不带
 * 时区后缀 —— 原样显示会让用户按本地时间去等一个早/晚 8 小时的时刻。这里对无 Z/偏移的串**按 UTC 解析**，
 * 再渲染成本地时间。</p>
 */
export function formatServerTimeLocal(value?: string | number | null): string {
  if (value === undefined || value === null || value === '') return '-'
  if (typeof value === 'number') {
    const d = new Date(value)
    return Number.isNaN(d.getTime()) ? '-' : formatDate(d)
  }
  let text = String(value).trim()
  if (!text) return '-'
  if (!/^\d+$/.test(text)) {
    text = text.replace(' ', 'T')
    if (!/[zZ]|[+-]\d{2}:?\d{2}$/.test(text)) text += 'Z'
    const t = Date.parse(text)
    if (!Number.isNaN(t)) return formatDate(new Date(t))
    return String(value)
  }
  return String(value)
}

/** 耗时格式化：毫秒 → `1.2s` / `3m12s` / `-` */
export function formatDuration(ms?: number | string | null): string {
  const n = Number(ms)
  if (!ms || !Number.isFinite(n) || n <= 0) return '-'
  if (n < 1000) return `${Math.round(n)}ms`
  const sec = n / 1000
  if (sec < 60) return `${sec.toFixed(1)}s`
  const min = Math.floor(sec / 60)
  const rest = Math.round(sec % 60)
  if (min < 60) return `${min}m${rest}s`
  const hour = Math.floor(min / 60)
  return `${hour}h${min % 60}m`
}

/** 数字格式化：千分位；空值显示 0 */
export function formatNumber(value?: number | string | null): string {
  const n = Number(value)
  if (!Number.isFinite(n)) return '0'
  return n.toLocaleString('zh-CN')
}

/**
 * 成功率归一化成 0~100 的百分数。
 *
 * 后端契约只说 `successRate`，没说是小数还是百分数；老接口两种写法都出现过。
 * 判据：0 < value <= 1 视为小数比例，其余视为已是百分数。
 */
export function toPercent(value?: number | string | null): number {
  const n = Number(value)
  if (!Number.isFinite(n) || n <= 0) return 0
  const pct = n <= 1 ? n * 100 : n
  return Math.min(100, Math.max(0, Math.round(pct * 10) / 10))
}

/** 任务状态中文名（表格 / 标签共用，避免两处文案不一致） */
export const JOB_STATUS_LABELS: Record<string, string> = {
  pending: '排队中',
  running: '运行中',
  success: '成功',
  partial: '部分成功',
  failed: '失败',
  skipped: '已跳过',
  cancelled: '已取消',
}

/** 任务状态对应的 antd tag 颜色 */
export const JOB_STATUS_COLORS: Record<string, string> = {
  pending: 'default',
  running: 'processing',
  success: 'green',
  partial: 'orange',
  failed: 'red',
  skipped: 'default',
  cancelled: 'default',
}

/** 错误队列状态中文名 */
export const ERROR_STATUS_LABELS: Record<string, string> = {
  pending: '待处理',
  retrying: '重试中',
  dead: '死信',
  resolved: '已恢复',
  ignored: '已忽略',
}

/** 错误队列状态颜色 */
export const ERROR_STATUS_COLORS: Record<string, string> = {
  pending: 'orange',
  retrying: 'blue',
  dead: 'red',
  resolved: 'green',
  ignored: 'default',
}

/** 按状态取标签文案（未知值原样显示，方便后端新增枚举时不被吞掉） */
export function jobStatusLabel(status?: string): string {
  if (!status) return '-'
  return JOB_STATUS_LABELS[status] || status
}

export function jobStatusColor(status?: string): string {
  if (!status) return 'default'
  return JOB_STATUS_COLORS[status] || 'default'
}

export function errorStatusLabel(status?: string): string {
  if (!status) return '-'
  return ERROR_STATUS_LABELS[status] || status
}

export function errorStatusColor(status?: string): string {
  if (!status) return 'default'
  return ERROR_STATUS_COLORS[status] || 'default'
}
