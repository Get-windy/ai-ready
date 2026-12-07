/**
 * 外链同步 —— 运维 / 诊断类接口
 *
 * 这一组接口覆盖「同步跑坏了怎么办」的场景：单条配置的暂停与取消、删除对账、
 * 本地回填、Schema 漂移、映射审计、引擎就绪度、配置变更审计。
 *
 * 约定：
 *  · `request` 的 baseURL 已是 `/api`，这里不要再写 `/api` 前缀；
 *  · `request` 已解包统一响应（拿到的是 data）；分页接口的 data 形如
 *    `{ records, total, current, size }`，本模块统一归一成 {@link SyncPage}，
 *    后端若直接返回数组（未分页）也会被包成单页，调用方不必分支处理；
 *  · 本模块只封装路径与类型，不做业务判断；文案与颜色放在组件层。
 *
 * ⚠️ 这些端点由同步引擎 / Java 管理端并行补齐，**最终以 Java 实现为准**；
 *    字段读取处一律给了兜底（同义字段兼容），后端字段一改不至于整块空白。
 */
import request from '@/utils/request'

/** 运维接口根路径（与同步配置同源） */
const BASE = '/v1/sync-config'
/** 映射 v2 接口根路径 */
const MAPPING_BASE = '/v1/sync-mapping'

// ────────────────────────── 通用类型 ──────────────────────────

/** 归一后的分页结果 */
export interface SyncPage<T> {
  records: T[]
  total: number
  current: number
  size: number
}

/** 分页查询参数 */
export interface SyncPageQuery {
  pageNum?: number
  pageSize?: number
}

// ────────────────────────── 引擎就绪度 ──────────────────────────

/**
 * 引擎就绪度。
 *
 * 排查「同步为什么不动」时的第一站：数据库通不通、死信堆了多少、有没有
 * running 任务已经卡了很久。字段全部宽松（后端可能给 db/database、conn/connected
 * 等同义名），组件层按顺序兜底。
 */
export interface EngineReadiness {
  /** 数据库是否可用 */
  dbOk?: boolean
  db?: boolean | string
  database?: boolean | string
  dbStatus?: string
  /** 待处理（未恢复）死信条数 */
  pendingDeadLetters?: number
  deadLetterPending?: number
  deadLetters?: number
  /** 最老 running 任务已运行分钟数 */
  oldestRunningMinutes?: number
  runningMinutes?: number
  /** 当前 running 任务数 */
  activeJobs?: number
  runningJobs?: number
  /** 引擎自身是否就绪 */
  ready?: boolean
  /** 后端附带的说明（未就绪原因等） */
  message?: string
  /** 允许后端透传额外字段 */
  [key: string]: any
}

// ────────────────────────── Schema 漂移 ──────────────────────────

/** 漂移种类（后端 {@code change_type} 的三取值） */
export type SchemaDriftChangeType = 'added' | 'removed' | 'type_changed'

/** 一条 Schema 漂移记录（源端字段与本地登记的字段/类型不一致） */
export interface SchemaDriftItem {
  id?: number | string
  sourceType?: string
  billType?: string
  /** 字段名（后端可能叫 fieldName / sourceField） */
  field?: string
  fieldName?: string
  sourceField?: string
  /**
   * 漂移种类：added / removed / type_changed。
   * 后端 {@code SyncSchemaDrift#changeType} 就是这三个值；老数据/v1 里可能叫 driftType。
   */
  changeType?: string
  /** 漂移种类（兼容字段，同 {@link changeType}） */
  driftType?: string
  /** 本地已登记的类型（变更前） */
  localType?: string
  oldType?: string
  /** 源端当前看到的类型（变更后） */
  newType?: string
  expectedType?: string
  /** 首次发现时间 */
  firstSeenAt?: string
  firstSeen?: string
  /** 最近发现时间 */
  lastSeenAt?: string
  lastSeen?: string
  /** 脱敏提示（类型名或截断示例），**不是**字段值明文 */
  sampleValue?: string
  resolved?: boolean | number
  [key: string]: any
}

