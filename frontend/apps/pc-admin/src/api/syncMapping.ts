/**
 * 外链同步 —— 字段映射 v2 接口
 *
 * 与旧 `/v1/sync-config/{id}/field-mappings` 的区别：
 *  · 映射以「方案（profile）」为单位管理，方案有草稿 / 已发布两个版本，支持发布、回滚、版本记录；
 *  · 映射行按单据类型（billType + HEADER/DETAIL 分层）批量维护；
 *  · 平台通用方案（tenantId = 0 或 profileCode = default）由平台维护，租户只读，只能「复制为新方案」。
 *
 * 约定：本模块只封装路径与类型，不做业务判断；业务态（只读/草稿/已发布）判断放在组件层。
 * 注意 `request` 的 baseURL 已是 `/api`，故这里不要再写 `/api` 前缀。
 */
import request from '@/utils/request'

/** v2 接口根路径 */
const BASE = '/v1/sync-mapping'

// ────────────────────────── 类型 ──────────────────────────

/** 映射方案状态 */
export type MappingProfileStatus = 'DRAFT' | 'PUBLISHED' | 'DISABLED'

/** 映射行状态：草稿 / 已发布 */
export type MappingRowStatus = 'DRAFT' | 'PUBLISHED'

/** 映射范围：表头 / 明细 */
export type MappingScope = 'HEADER' | 'DETAIL'

/** 转换类型 */
export type TransformType =
  | 'direct'
  | 'enum'
  | 'default'
  | 'to_str'
  | 'to_int'
  | 'to_float'
  | 'to_date'
  | 'to_bool'
  | 'lookup'

/** 转换配置。各转换类型只用到自己那几个键，其余留空即可。 */
export interface TransformConfig {
  /** default：固定填充值 */
  value?: any
  /** enum：内联键值映射 { 源值: 目标值 } */
  mapping?: Record<string, any>
  /** enum：引用值字典编码 */
  valueMapCode?: string
  /** to_date：输入日期格式，如 yyyy-MM-dd */
  format?: string
  /** to_float：小数位 */
  scale?: number
  /** to_str：是否去首尾空格 */
  trim?: boolean
  /** 允许后端透传额外键 */
  [key: string]: any
}

/** 映射方案 */
export interface MappingProfile {
  id: number | string
  /** 0 = 平台通用方案 */
  tenantId: number
  sourceType: string
  profileCode: string
  profileName: string
  description?: string
  /** 当前生效版本号 */
  currentVersion: number
  status: MappingProfileStatus | string
  /** 是否默认方案（同步配置不指定方案时用它） */
  isDefault: boolean
  /** 当前登录者能否编辑（平台通用方案对租户为 false） */
  editable: boolean
  publishedAt?: string
}

/** 映射行 */
export interface MappingRow {
  id?: number | string
  profileId?: number | string
  billType: string
  scope: MappingScope
  sourceField: string
  sourceLabel?: string
  targetField: string
  targetLabel?: string
  transformType: TransformType | string
  transformConfig?: TransformConfig | null
  valueMapCode?: string
  defaultValue?: string
  required?: boolean
  sortOrder?: number
  mappingStatus?: MappingRowStatus | string
  mappingVersion?: number
  /** 1 启用 / 0 停用 */
  status?: number
}

/** 方案版本记录 */
export interface MappingRevision {
  version: number
  remark?: string
  publishedAt?: string
  publishedBy?: string
  rowCount?: number
  current?: boolean
}

/** 值字典项 */
export interface ValueMapItem {
  source: string
  target: string
  remark?: string
}

/** 值字典 */
export interface ValueMap {
  id?: number | string
  tenantId?: number
  sourceType: string
  code: string
  name: string
  description?: string
  /** 键值对集合，后端可能以 JSON 字符串返回 */
  items?: ValueMapItem[] | Record<string, unknown> | string
  status?: number
  /** 当前会话能否修改（平台通用字典对租户为 false） */
  editable?: boolean
}

/** 平台字段元数据（schema-fields） */
export interface SchemaField {
  id?: number | string
  sourceType: string
  billType: string
  field: string
  label: string
  scope?: MappingScope
  dataType?: string
  required?: boolean
  sample?: string
  /** 是否来自采集（true）还是手工登记 */
  collected?: boolean
}

/** 校验问题 */
export interface ValidateIssue {
  rowIndex: number
  field: string
  /** ERROR 阻断发布，WARN 仅提示 */
  level: 'ERROR' | 'WARN'
  message: string
}

