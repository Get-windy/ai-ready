import request, { type ApiResponse, type PageResponse } from '@/utils/request'

// ═══════════════════════════════════════════════════════════════
// 共享类型
// ═══════════════════════════════════════════════════════════════

/** 边距配置 */
export interface MarginConfig {
  top: number
  bottom: number
  left: number
  right: number
}

/**
 * 打印模板。
 * status 是字符串枚举（后端该列是 varchar）：'DRAFT' | 'PUBLISHED' | 'DISABLED'
 */
/** 打印场景：DOC=单据整页，其余为标签场景 */
export type PrintScene =
  | 'DOC'
  | 'BOX'
  | 'LOGISTICS'
  | 'BARCODE'
  | 'COMBO_BARCODE'
  | 'BATCH_BARCODE'
  | 'LOCATION_BARCODE'

/** 渲染模式：PAGE=整页单据，LABEL=标签画布 */
export type PrintTemplateMode = 'PAGE' | 'LABEL'

export interface PrintTemplateVO {
  templateId: number
  tenantId: number
  pageCode: string
  scene: PrintScene
  templateMode: PrintTemplateMode
  templateName: string
  templateJson: string
  paperSize: string
  paperWidth: number
  paperHeight: number
  marginTop: number
  marginBottom: number
  marginLeft: number
  marginRight: number
  /** 'DRAFT' | 'PUBLISHED' | 'DISABLED' */
  status: string
  isDefault: boolean
  version: number
  createdAt: string
  updatedAt: string
}

/** 创建模板请求 */
export interface PrintTemplateCreateRequest {
  pageCode: string
  /** 缺省 DOC，兼容旧调用 */
  scene?: PrintScene
  /** 缺省按 scene 推断：DOC → PAGE，标签场景 → LABEL */
  templateMode?: PrintTemplateMode
  templateName: string
  templateJson: string
  paperSize: string
  paperWidth: number
  paperHeight: number
  /**
   * 后端 `PrintTemplateCreateRequest` 的页边距是**四个平铺字段**（不是 margins 对象）。
   * 这里按后端契约声明，避免提交后边距被静默丢弃。
   */
  marginTop?: number
  marginBottom?: number
  marginLeft?: number
  marginRight?: number
  /**
   * @deprecated 旧调用方使用的嵌套写法，后端不识别；新代码请用上面的平铺字段。
   */
  margins?: MarginConfig
}

/** 模板查询参数 */
export interface PrintTemplateQuery {
  page: number
  size: number
  pageCode?: string
  scene?: PrintScene
  templateMode?: PrintTemplateMode
  /** 'DRAFT' | 'PUBLISHED' | 'DISABLED' */
  status?: string
}

/**
 * 内置模板预置结果（POST /templates/seed）。
 * 后端幂等口径：同名模板存在时不覆盖，只有 overwrite=true 才更新内容。
 */
export interface PrintTemplateSeedItem {
  pageCode: string
  /** 场景：DOC / BOX / LOGISTICS / … */
  scene?: string
  templateName: string
  /** INSERTED / UPDATED / SKIPPED */
  action: string
  message?: string | null
}

export interface PrintTemplateSeedReport {
  total: number
  inserted: number
  updated: number
  skipped: number
  failed: number
  items: PrintTemplateSeedItem[]
}

/** 内置模板覆盖情况（GET /templates/seed/status），按 pageCode + scene 统计 */
export interface PrintTemplateSeedStatus {
  pageCode: string
  scene?: string
  expected: number
  seeded: number
  missing: number
  missingTemplates: string[]
}

/** 导入冲突策略 */
export type PrintTemplateImportStrategy = 'skip' | 'overwrite' | 'rename'

/**
 * 模板导入/导出交换对象。
 * 不含 templateId / tenantId / status：导入方由服务端会话决定租户，新导入模板一律为草稿。
 */