/** 漂移列表查询 */
export interface SchemaDriftQuery extends SyncPageQuery {
  sourceType?: string
  /** 是否只看已处理；不传 = 全部 */
  resolved?: boolean | string
}

// ────────────────────────── 映射审计 ──────────────────────────

/** 一条映射变更审计 */
export interface MappingAuditItem {
  id?: number | string
  profileId?: number | string
  version?: number
  /** 动作：publish / rollback / save / delete… */
  action?: string
  operator?: string
  operatorName?: string
  /** 影响行数 */
  rowCount?: number
  affectedRows?: number
  createdAt?: string
  operatedAt?: string
  remark?: string
  [key: string]: any
}

// ────────────────────────── 配置变更审计 ──────────────────────────

/** 一条同步配置的变更审计 */
export interface ConfigAuditItem {
  id?: number | string
  configId?: number | string
  /** 变更字段 */
  field?: string
  fieldName?: string
  oldValue?: any
  newValue?: any
  operator?: string
  operatorName?: string
  createdAt?: string
  operatedAt?: string
  [key: string]: any
}

// ────────────────────────── 删除对账 ──────────────────────────

/** 删除对账请求体 */
export interface ReconcilePayload {
  configId: number | string
  billType?: string
  maxPages?: number
  /** 每类最多回多少条缺失单号（引擎默认 50） */
  sample?: number
}

/** 引擎对账的**单类**结果（见 sync-engine core/reconcile.py 的 results[]） */
export interface ReconcileBucket {
  billType?: string
  billTypeName?: string
  sourceCount?: number
  sourceTotal?: number
  sourcePages?: number
  localCount?: number
  missingCount?: number
  /** ⚠️ 引擎字段是**单数** missingSample（数组）；samples 是兼容键 */
  missingSample?: any[]
  /** 本次窗口是否被截断；true 时 missingCount 不可当删除依据 */
  truncated?: boolean
  sourceTruncated?: boolean
  localTruncated?: boolean
  error?: string | null
  [key: string]: any
}

/**
 * 删除对账结果。
 *
 * ⚠️ 这是**只告警、不删数据**的诊断：源端已经查不到的单据会在这里列出来，
 * 由人判断要不要处理。后端不会因为这份结果删任何行。
 *
 * 真实结构（sync-engine）是 `{success, dryRun, totalMissing, results:[每类一项]}`，
 * 顶层的 sourceCount/localCount/missingCount 是为了兼容早期猜想而保留的兜底。
 */
export interface ReconcileResult {
  success?: boolean
  message?: string
  error?: string
  dryRun?: boolean
  configId?: number | string
  billType?: string
  /** 所有类加起来缺失多少条（引擎字段 totalMissing） */
  totalMissing?: number
  /** 按单据类型分组的结果 */
  results?: ReconcileBucket[]
  /** 源端条数 */
  sourceCount?: number
  sourceTotal?: number
  /** 本地条数 */
  localCount?: number
  localTotal?: number
  /** 本地有、源端没有（缺失/疑似已删）的条数 */
  missingCount?: number
  /** 缺失样例（单据号或整条记录） */
  missingSamples?: any[]
  samples?: any[]
  /** 后端可能按单据类型分组返回 */
  details?: Array<Record<string, any>>
  [key: string]: any
}

/** 软删除确认词：后端只认这一个大写串才真正执行 */
export const SOFT_DELETE_CONFIRM_WORD = 'SOFT_DELETE'

/** 软删除请求体（{@code POST /v1/sync-config/deletion/soft-delete}） */
export interface SoftDeletePayload {
  configId: number | string
  billType?: string
  /** 只处理这些单号；空数组 = 什么都不做（不是「整个类型」） */
  sourceIds: Array<string | number>
  /** 谁点的（后端可选记录） */
  actor?: string
  /** 默认 true：只统计影响行数，不写库 */
  dryRun?: boolean
  /** 真实执行必须等于 SOFT_DELETE */
  confirm?: string
}