/** 校验结果 */
export interface ValidateResult {
  valid?: boolean
  errorCount?: number
  warnCount?: number
  issues: ValidateIssue[]
}

/** 预览结果 */
export interface PreviewResult {
  header?: Record<string, any>
  details?: Array<Record<string, any>>
  issues?: ValidateIssue[]
}

/** 影响分析结果（单个目标字段被哪些单据/方案引用） */
export interface ImpactResult {
  targetField: string
  total?: number
  items: Array<{
    billType: string
    billTypeName?: string
    profileId?: number | string
    profileCode?: string
    profileName?: string
    scope?: MappingScope
    rowCount?: number
  }>
}

// ────────────────────────── 方案 ──────────────────────────

export const syncMappingProfileApi = {
  list(sourceType?: string): Promise<MappingProfile[]> {
    return request.get(`${BASE}/profiles`, { sourceType })
  },
  create(data: {
    sourceType: string
    profileCode: string
    profileName: string
    description?: string
    /** 从已有方案复制（用于「复制为新方案」） */
    fromProfileId?: number | string
  }): Promise<MappingProfile> {
    return request.post(`${BASE}/profiles`, data)
  },
  /** 创建 / 重置草稿（把当前已发布内容拷到草稿区） */
  createDraft(id: number | string): Promise<any> {
    return request.post(`${BASE}/profiles/${id}/draft`)
  },
  publish(id: number | string, remark?: string): Promise<any> {
    return request.post(`${BASE}/profiles/${id}/publish`, undefined, { params: { remark } })
  },
  rollback(id: number | string, version: number): Promise<any> {
    return request.post(`${BASE}/profiles/${id}/rollback`, undefined, { params: { version } })
  },
  revisions(id: number | string): Promise<MappingRevision[]> {
    return request.get(`${BASE}/profiles/${id}/revisions`)
  },
}

// ────────────────────────── 映射行 ──────────────────────────

export const syncMappingRowApi = {
  list(
    profileId: number | string,
    params: { billType?: string; mappingStatus?: MappingRowStatus },
  ): Promise<MappingRow[]> {
    return request.get(`${BASE}/profiles/${profileId}/mappings`, params)
  },
  batchSave(profileId: number | string, billType: string, rows: MappingRow[]): Promise<MappingRow[]> {
    return request.post(`${BASE}/profiles/${profileId}/mappings/batch`, { billType, rows })
  },
  initTemplate(profileId: number | string, billType: string): Promise<MappingRow[]> {
    return request.post(`${BASE}/profiles/${profileId}/mappings/init-template`, undefined, {
      params: { billType },
    })
  },
  validate(profileId: number | string, billType: string): Promise<ValidateResult> {
    return request.post(`${BASE}/profiles/${profileId}/mappings/validate`, undefined, {
      params: { billType },
    })
  },
  preview(profileId: number | string, billType: string, sample: any): Promise<PreviewResult> {
    return request.post(`${BASE}/profiles/${profileId}/mappings/preview`, { billType, sample })
  },
  /** 导出映射 JSON（后端返回 JSON，前端再落成本地文件） */
  exportJson(profileId: number | string, billType: string): Promise<any> {
    return request.get(`${BASE}/profiles/${profileId}/mappings/export`, { billType })
  },
  importRows(profileId: number | string, billType: string, rows: MappingRow[]): Promise<MappingRow[]> {
    return request.post(`${BASE}/profiles/${profileId}/mappings/import`, { billType, rows })
  },
}

// ────────────────────────── 值字典 ──────────────────────────

/**
 * 后端契约是 mapCode / mapName / items(Map)，页面用的是 code / name / items(数组)。
 * 在 API 边界统一转换，页面无需感知两套命名。
 */
function toValueMap(row: any): ValueMap {
  return {
    id: row?.id,
    tenantId: row?.tenantId ?? row?.tenant_id,
    sourceType: row?.sourceType,
    code: row?.code ?? row?.mapCode,
    name: row?.name ?? row?.mapName,
    description: row?.description,
    items: normalizeValueMapItems(row?.items),
    status: row?.status,
    editable: row?.editable,
  }
}

function toValueMapRequest(data: Partial<ValueMap>) {
  const items: Record<string, string> = {}
  for (const item of normalizeValueMapItems(data.items)) {
    if (item.source !== '') items[item.source] = item.target
  }
  return {
    sourceType: data.sourceType,
    mapCode: data.code,
    mapName: data.name,
    description: data.description,
    items,
    status: data.status,
  }
}