export interface PrintTemplateExchangeItem {
  pageCode: string
  scene?: PrintScene
  templateMode?: PrintTemplateMode
  templateName: string
  templateJson: Record<string, any> | string | null
  paperSize: string
  paperWidth: number | null
  paperHeight: number | null
  marginTop: number | null
  marginBottom: number | null
  marginLeft: number | null
  marginRight: number | null
  isDefault?: boolean
}

/** 模板导入统计 */
export interface PrintTemplateImportResult {
  total: number
  imported: number
  updated: number
  skipped: number
  renamed: number
  messages: string[]
}

/** 模板版本快照（templateJson 由后端解析成对象下发） */
export interface PrintTemplateVersionVO {
  versionId: number
  templateId: number
  tenantId: number
  versionNo: number
  templateJson: Record<string, any> | null
  paperSize: string
  paperWidth: number | null
  paperHeight: number | null
  marginTop: number | null
  marginBottom: number | null
  marginLeft: number | null
  marginRight: number | null
  /** 'DRAFT' | 'PUBLISHED' | 'DISABLED' */
  status: string
  createdBy: number | null
  createdAt: string
}

/** 打印审计记录（GET /audit） */
export interface PrintAuditLogVO {
  auditId: number
  tenantId: number
  userId: number | null
  pageCode: string
  documentType: string
  documentId: number | null
  documentNo: string
  templateId: number | null
  templateName: string
  scene: string
  copies: number
  /** LOCAL / REMOTE */
  printMode: string
  /** SUCCESS / FAIL */
  result: string
  errorMessage: string
  createdAt: string
}

/** 打印审计查询参数 */
export interface PrintAuditQuery {
  /** 分页入参遵循 AI_DEVELOPER_RULES §10.1：pageNum / pageSize */
  pageNum: number
  pageSize: number
  pageCode?: string
  documentType?: string
  documentId?: number
  documentNo?: string
  templateId?: number
  /** SUCCESS / FAIL */
  result?: string
  /** LOCAL / REMOTE */
  printMode?: string
  startTime?: string
  endTime?: string
}

/** 打印链 */
export interface PrintChainVO {
  chainId: number
  tenantId: number
  pageCode: string
  chainName: string
  description: string
  status: string
  sortOrder: number
  createdAt: string
  items?: ChainItemVO[]
}

/** 链节点 */
export interface ChainItemVO {
  itemId: number
  chainId: number
  stepOrder: number
  templateId: number
  templateName: string
  clientId: number
  clientName: string
  printerName: string
  groupId?: number
  groupName?: string
  screenshotMode: string
  screenshotConfirmTimeout: number
}

/** 链节点请求 */
export interface ChainItemRequest {
  stepOrder: number
  templateId: number
  /** 单机目标；与 groupId 二选一 */
  clientId?: number
  printerName?: string
  /** 打印机组；非空时一次展开为组内每台打印机各一个任务 */
  groupId?: number
  screenshotMode?: string
  screenshotConfirmTimeout?: number
}

/** 创建打印链请求 */
export interface PrintChainCreateRequest {
  pageCode: string
  chainName: string
  description?: string
  sortOrder?: number
  items: ChainItemRequest[]
}

/** 打印链查询参数 */
export interface PrintChainQuery {
  page: number
  size: number
  pageCode?: string
}

/** 打印客户端 */
export interface PrintClientVO {
  clientId: number
  tenantId: number
  clientName: string
  clientCode: string
  authKey: string
  status: string
  lastHeartbeat: string
  clientIp: string
  clientVersion: string
  defaultPrinter: string
  createdAt: string
}

/** 注册客户端请求 */
export interface PrintClientRegisterRequest {
  clientName: string
  clientVersion?: string
}

// ── 打印机组 ──────────────────────────────────────────────

export interface PrinterGroupItem {
  itemId?: number
  clientId: number
  clientName?: string
  printerName?: string
  sortOrder?: number
}

