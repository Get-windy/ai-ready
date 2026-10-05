import request from '@/utils/request'

/**
 * 错误日志 / 结构化日志接口封装
 *
 * 后端（core-base，本文件只做前端封装，不改后端）：
 *   · ErrorReportController  → 前缀 /api/error-report
 *         POST /           前端全局错误上报入口（匿名，前端 api 不调用，由 @ai-ready/utils 上报器直发）
 *         GET  /recent     最近 N 条（内存环形缓冲，**不支持筛选、不分页**；未选完整日期时的兜底）
 *         GET  /query      按日期范围查询（startDate/endDate **必填**；level/source/keyword 可选；
 *                          返回 { records, total, page, pageSize }，**服务端分页**）
 *         GET  /statistics 统计（目录 / 今日条数 / 文件清单 + level 分布 / 按天趋势 / 同错聚合 Top N）
 *     权限码：log:error-report:list（recent、query）、log:error-report:stats（statistics）
 *   · StructuredLogController → 前缀 /api/system/log/structured
 *         GET  /query      分页查询 <日志根>/structured/app*.jsonl（records/total/page/pageSize/logDirectory）
 *         GET  /stats      目录与文件统计（exists/directory/files/totalSizeBytes）
 *         GET  /recent     最近 N 条（只读 app.jsonl）
 *     权限码：log:structured:list（query、recent）、log:structured:stats（stats）
 *
 * ⚠️ 路径一律写相对路径（axios baseURL 已是 `/api`），写 `/api/...` 会双前缀 404。
 * ⚠️ 响应已被 request.ts 响应拦截器**拆包**：Result 包装型返回 data 本体；
 *    /structured/query 返回体含 records+total，拦截器按 Page 对象原样透传。
 *    页面侧直接读返回值本身，**不要**再取 `.data`。
 * ⚠️ /recent 仍不支持关键字 / 级别筛选，也未分页 —— 仅当未选完整日期时作为兜底；
 *    该路径下筛选与分页在前端本地完成（见页面实现的标注）。
 */

// ── 错误日志条目（对应后端 ErrorLogEntry） ──────────────────────

/** 级别：后端 ErrorLogEntry.level，实际写入值为 ERROR / WARN / FATAL */
export type ErrorLogLevel = 'ERROR' | 'WARN' | 'FATAL'

/** 来源：backend=后端自身异常（errors/），frontend=外部上报（reports/），scheduler=定时任务 */
export type ErrorLogSource = 'backend' | 'frontend' | 'scheduler'

export interface ErrorLogEntry {
  /** 后端生成的 16 位 ID（非雪花，按字符串处理） */
  id: string
  /** 时间戳：后端 Date 序列化为 ISO-8601 字符串 */
  timestamp?: string | number | null
  /** ERROR / WARN / FATAL */
  level?: string | null
  /** backend / frontend / scheduler */
  source?: string | null
  /** 错误类型（异常类名 / 前端错误分类） */
  type?: string | null
  /** 错误消息 */
  message?: string | null
  /** 堆栈跟踪（前端上报为 stack 原文，后端异常为格式化堆栈） */
  stackTrace?: string | null
  /** 请求 URL */
  url?: string | null
  /** User-Agent（前端上报；后端异常通常为空） */
  userAgent?: string | null
  /** 用户 ID（**外部上报强制置空**，不落盘） */
  userId?: number | string | null
  /** 租户 ID（外部上报强制置空） */
  tenantId?: number | string | null
  /** 请求 IP（外部上报强制置空） */
  ip?: string | null
  /** 附加上下文（外部上报已由服务端剥离身份/凭据字段） */
  context?: Record<string, unknown> | null
}