export const syncValueMapApi = {
  async list(sourceType?: string): Promise<ValueMap[]> {
    const rows: any = await request.get(`${BASE}/value-maps`, { sourceType })
    return (Array.isArray(rows) ? rows : []).map(toValueMap)
  },
  async create(data: Partial<ValueMap>): Promise<ValueMap> {
    return toValueMap(await request.post(`${BASE}/value-maps`, toValueMapRequest(data)))
  },
  async update(id: number | string, data: Partial<ValueMap>): Promise<ValueMap> {
    return toValueMap(await request.put(`${BASE}/value-maps/${id}`, toValueMapRequest(data)))
  },
  remove(id: number | string): Promise<any> {
    return request.delete(`${BASE}/value-maps/${id}`)
  },
}

// ────────────────────────── 平台字段 / 影响分析 ──────────────────────────

/** 后端 SchemaFieldVO 用 fieldName/fieldLabel/sampleValue；页面统一用 field/label/sample。 */
function toSchemaField(row: any, fallback: { sourceType: string; billType?: string }): SchemaField {
  return {
    id: row?.id,
    sourceType: row?.sourceType ?? fallback.sourceType,
    billType: row?.billType ?? fallback.billType ?? '',
    field: String(row?.field ?? row?.fieldName ?? ''),
    label: String(row?.label ?? row?.fieldLabel ?? row?.field ?? row?.fieldName ?? ''),
    dataType: row?.dataType,
    required: !!row?.required,
    sample: row?.sample ?? row?.sampleValue,
    collected: true,
  }
}

export const syncSchemaApi = {
  async fields(params: { sourceType: string; billType?: string }): Promise<SchemaField[]> {
    const rows: any = await request.get(`${BASE}/schema-fields`, params)
    return (Array.isArray(rows) ? rows : [])
      .map(row => toSchemaField(row, params))
      .filter(field => field.field !== '')
  },
  /** 按当前映射刷新某个单据类型的源字段目录 */
  refresh(sourceType: string, billType: string, fields: SchemaField[]): Promise<any> {
    return request.post(`${BASE}/schema-fields/refresh`, {
      sourceType,
      billType,
      fields: fields
        .filter(field => field.field)
        .map(field => ({
          fieldName: field.field,
          fieldLabel: field.label,
          dataType: field.dataType,
          required: !!field.required,
          sampleValue: field.sample,
        })),
    })
  },
}

export const syncImpactApi = {
  query(params: { sourceType: string; targetField: string }): Promise<ImpactResult> {
    return request.get(`${BASE}/impact`, params)
  },
}

// ────────────────────────── 工具：值字典 items 归一化 ──────────────────────────

/** 把后端可能返回的 items（数组 / JSON 字符串）统一成数组 */
export function normalizeValueMapItems(items: ValueMap['items']): ValueMapItem[] {
  if (!items) return []
  if (Array.isArray(items)) {
    return items.map(it => ({
      source: String((it as ValueMapItem)?.source ?? ''),
      target: String((it as ValueMapItem)?.target ?? ''),
      remark: (it as ValueMapItem)?.remark,
    }))
  }
  if (typeof items === 'string') {
    try {
      const parsed = JSON.parse(items)
      if (Array.isArray(parsed)) return normalizeValueMapItems(parsed)
      if (parsed && typeof parsed === 'object') {
        return normalizeValueMapItems(parsed as Record<string, unknown>)
      }
    } catch {
      return []
    }
  }
  if (typeof items === 'object') {
    // 后端 items 是 { 源值: 目标值 } 的 JSONB 对象
    return Object.entries(items as Record<string, unknown>).map(([k, v]) => ({
      source: String(k),
      target: String(v ?? ''),
    }))
  }
  return []
}

/** 转换类型的中文名（表格 / 下拉共用，避免两处文案不一致） */
export const TRANSFORM_TYPE_LABELS: Record<string, string> = {
  direct: '直接映射',
  enum: '枚举转换',
  default: '默认值',
  to_str: '转字符串',
  to_int: '转整数',
  to_float: '转小数',
  to_date: '转日期',
  to_bool: '转布尔',
  lookup: '字典查找',
}

/** 转换类型下拉选项 */
export const TRANSFORM_TYPE_OPTIONS = Object.entries(TRANSFORM_TYPE_LABELS).map(([value, label]) => ({
  value,
  label,
}))