export interface PrinterGroupVO {
  groupId: number
  tenantId: number
  groupName: string
  storeId?: number | null
  storeName?: string | null
  status: string
  remark?: string | null
  createdAt?: string
  updatedAt?: string
  items: PrinterGroupItem[]
}

export interface PrinterGroupRequest {
  groupName: string
  storeId?: number | null
  storeName?: string | null
  status?: string
  remark?: string
  items: Array<{ clientId: number; printerName?: string; sortOrder?: number }>
}

/** 客户端查询参数 */
export interface PrintClientQuery {
  page: number
  size: number
  status?: string
}

/** 打印任务 */
export interface PrintTaskVO {
  taskId: number
  taskCode: string
  pageCode: string
  documentType: string
  documentId: number
  documentNo: string
  chainId: number
  chainName: string
  stepOrder: number
  clientId: number
  clientName: string
  printerName: string
  templateId: number
  templateName: string
  status: string
  priority: number
  errorMessage: string
  submitTime: string
  startTime: string
  completeTime: string
  screenshotId: number
  screenshotStatus: string
  createdAt: string
}

/** 执行打印链请求 */
export interface PrintExecuteRequest {
  chainId: number
  dataJson: string
  pageCode?: string
  documentType?: string
  documentId?: number
  documentNo?: string
}

/** 任务查询参数 */
export interface PrintTaskQuery {
  page: number
  size: number
  status?: string
  pageCode?: string
  documentType?: string
  documentNo?: string
  chainId?: number
  startTime?: string
  endTime?: string
}

/** 截图 */
export interface ScreenshotVO {
  screenshotId: number
  taskCode: string
  templateId: number
  imageUrl: string
  imageWidth: number
  imageHeight: number
  status: string
  errorMessage: string
  durationMs: number
  createdAt: string
}

/** 创建截图请求 */
export interface ScreenshotCreateRequest {
  templateId: number
  dataJson: string
  pageCode?: string
}

/** 截图查询参数 */
export interface ScreenshotQuery {
  page: number
  size: number
}

/** 公式校验请求 */
export interface FormulaValidateRequest {
  expression: string
  sampleValue?: string
}

/** 公式校验结果 */
export interface FormulaValidateResult {
  valid: boolean
  previewResult: string
  errorMessage: string
}

/** 模板渲染请求 */
export interface TemplateRenderRequest {
  templateJson: string
  dataJson: string
}

/** 模板渲染结果 */
export interface TemplateRenderResult {
  html: string
}

/**
 * 「单据打印」页面级信息（后端已发布模板 + 是否后端可装配数据）。
 *
 * 模板正文一并下发：兼容路径（页面自己给数据）要在前端本地渲染，拿到模板就得能画。
 * 单独再取一次详情会多要一个 print:template:detail 权限，只有 list 的角色会突然打不出预览。
 */
export interface DocumentTemplatesVO {
  pageCode: string
  /** 后端是否已注册该页面的数据装配器（true 才能只给单据主键打印） */
  supported: boolean
  defaultTemplateId: number | null
  templates: Array<{
    templateId: number
    templateName: string
    scene?: PrintScene
    templateMode?: PrintTemplateMode
    isDefault: boolean
    paperSize: string
    version: number
    updatedAt: string
    templateJson: string
  }>
}

/** 按单据渲染打印内容的结果 */
export interface DocumentPrintResultVO {
  html: string
  templateId: number
  templateName: string
  paperSize: string
  paperWidth: number | null
  paperHeight: number | null
  defaultTemplateId: number | null
  documentNo: string | null
}

/** 模板可引用字段（设计器字段选择用；只有字段名与类型，不含真实值） */
export interface PrintPageField {
  field: string
  type: string
}

export interface PrintPageFields {
  pageCode: string
  /** 该页面是否已注册后端装配器 */
  supported: boolean
  /** 是否成功取到样例（取不到时字段清单为空） */
  sampled: boolean
  /** 单据头字段 */
  fields: PrintPageField[]
  /** 明细行字段（表格列用） */
  itemFields: PrintPageField[]
}