/**
 * 软删除结果。
 *
 * 后端实现可能在并行进行，字段读取处都做了兜底：影响行数优先 affected，
 * 其次 updated/deleted/softDeleted；命中明细优先 affectedIds。
 */
export interface SoftDeleteResult {
  success?: boolean
  message?: string
  dryRun?: boolean
  /** 提交的单号数 */
  requested?: number
  /** 补全后（含子表 / 关联行）实际影响的本地行数 */
  affected?: number
  updated?: number
  deleted?: number
  softDeleted?: number
  matched?: number
  /** 没在本地找到的单号（拼错 / 已删 / 不属于该类型） */
  notFound?: Array<string | number>
  notFoundCount?: number
  /** 命中的单号明细 */
  affectedIds?: Array<string | number>
  ids?: Array<string | number>
  [key: string]: any
}

// ────────────────────────── 资料（主数据）删除对账 / 按编码软删 ──────────────────────────

/**
 * 资料类型（与引擎 {@code core/master_sync.MASTER_ORDER} 的 kind 同名）。
 *
 * 只暴露**档案类**资料：库存现存量 / 往来余额 这类「绝对量覆盖」项不在列表里 ——
 * 它们不是档案，「按编码软删」对它们没有意义。
 */
export interface MasterKindOption {
  value: string
  label: string
}

export const MASTER_KIND_OPTIONS: MasterKindOption[] = [
  { value: 'goods', label: '商品' },
  { value: 'customer', label: '客户' },
  { value: 'supplier', label: '供应商' },
  { value: 'logistics', label: '物流公司' },
  { value: 'store', label: '仓库' },
  { value: 'brand', label: '品牌' },
  { value: 'unit', label: '计量单位' },
  { value: 'region', label: '客户区域' },
  { value: 'tag', label: '商品标签' },
]

/** kind → 中文名（后端万一回了清单外的 kind，也尽量说人话） */
export function masterKindLabel(kind?: string): string {
  if (!kind) return '-'
  const hit = MASTER_KIND_OPTIONS.find(o => o.value === kind)
  return hit ? hit.label : kind
}

/** 资料删除对账请求体（{@code POST /v1/sync-config/master-deletion/scan}） */
export interface MasterScanPayload {
  configId: number | string
  /** 只对账这些资料类型；空/不传 = 引擎按自己的默认清单 */
  kinds?: string[]
}

/** 引擎对账的**单类**结果 */
export interface MasterScanBucket {
  kind?: string
  kindName?: string
  /** 源端这一趟看到的编码数 */
  sourceCount?: number
  /** 本地这一类档案的行数 */
  localCount?: number
  /** 本地有、源端没看到（疑似已删）的编码数 */
  missingCount?: number
  /** 缺失编码样例（引擎字段是**单数** missingSample，数组） */
  missingSample?: Array<string | Record<string, any>>
  /** true = 这一类没翻完，missing 数不能当删除依据 */
  truncated?: boolean
  error?: string | null
  [key: string]: any
}

/** 资料删除对账结果 */
export interface MasterScanResult {
  success?: boolean
  message?: string
  /** 按资料类型分组的结果 */
  results?: MasterScanBucket[]
  /** 兼容：部分实现把明细放 details */
  details?: MasterScanBucket[]
  [key: string]: any
}

/** 资料软删确认词：与单据软删的 SOFT_DELETE **刻意不同**，后端只认这个 */
export const MASTER_SOFT_DELETE_CONFIRM_WORD = 'MASTER_SOFT_DELETE'

/** 资料软删请求体（{@code POST /v1/sync-config/master-deletion/soft-delete}） */
export interface MasterSoftDeletePayload {
  configId: number | string
  kind: string
  /** 只处理这些编码；空数组 = 什么都不做（不是「整个类型」） */
  codes: string[]
  actor?: string
  /** 默认 true：只统计匹配/影响行数 */
  dryRun?: boolean
  /** 真实执行必须等于 MASTER_SOFT_DELETE */
  confirm?: string
}