/** /error-report/query 入参：startDate / endDate 为**后端必填**，其余可选 */
export interface ErrorLogQuery {
  /** 开始日期 yyyy-MM-dd（必填） */
  startDate: string
  /** 结束日期 yyyy-MM-dd（必填） */
  endDate: string
  /** 级别过滤 */
  level?: string
  /** 来源过滤 */
  source?: string
  /** 关键字：服务端匹配 message / type / stackTrace（大小写不敏感） */
  keyword?: string
  /** 页码，从 1 开始 */
  page?: number
  /** 每页大小（后端上限 1000） */
  pageSize?: number
  /**
   * @deprecated 旧版「条数上限」参数，仅为向后兼容保留；
   * 仅在未传 pageSize 时作为每页大小（不传 pageSize 时后端默认 200）
   */
  limit?: number
}

/** /error-report/query 返回（对应后端 ErrorLogQueryResult）：服务端分页 */
export interface ErrorLogQueryResult {
  /** 当前页条目 */
  records: ErrorLogEntry[]
  /** 命中总条数 */
  total: number
  /** 当前页码（从 1 开始） */
  page: number
  /** 每页大小 */
  pageSize: number
  /** 后端扫描触顶时 true：此时 total 是已扫描条数（下限），须如实提示 */
  truncated?: boolean
}

/** 同错聚合条目（/statistics 的 topErrors）：同一指纹只出一条代表 */
export interface ErrorAggregateItem {
  /** 稳定指纹：sha256(type + 归一化 message + 栈首帧) 前 16 位 */
  fingerprint?: string
  /** 错误类型（异常类名 / 前端错误分类） */
  type?: string | null
  /** 代表条目的原始消息（后端已截断到 300 字符） */
  message?: string | null
  /** 级别 */
  level?: string | null
  /** 来源 */
  source?: string | null
  /** 同一指纹出现次数 */
  count?: number
  /** 首次出现时间（ISO-8601） */
  firstTime?: string | null
  /** 最近出现时间（ISO-8601） */
  lastTime?: string | null
  /** 代表条目 id，可对照列表 */
  sampleId?: string | null
}

/** 按天趋势点（/statistics 的 trend，含无数据日期，total=0） */
export interface ErrorTrendPoint {
  /** 日期 yyyy-MM-dd */
  date: string
  /** 当天总条数 */
  total: number
  /** 当天各 level 条数（level → 条数） */
  levels?: Record<string, number>
}

/** /error-report/statistics 返回（对应 ErrorLogService.getStatistics） */
export interface ErrorStatistics {
  /** 错误日志服务是否启用（app.error-log.enabled） */
  enabled?: boolean
  /** 后端自身异常目录绝对路径 */
  logDirectory?: string | null
  /** 外部上报目录绝对路径 */
  reportsDirectory?: string | null
  /** 内存环形缓冲当前条数（上限 200） */
  inMemoryCount?: number
  /** 落盘写入失败累计次数 */
  writeErrorCount?: number
  /** 今日后端异常文件大小（字节）；读取失败时为 -1 */
  todayFileSize?: number
  /** 今日后端异常条数 */
  todayEntryCount?: number
  /** 今日前端上报文件大小（字节）；读取失败时为 -1 */
  reportsTodayFileSize?: number
  /** 今日前端上报条数 */
  reportsTodayEntryCount?: number
  /** 后端异常目录下最近 30 个 jsonl 文件名 */
  logFiles?: string[]
  /** 上报目录下最近 30 个 jsonl 文件名 */
  reportFiles?: string[]
  /** 趋势窗口天数（含今天） */
  trendDays?: number
  /** 窗口内 level 分布（level → 条数） */
  levelDistribution?: Record<string, number>
  /** 近 N 天按天趋势（含无数据日期） */
  trend?: ErrorTrendPoint[]
  /** 同错聚合 Top N（同指纹只列一条代表 + 次数 + 首末时间） */
  topErrors?: ErrorAggregateItem[]
  /** 本次聚合口径元信息（窗口天数 / 扫描条数 / 是否触顶 / 指纹规则） */
  aggregation?: {
    days?: number
    scannedEntries?: number
    truncated?: boolean
    fingerprintRule?: string
  }
}

// ── 结构化日志（对应 StructuredLogController DTO） ────────────────