// ═══════════════════════════════════════════════════════════════
// 分区模板（templateJson 里带 sections 的那一套）
//
// 与「自由布局」（顶层 components + 绝对坐标）并存，由引擎按有没有
// sections 自动分流。这里只描述前端设计器要编辑的字段，取值一律可缺省。
// ═══════════════════════════════════════════════════════════════

/** 分区里的一条条目：文字 / 字段 / 页码 */
export interface SectionEntry {
  /**
   * 流式区（页眉/页脚）可用 label / field / pageNumber / barcode / qrcode / image；
   * 栅格区（单据信息/合计）只有 label / field（不写按 field 处理）
   */
  type?: 'label' | 'field' | 'pageNumber' | 'barcode' | 'qrcode' | 'image'
  /** type=image 时的图片地址 */
  src?: string
  /** type=barcode 时的码制，默认 CODE128；与后端 BarcodeImageRenderer 取值一致 */
  barcodeFormat?: string
  /** type=label 时的文字内容 */
  content?: string
  /** 字段前面的标签，留空则只打印值 */
  label?: string
  /** 字段名 */
  field?: string
  /** 栅格区占几列（默认 1） */
  span?: number
  /** type=pageNumber 的页码格式，{0}=当前页 {1}=总页数 */
  format?: string
  /** 显示格式：date / number / enum / rmbUpper / expression */
  formatConfig?: Record<string, any>
  /** 数值小数位（等价于 formatConfig.number.decimals） */
  digits?: number
  /** 样式白名单：fontSize/fontWeight/fontFamily/color/backgroundColor/textAlign/border/padding/fontStyle/lineHeight */
  style?: Record<string, any>
  [key: string]: any
}

/** 页眉 / 页脚：竖向流式排布 */
export interface PrintFlowSection {
  /** 每页都打印（默认 true） */
  repeat?: boolean
  /** 固定高度（mm），不填按内容撑开 */
  height?: number
  /** 仅页脚：bottom=吸在纸底（默认），flow=跟着内容走 */
  position?: 'bottom' | 'flow'
  items: SectionEntry[]
}

/** 单据信息 / 合计：栅格自动排布 */
export interface PrintGridSection {
  /** 栅格总列数，默认 12 */
  columns?: number
  /** 字段标签占几列，默认 1 */
  labelSpan?: number
  /** 是否画边框，默认 false（与引擎 Boolean.TRUE.equals 口径一致）；新建模板会显式写 true */
  border?: boolean
  items: SectionEntry[]
}

/** 明细列 */
export interface PrintItemsColumn {
  header: string
  field: string
  /** "70px" 或纯数字（自动补 px），留空自适应 */
  width?: string | number
  align?: 'left' | 'center' | 'right'
  /** 只有 'sum' 会出合计 */
  agg?: string
  /** 合计行小数位，默认 2 */
  digits?: number
  [key: string]: any
}

/** 明细：自动分页的表 */
export interface PrintItemsSection {
  /** 明细数据字段名，默认 items */
  field?: string
  columns: PrintItemsColumn[]
  /** 每页重印列头，默认 true */
  repeatHeader?: boolean
  /** 每页行数，0=按纸张高度自动估算 */
  rowsPerPage?: number
  /** 行高（mm），默认 8 */
  rowHeight?: number
  /** 明细不够一页时补空行（套打用） */
  fillBlankRows?: boolean
  /** 没有明细时整张表不打印，默认 true */
  emptyWhenNoData?: boolean
  /** 合计行标题，默认「合计」 */
  totalLabel?: string
  /** 是否画边框，默认 true（只有显式 false 才不画） */
  border?: boolean
  [key: string]: any
}

/** 分区模板的五个区 */
export interface PrintTemplateSections {
  pageHeader?: PrintFlowSection
  docHeader?: PrintGridSection
  items?: PrintItemsSection
  summary?: PrintGridSection
  pageFooter?: PrintFlowSection
}