/** 资料软删结果 */
export interface MasterSoftDeleteResult {
  success?: boolean
  message?: string
  /** 后端在校验不通过时补的说明（如「按试跑处理」） */
  notice?: string
  auditId?: string
  kind?: string
  dryRun?: boolean
  /** 提交的编码数 */
  requested?: number
  /** 本地匹配到的档案数 */
  matched?: number
  /** 实际（或将要）软删的行数 */
  affected?: number
  /** 被丢弃/未匹配的编码数 */
  dropped?: number
  [key: string]: any
}

// ────────────────────────── 配置保存前校验 ──────────────────────────

/**
 * 配置校验结果（{@code POST /v1/sync-config/validate}）。
 *
 * 请求体与保存配置**完全一致**（同一套规则），所以校验通过后就不要再被保存接口打回。
 * `errors[].field` 是**后端 DTO 字段名**（displayName / syncCron / billTypes …），
 * 组件层按它把错误挂到对应表单项下。
 */
export interface ConfigValidateError {
  field?: string
  /** 兼容后端可能用 column / property 表达同一含义 */
  column?: string
  property?: string
  message?: string
  msg?: string
  [key: string]: any
}

/** 配置校验结果 */
export interface ConfigValidateResult {
  valid?: boolean
  errors?: ConfigValidateError[]
  /** 部分实现把校验失败原因放这里 */
  message?: string
  [key: string]: any
}

// ────────────────────────── 本地回填 ──────────────────────────

/** 本地回填请求体 */
export interface RepairPayload {
  billType?: string
  dryRun?: boolean
  /** 允许回填未经核实的映射列 */
  allowUnverified?: boolean
  /** 列白名单；不传时后端默认回填 status */
  columns?: string[]
}

/**
 * 本地回填结果。
 *
 * 语义：用 `sync_records` 里已下载的原始 JSON 重放映射，补本地表缺的列。
 * `dryRun=true` 只统计不写库；`columnsIgnored` 是本次被忽略的列（不在白名单 /
 * 未核实 / 本地无此列），必须显示出来，否则用户会以为「填了就一定生效」。
 */
export interface RepairResult {
  success?: boolean
  message?: string
  dryRun?: boolean
  /** 扫描行数 */
  scanned?: number
  /** 实际更新（dryRun 下为「将更新」）行数 */
  updated?: number
  /** 跳过的行数（无需回填 / 未核实） */
  skipped?: number
  /** 被忽略的列 */
  columnsIgnored?: string[]
  /** 实际生效的列 */
  columnsApplied?: string[]
  [key: string]: any
}

// ────────────────────────── 操作结果 ──────────────────────────

/** 暂停 / 继续 / 取消这类操作的回执（宽形状，后端实现各异） */
export interface SyncActionAck {
  success?: boolean
  message?: string
  /** 暂停类接口会回读引擎真值 */
  paused?: boolean
  jobId?: string
  [key: string]: any
}

// ────────────────────────── 本地中转同步 ──────────────────────────

/**
 * 本地 HTTP CONNECT 中转的状态（{@code GET/POST /v1/sync-config/relay}）。
 *
 * <p>「本地中转同步」= 让同步引擎先连到本机跑的 HTTP CONNECT 代理（Docker 起的
 * 那个中转服务），再由它出网。开关只改后端配置，代理本身起没起要由前端另测。</p>
 *
 * <p>`reachable` 是**后端从自己那边**探代理的结果 —— 它与浏览器探 `127.0.0.1` 是
 * 两个视角（引擎可能跑在容器里），所以两者都要看。</p>
 */
export interface RelayStatus {
  enabled?: boolean
  proxyUrl?: string
  reachable?: boolean
  clientIp?: string
  [key: string]: any
}

// ────────────────────────── 归一化工具 ──────────────────────────