/** 结构化日志条目字段不固定（JSONL 整行反序列化为 Map），仅约定常用键 */
export interface StructuredLogEntry {
  /** 写入时间（ISO-8601 字符串） */
  timestamp?: string
  /** 级别：ERROR / WARN / INFO ... */
  level?: string
  /** logger 名称 */
  logger?: string
  /** 日志消息 */
  message?: string
  /** 线程名 */
  thread?: string
  /** 异常对象（可选）：{ type, message, stackTrace } */
  error?: Record<string, unknown>
  [key: string]: unknown
}

/** /structured/query 入参（后端全部可选，page 从 1 开始） */
export interface StructuredLogQuery {
  /** 开始日期 yyyy-MM-dd */
  startDate?: string
  /** 结束日期 yyyy-MM-dd */
  endDate?: string
  /** 级别过滤 */
  level?: string
  /** logger 名称模糊匹配 */
  logger?: string
  /** 消息 / 异常信息关键词 */
  keyword?: string
  /** 页码，从 1 开始 */
  page?: number
  /** 每页大小 */
  pageSize?: number
}

/** /structured/query 返回（对应 StructuredLogQueryResult） */
export interface StructuredLogQueryResult {
  records: StructuredLogEntry[]
  total: number
  page: number
  pageSize: number
  /** 后端实际读取的目录（用于解释「为什么为空」） */
  logDirectory?: string
}

export interface StructuredLogFileInfo {
  name: string
  sizeBytes?: number
  lineCount?: number
  error?: string
}

/** /structured/stats 返回（后端裸 Map，字段见 StructuredLogController.getStructuredLogStats） */
export interface StructuredLogStats {
  /** 结构化日志目录绝对/相对路径 */
  directory?: string
  /** 目录是否存在：false 时 records 必然为空，页面须显示「目录不存在」而非白屏 */
  exists?: boolean
  /** app.* 文件清单（含大小 / 行数） */
  files?: StructuredLogFileInfo[]
  /** 目录总大小（字节） */
  totalSizeBytes?: number
  /** 扫描目录失败时的错误信息 */
  error?: string
}

// ── API ──────────────────────────────────────────────────────────

/**
 * 错误日志（前后端异常台账）。
 * 返回值刻意声明为具体类型而非 any：拦截器已拆包，直接就是 Result.data 本体。
 */
export const errorReportApi = {
  /** 最近 N 条（内存缓冲，覆盖 errors + reports 两目录；无筛选、无分页，未选完整日期时的兜底） */
  getRecent(limit = 50): Promise<ErrorLogEntry[]> {
    return request.get('/error-report/recent', { limit })
  },

  /**
   * 按日期范围查询（startDate/endDate 必填；level/source/keyword 可选；**服务端分页**）。
   * 返回 { records, total, page, pageSize }；拦截器已拆 Result 包装，直接读返回值本身。
   */
  query(params: ErrorLogQuery): Promise<ErrorLogQueryResult> {
    return request.get('/error-report/query', params)
  },

  /**
   * 统计信息（今日条数 / 文件大小 / 文件清单 / 服务是否启用
   * + level 分布 / 近 N 天趋势 / 同错聚合 Top N）。
   */
  getStatistics(trendDays = 7, topN = 10): Promise<ErrorStatistics> {
    return request.get('/error-report/statistics', { trendDays, topN })
  }
}

/** 结构化日志（<日志根>/structured/app*.jsonl 文件查询） */
export const structuredLogApi = {
  /** 分页查询（服务端分页 + 日期/级别/logger/关键词过滤） */
  query(params: StructuredLogQuery): Promise<StructuredLogQueryResult> {
    return request.get('/system/log/structured/query', params)
  },

  /** 目录与文件统计（exists=false 表示目录不存在 → 页面须明确提示） */
  getStats(): Promise<StructuredLogStats> {
    return request.get('/system/log/structured/stats')
  },

  /** 最近 N 条（仅读 app.jsonl；level 默认 ERROR，传 WARN 时含 WARN+ERROR） */
  getRecent(limit = 50, level = 'ERROR'): Promise<StructuredLogEntry[]> {
    return request.get('/system/log/structured/recent', { limit, level })
  }
}

export default { errorReportApi, structuredLogApi }