// ═══════════════════════════════════════════════════════════════
// 打印模块 API
// ═══════════════════════════════════════════════════════════════

const PREFIX = '/v2/print'

export const printingApi = {
  // ── 模板管理 ──────────────────────────────────────────

  /**
   * 创建打印模板
   */
  createTemplate(data: PrintTemplateCreateRequest): Promise<ApiResponse<PrintTemplateVO>> {
    return request.post(`${PREFIX}/templates`, data)
  },

  /**
   * 更新打印模板
   */
  // id 是后端 Long 的字符串形态，故用 number | string
  updateTemplate(id: number | string, data: PrintTemplateCreateRequest): Promise<ApiResponse<PrintTemplateVO>> {
    return request.put(`${PREFIX}/templates/${id}`, data)
  },

  /** 下线模板：已发布模板必须先下线才能修改（后端强制） */
  disableTemplate(id: number | string): Promise<ApiResponse<void>> {
    return request.put(`${PREFIX}/templates/${id}/disable`)
  },

  /**
   * 获取模板详情
   */
  getTemplate(id: number | string): Promise<ApiResponse<PrintTemplateVO>> {
    return request.get(`${PREFIX}/templates/${id}`)
  },

  /**
   * 分页查询打印模板
   */
  getTemplates(params: PrintTemplateQuery): Promise<ApiResponse<PageResponse<PrintTemplateVO>>> {
    return request.get(`${PREFIX}/templates`, params)
  },

  /**
   * 该页面可引用的模板字段清单（设计器字段选择用）
   */
  getPageFields(pageCode: string): Promise<ApiResponse<PrintPageFields>> {
    return request.get(`${PREFIX}/documents/${pageCode}/fields`)
  },

  /**
   * 删除打印模板
   */
  deleteTemplate(id: number): Promise<ApiResponse<void>> {
    return request.delete(`${PREFIX}/templates/${id}`)
  },

  /**
   * 发布打印模板
   */
  publishTemplate(id: number | string): Promise<ApiResponse<void>> {
    return request.put(`${PREFIX}/templates/${id}/publish`)
  },

  /**
   * 复制打印模板
   */
  copyTemplate(id: number, newName: string): Promise<ApiResponse<PrintTemplateVO>> {
    return request.post(`${PREFIX}/templates/${id}/copy`, { newName })
  },

  /**
   * 预置平台内置模板（幂等）。
   * 租户开通时平台已自动预置；这里用于存量租户补跑或单页面补跑。
   *
   * @param overwrite true = 用内置内容覆盖同名模板（不改发布状态与默认标记）
   * @param pageCode  只处理指定页面，留空表示全量
   */
  seedTemplates(
    overwrite = false,
    pageCode?: string,
  ): Promise<ApiResponse<PrintTemplateSeedReport>> {
    return request.post(`${PREFIX}/templates/seed`, null, {
      params: {
        overwrite,
        ...(pageCode ? { pageCode } : {}),
      },
    })
  },

  /**
   * 内置模板覆盖情况（expected / seeded / missing）
   */
  seedStatus(): Promise<ApiResponse<PrintTemplateSeedStatus[]>> {
    return request.get(`${PREFIX}/templates/seed/status`)
  },

  // ── 模板版本 ──────────────────────────────────────────

  /**
   * 模板版本列表（新到旧）
   */
  getTemplateVersions(id: number | string): Promise<ApiResponse<PrintTemplateVersionVO[]>> {
    return request.get(`${PREFIX}/templates/${id}/versions`)
  },

  /**
   * 模板指定版本详情
   */
  getTemplateVersion(
    id: number | string,
    versionNo: number,
  ): Promise<ApiResponse<PrintTemplateVersionVO>> {
    return request.get(`${PREFIX}/templates/${id}/versions/${versionNo}`)
  },

  /**
   * 手动创建模板快照
   */
  snapshotTemplate(id: number | string): Promise<ApiResponse<PrintTemplateVersionVO>> {
    return request.post(`${PREFIX}/templates/${id}/versions/snapshot`)
  },

  /**
   * 回滚到指定模板版本
   */
  rollbackTemplate(
    id: number | string,
    versionNo: number,
  ): Promise<ApiResponse<PrintTemplateVO>> {
    return request.post(`${PREFIX}/templates/${id}/versions/${versionNo}/rollback`)
  },

  // ── 模板导入导出 ──────────────────────────────────────

  /**
   * 导出模板：单条返回对象，多条返回数组。
   * 导出条件与列表筛选保持一致（后端仅支持 pageCode / scene）。
   */
  exportTemplates(
    pageCode?: string,
    scene?: PrintScene,
  ): Promise<ApiResponse<PrintTemplateExchangeItem | PrintTemplateExchangeItem[]>> {
    return request.get(`${PREFIX}/templates/export`, {
      ...(pageCode ? { pageCode } : {}),
      ...(scene ? { scene } : {}),
    })
  },

  /**
   * 导入模板（JSON 对象或数组）
   *
   * @param strategy skip=重名跳过 / overwrite=覆盖 / rename=改名新建
   */
  importTemplates(
    payload: unknown,
    strategy: PrintTemplateImportStrategy = 'skip',
  ): Promise<ApiResponse<PrintTemplateImportResult>> {
    return request.post(`${PREFIX}/templates/import`, payload, { params: { strategy } })
  },

  // ── 打印审计 ──────────────────────────────────────────

  /**
   * 打印审计分页查询
   */
  getAuditLogs(params: PrintAuditQuery): Promise<ApiResponse<PageResponse<PrintAuditLogVO>>> {
    return request.get(`${PREFIX}/audit`, params)
  },

  // ── 打印链管理 ────────────────────────────────────────

  /**
   * 创建打印链
   */
  createChain(data: PrintChainCreateRequest): Promise<ApiResponse<PrintChainVO>> {
    return request.post(`${PREFIX}/chains`, data)
  },

  /**
   * 更新打印链
   */
  updateChain(id: number, data: PrintChainCreateRequest): Promise<ApiResponse<PrintChainVO>> {
    return request.put(`${PREFIX}/chains/${id}`, data)
  },

  /**
   * 获取打印链详情
   */
  getChain(id: number): Promise<ApiResponse<PrintChainVO>> {
    return request.get(`${PREFIX}/chains/${id}`)
  },

  /**
   * 分页查询打印链
   */
  getChains(params: PrintChainQuery): Promise<ApiResponse<PageResponse<PrintChainVO>>> {
    return request.get(`${PREFIX}/chains`, params)
  },

  /**
   * 删除打印链
   */
  deleteChain(id: number): Promise<ApiResponse<void>> {
    return request.delete(`${PREFIX}/chains/${id}`)
  },

  /**
   * 更新打印链状态（启用/禁用）
   */
  updateChainStatus(id: number, status: string): Promise<ApiResponse<void>> {
    return request.put(`${PREFIX}/chains/${id}/status`, { status })
  },

  // ── 客户端管理 ────────────────────────────────────────

  /**
   * 注册打印客户端
   */
  registerClient(data: PrintClientRegisterRequest): Promise<ApiResponse<PrintClientVO>> {
    return request.post(`${PREFIX}/clients/register`, data)
  },

  /**
   * 获取客户端详情
   */
  getClient(id: number): Promise<ApiResponse<PrintClientVO>> {
    return request.get(`${PREFIX}/clients/${id}`)
  },

  /**
   * 分页查询打印客户端
   */
  getClients(params: PrintClientQuery): Promise<ApiResponse<PageResponse<PrintClientVO>>> {
    return request.get(`${PREFIX}/clients`, params)
  },

  /**
   * 删除打印客户端
   */
  deleteClient(id: number): Promise<ApiResponse<void>> {
    return request.delete(`${PREFIX}/clients/${id}`)
  },

  /**
   * 重置客户端密钥
   */
  resetClientKey(id: number): Promise<ApiResponse<{ authKey: string }>> {
    return request.post(`${PREFIX}/clients/${id}/reset-key`)
  },

  // ── 打印机组 ──────────────────────────────────────────

  getPrinterGroups(params: { pageNum?: number; pageSize?: number; keyword?: string }): Promise<ApiResponse<PageResponse<PrinterGroupVO>>> {
    return request.get(`${PREFIX}/printer-groups`, params)
  },

  getPrinterGroup(id: number): Promise<ApiResponse<PrinterGroupVO>> {
    return request.get(`${PREFIX}/printer-groups/${id}`)
  },

  createPrinterGroup(data: PrinterGroupRequest): Promise<ApiResponse<PrinterGroupVO>> {
    return request.post(`${PREFIX}/printer-groups`, data)
  },

  updatePrinterGroup(id: number, data: PrinterGroupRequest): Promise<ApiResponse<PrinterGroupVO>> {
    return request.put(`${PREFIX}/printer-groups/${id}`, data)
  },

  deletePrinterGroup(id: number): Promise<ApiResponse<void>> {
    return request.delete(`${PREFIX}/printer-groups/${id}`)
  },

  // ── 任务管理 ──────────────────────────────────────────

  /**
   * 执行打印链
   */
  executeChain(data: PrintExecuteRequest): Promise<ApiResponse<PrintTaskVO[]>> {
    return request.post(`${PREFIX}/tasks/by-chain`, data)
  },

  /**
   * 获取任务详情
   */
  getTask(id: number): Promise<ApiResponse<PrintTaskVO>> {
    return request.get(`${PREFIX}/tasks/${id}`)
  },

  /**
   * 分页查询打印任务
   */
  getTasks(params: PrintTaskQuery): Promise<ApiResponse<PageResponse<PrintTaskVO>>> {
    return request.get(`${PREFIX}/tasks`, params)
  },

  /**
   * 取消打印任务
   */
  cancelTask(id: number): Promise<ApiResponse<void>> {
    return request.post(`${PREFIX}/tasks/${id}/cancel`)
  },

  /**
   * 确认截图
   */
  confirmScreenshot(id: number): Promise<ApiResponse<void>> {
    return request.post(`${PREFIX}/tasks/${id}/confirm-screenshot`)
  },

  /**
   * 重试截图（超时后可重新调起手动截图，不重新打印）
   */
  retryScreenshot(id: number): Promise<ApiResponse<void>> {
    return request.post(`${PREFIX}/screenshots/${id}/retry`)
  },

  /**
   * 获取待处理任务队列
   */
  getTaskQueue(): Promise<ApiResponse<PrintTaskVO[]>> {
    return request.get(`${PREFIX}/tasks/queue`)
  },

  // ── 截图管理 ──────────────────────────────────────────

  /**
   * 创建打印截图预览
   */
  createScreenshot(data: ScreenshotCreateRequest): Promise<ApiResponse<ScreenshotVO>> {
    return request.post(`${PREFIX}/screenshots`, data)
  },

  /**
   * 获取截图详情
   */
  getScreenshot(id: number): Promise<ApiResponse<ScreenshotVO>> {
    return request.get(`${PREFIX}/screenshots/${id}`)
  },

  /**
   * 分页查询截图
   */
  getScreenshots(params: ScreenshotQuery): Promise<ApiResponse<PageResponse<ScreenshotVO>>> {
    return request.get(`${PREFIX}/screenshots`, params)
  },

  // ── 格式工具 ──────────────────────────────────────────

  /**
   * 校验格式表达式
   */
  validateFormula(data: FormulaValidateRequest): Promise<ApiResponse<FormulaValidateResult>> {
    return request.post(`${PREFIX}/format/validate-formula`, data)
  },

  /**
   * 渲染打印模板
   */
  renderTemplate(data: TemplateRenderRequest): Promise<ApiResponse<TemplateRenderResult>> {
    return request.post(`${PREFIX}/format/render`, data)
  },

  // ── 单据打印（业务级）──────────────────────────────────
  // 页面只给 pageCode + 单据主键，取数/挑模板/打印设置加工全在后端。
  // 与 renderTemplate 的分工：这个是业务接口，那个是设计器预览/调试用的开发者接口。

  /**
   * 页面已发布模板（「已发布」这个规则由服务端定，前端不再猜 status 取值）
   */
  getDocumentTemplates(pageCode: string, scene?: PrintScene): Promise<ApiResponse<DocumentTemplatesVO>> {
    return request.get(`${PREFIX}/documents/${encodeURIComponent(pageCode)}/templates`,
      scene ? { scene } : undefined)
  },

  /**
   * 设计器预览：当前单据真实数据 + 设计器里的模板正文（未保存草稿也能预览）。
   * 不会记打印审计/次数。
   */
  previewDocument(
    pageCode: string,
    documentId: number | string,
    templateJson: string,
  ): Promise<ApiResponse<{ html: string }>> {
    return request.post(
      `${PREFIX}/documents/${encodeURIComponent(pageCode)}/${documentId}/preview`,
      { templateJson },
    )
  },

  /**
   * 按单据渲染打印内容（后端装配数据，页面无需准备 printData）
   */
  renderDocument(
    pageCode: string,
    documentId: number | string,
    templateId?: number | null,
  ): Promise<ApiResponse<DocumentPrintResultVO>> {
    return request.post(
      `${PREFIX}/documents/${encodeURIComponent(pageCode)}/${documentId}/render`,
      null,
      { params: templateId ? { templateId } : {} },
    )
  },

  /**
   * 批量渲染：列表勾选多张单据时一次取回，服务端逐张走同一渲染链路。
   * 顺序与 documentIds 一致，前端按顺序合并打印。
   */
  renderDocuments(
    pageCode: string,
    documentIds: Array<number | string>,
    templateId?: number | null,
  ): Promise<ApiResponse<{ pageCode: string; count: number; documents: DocumentPrintResultVO[] }>> {
    return request.post(`${PREFIX}/documents/${encodeURIComponent(pageCode)}/batch/render`, {
      documentIds,
      ...(templateId ? { templateId } : {}),
    })
  },

  /**
   * 重打/补打：复用渲染并写审计（份数与打印方式由参数决定）
   */
  reprintDocument(
    pageCode: string,
    documentId: number | string,
    options?: { templateId?: number | null; copies?: number; printMode?: 'LOCAL' | 'REMOTE' },
  ): Promise<ApiResponse<DocumentPrintResultVO>> {
    return request.post(
      `${PREFIX}/documents/${encodeURIComponent(pageCode)}/${documentId}/reprint`,
      null,
      {
        params: {
          ...(options?.templateId ? { templateId: options.templateId } : {}),
          copies: options?.copies && options.copies > 0 ? options.copies : 1,
          printMode: options?.printMode || 'LOCAL',
        },
      },
    )
  },

  /**
   * 单据打印 PDF（存档/下载）。
   * 返回 Blob，调用方自行决定下载或预览。
   */
  renderDocumentPdf(
    pageCode: string,
    documentId: number | string,
    templateId?: number | null,
  ): Promise<Blob> {
    return request.post<any, Blob>(
      `${PREFIX}/documents/${encodeURIComponent(pageCode)}/${documentId}/pdf`,
      null,
      {
        params: templateId ? { templateId } : {},
        responseType: 'blob',
      },
    )
  },

  /**
   * 已注册数据装配器的页面编码（接入检查用）
   */
  getDocumentPageCodes(): Promise<ApiResponse<string[]>> {
    return request.get(`${PREFIX}/documents/page-codes`)
  }
}

export default printingApi