/**
 * 把后端返回的分页体归一成 {@link SyncPage}。
 *
 * 后端历史上有三种形状：`{records,total}`（MyBatis-Plus）、`{list,total}`（PageHelper）、
 * 直接数组。这里统一收口，组件层不再判断。
 */
export function normalizePage<T>(res: any): SyncPage<T> {
  if (Array.isArray(res)) {
    return { records: res as T[], total: res.length, current: 1, size: res.length || 0 }
  }
  const records = Array.isArray(res?.records)
    ? res.records
    : Array.isArray(res?.list)
      ? res.list
      : Array.isArray(res?.data)
        ? res.data
        : []
  return {
    records: records as T[],
    total: Number(res?.total ?? records.length) || 0,
    current: Number(res?.current ?? res?.pageNum ?? 1) || 1,
    size: Number(res?.size ?? res?.pageSize ?? records.length) || 0,
  }
}

/** 过滤空查询参数（空串会被后端当成「等值匹配空」，把结果筛成 0 条） */
function compact<T extends object>(params?: T): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  if (!params) return out
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    out[k] = v
  }
  return out
}

/** 取第一个有值的键（同义字段兼容） */
export function pickField(row: any, keys: string[]): any {
  for (const k of keys) {
    const v = row?.[k]
    if (v !== undefined && v !== null && v !== '') return v
  }
  return undefined
}

// ────────────────────────── 接口 ──────────────────────────

export const syncOpsApi = {
  // ── 单条配置的暂停 / 继续 ──

  /**
   * 暂停**这一条配置**的同步。
   *
   * 与页面工具条的「暂停同步」（引擎级，对所有配置生效）不同：这是按配置维度的
   * 平滑停车，跑完当前页才停，断点保留。多平台同时同步时，只停自己那条。
   */
  pauseConfig(id: number | string): Promise<SyncActionAck> {
    return request.post(`${BASE}/${id}/pause`)
  },

  /** 继续**这一条配置**（从断点续传） */
  resumeConfig(id: number | string): Promise<SyncActionAck> {
    return request.post(`${BASE}/${id}/resume`)
  },

  /**
   * 取消当前任务。
   *
   * 引擎是全局单飞的，所以 jobId 是必填 —— 前端从 `/engine/active` 取不到时
   * 应当引导用户去「任务运行」页取消，而不是盲发一个空 jobId。
   */
  cancelJob(jobId: string): Promise<SyncActionAck> {
    return request.post(`${BASE}/cancel`, { jobId })
  },

  // ── 删除对账 / 本地回填 ──

  /**
   * 删除对账（dry-run 语义）。
   *
   * 只能「报警」：把源端查不到、本地还留着的单据列出来。**不会删任何数据**。
   */
  reconcileDeleted(payload: ReconcilePayload): Promise<ReconcileResult> {
    return request.post(`${BASE}/reconcile-deleted`, payload)
  },

  /**
   * 本地回填：用已下载的原始数据重放映射，补齐本地表缺的列（默认 status）。
   *
   * `dryRun=true`（默认）只统计不写库 —— 这个动作会改业务表，先看数字再落地。
   */
  repair(id: number | string, payload: RepairPayload): Promise<RepairResult> {
    return request.post(`${BASE}/${id}/repair`, payload)
  },

  // ── 诊断查询 ──

  /** Schema 漂移列表（源端字段/类型变化） */
  async schemaDrift(query: SchemaDriftQuery): Promise<SyncPage<SchemaDriftItem>> {
    const res: any = await request.get(`${BASE}/schema-drift`, compact(query))
    return normalizePage<SchemaDriftItem>(res)
  },

  /**
   * 把一条漂移标记为「已处理」。
   *
   * 只是标记（人已经确认过 / 已经补了映射），**不会**自动改映射，也不会重跑同步。
   */
  resolveSchemaDrift(id: number | string): Promise<SyncActionAck> {
    return request.post(`${BASE}/schema-drift/${id}/resolve`, { resolved: true })
  },

  /**
   * **按单号软删本地单据**（{@code POST /deletion/soft-delete}）。
   *
   * <p>只按 `sourceIds` 里列出来的单号处理，**不会**因为少填了一个单号就动整个类型；
   * `dryRun=true`（默认）只返回「补全后影响多少行」，不写库；真实执行必须带
   * `confirm='SOFT_DELETE'`。</p>
   */
  softDelete(payload: SoftDeletePayload): Promise<SoftDeleteResult> {
    return request.post(`${BASE}/deletion/soft-delete`, payload)
  },

  /**
   * **资料（主数据）删除对账**（{@code POST /master-deletion/scan}）。
   *
   * <p>与单据对账平行：单据按单号求差集，资料按**编码**（商品编码 / 客户编码 / 仓库编码…）求差集。
   * 只报告「源端这一趟没看到」的编码，**不会删任何数据**。慢接口（引擎要逐类翻源端档案），
   * 调用方必须按「可能等很久」处理 loading。</p>
   */
  scanMasterDeletion(payload: MasterScanPayload): Promise<MasterScanResult> {
    return request.post(`${BASE}/master-deletion/scan`, payload)
  },

  /**
   * **按编码软删资料**（{@code POST /master-deletion/soft-delete}）。
   *
   * <p>只按 `codes` 里列出来的编码处理，**不会**删除整个类型；`dryRun=true`（默认）只回
   * 匹配/影响行数，不写库；真实执行必须带 `confirm='MASTER_SOFT_DELETE'`（与单据软删的
   * `SOFT_DELETE` 不同，串用不会生效）。</p>
   */
  softDeleteMaster(payload: MasterSoftDeletePayload): Promise<MasterSoftDeleteResult> {
    return request.post(`${BASE}/master-deletion/soft-delete`, payload)
  },

  /**
   * **保存前校验配置**（{@code POST /validate}），请求体与保存完全一致。
   *
   * 校验只读、无副作用；`valid=false` 时按 `errors[].field` 把错误挂到对应表单项。
   */
  validateConfig(payload: Record<string, any>): Promise<ConfigValidateResult> {
    return request.post(`${BASE}/validate`, payload)
  },

  /** 映射方案变更审计（版本 / 动作 / 操作人 / 影响行数） */
  async mappingAudit(
    profileId: number | string,
    query: SyncPageQuery,
  ): Promise<SyncPage<MappingAuditItem>> {
    const res: any = await request.get(
      `${MAPPING_BASE}/profiles/${profileId}/audit`,
      compact(query),
    )
    return normalizePage<MappingAuditItem>(res)
  },

  /** 引擎就绪度（DB / 待处理死信 / 最老 running 分钟） */
  engineReadiness(): Promise<EngineReadiness> {
    return request.get(`${BASE}/engine/readiness`)
  },

  /** 同步配置变更审计（字段 / 旧值 / 新值 / 操作人 / 时间） */
  async configAudit(
    query: SyncPageQuery & { configId?: number | string },
  ): Promise<SyncPage<ConfigAuditItem>> {
    const res: any = await request.get(`${BASE}/audit`, compact(query))
    return normalizePage<ConfigAuditItem>(res)
  },

  // ── 本地中转同步（本地 HTTP CONNECT 代理） ──

  /**
   * 读本地中转到当前状态。
   *
   * 只读、无副作用：页面加载/刷新时调它把开关与状态标签同步到后端真值，
   * 前端不自己猜「上次是不是开的」。
   */
  getRelay(): Promise<RelayStatus> {
    return request.get(`${BASE}/relay`)
  },

  /**
   * 开关本地中转。
   *
   * `enabled=false` 即回到直连。响应回读同一份 {@link RelayStatus}，
   * 调用方应用返回值（而不是本地的 checked）刷新界面 ——
   * 后端可能因为代理探不通而不生效。
   */
  setRelay(enabled: boolean): Promise<RelayStatus> {
    return request.post(`${BASE}/relay`, { enabled })
  },
}
