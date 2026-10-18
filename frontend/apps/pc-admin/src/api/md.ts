import request, { type ApiResponse, type PageResponse } from '@/utils/request'

/**
 * 主数据（md 域）API 封装
 * 端点均已与后端 Controller 逐一核对：
 * - 岗位：core-api PositionController        /api/position
 * - 财务账户（支付账户）：erp-finance FinanceAccountController /api/erp/finance/account
 * 仓库（/api/wms/warehouse）复用 @/api/wms/warehouse
 * 部门（/api/department）复用 @/api/department
 * 操作员（/api/user）复用 @/api/user
 * 支付流水/渠道（/api/payment）复用 @/api/payment
 */

// ── 岗位（staff-role） ─────────────────────────────────

/** 岗位信息（与后端 PositionVO 字段一致） */
export interface MdPositionInfo {
  id: number
  positionCode: string
  positionName: string
  categoryId?: number
  categoryName?: string
  deptId?: number
  deptName?: string
  level?: number
  sort?: number
  status: number
  description?: string
  remark?: string
  userCount?: number
  createTime?: string
  updateTime?: string
}

/** 岗位查询参数（与后端 PositionQueryRequest 一致） */
export interface MdPositionQuery {
  positionCode?: string
  positionName?: string
  categoryId?: number
  deptId?: number
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 岗位 API（/api/position） */
export const mdPositionApi = {
  /** 分页查询岗位 */
  getPage(params: MdPositionQuery): Promise<ApiResponse<PageResponse<MdPositionInfo>>> {
    return request.get('/position/page', params)
  },

  /** 获取所有岗位（不分页） */
  getList(params?: Partial<MdPositionQuery>): Promise<ApiResponse<MdPositionInfo[]>> {
    return request.get('/position/list', params)
  },

  /** 创建岗位 */
  create(data: Partial<MdPositionInfo>): Promise<ApiResponse<number>> {
    return request.post('/position', data)
  },

  /** 更新岗位 */
  update(id: number, data: Partial<MdPositionInfo>): Promise<ApiResponse<void>> {
    return request.put(`/position/${id}`, data)
  },

  /** 删除岗位 */
  delete(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/position/${id}`)
  },

  /** 启用/禁用岗位 */
  updateStatus(id: number, status: number): Promise<ApiResponse<void>> {
    return request.put(`/position/${id}/status`, null, { params: { status } })
  }
}

// ── 财务账户 / 支付账户（payment-account） ─────────────

/**
 * 财务账户（与后端 FinanceAccount 实体一致）
 * ⚠️ 全平台账户下拉（提存现 / 费用单 / 收付款 / reconciliation / options.ts）复用 `getList`，
 *    本接口与 `getList` 签名保持兼容，勿删改字段。
 */
export interface FinanceAccountInfo {
  id: number
  accountName: string
  /** 账户类型 1-银行账户 2-现金账户 3-内部账户 4-外部账户 */
  accountType: number
  bankName?: string
  bankAccount?: string
  balance?: number
  /** 期初余额（源系统明细账「此前余额」，账套启用年初） */
  initialBalance?: number
  initialPeriodYear?: number
  /** 对应会计科目编码（如 100201 农业银行一） */
  subjectCode?: string
  /** 状态 0-停用 1-启用 */
  status: number
  currency?: string
  /** 账户等级 1-基本账户 2-一般账户 3-专用账户 */
  accountLevel?: number
  createTime?: string
  updateTime?: string
}

/** 支付账户（= 资金账户，与《银行账户》同源 finance_account 单一口径；后端回包为 BankAccountDTO） */
export type PaymentAccountInfo = BankAccountInfo

/** 支付账户查询参数（与后端 BankAccountQueryDTO 一致） */
export interface PaymentAccountQuery {
  /** 账户名称/科目编号/开户银行/银行账号/助记码/银行简称 模糊匹配 */
  keyword?: string
  accountType?: number
  accountLevel?: number
  currency?: string
  status?: number
  /** 显示停用 1=同时显示停用数据（不传且无 status 时仅启用，与《银行账户》口径一致） */
  showDisabled?: number
  /** 显示层次结构 1=按父子层级树形返回 */
  showTree?: number
  parentId?: number
  pageNum?: number
  pageSize?: number
}

/** 支付账户统计（后端 /statistics 回包） */
export interface PaymentAccountStatistics {
  total: number
  enabled: number
  disabled: number
  totalBalance: number
}

/**
 * 支付账户 API（/api/erp/finance/account，erp-finance FinanceAccountController）
 *
 * 单一口径：账户增删改/启停/编号建议后端复用《银行账户》同一 Service（finance_account），
 * 本页仅做「支付账户」视图的接口编排，不重复实现业务规则。
 */
export const financeAccountApi = {
  /** 查询财务账户列表（不分页；全平台账户下拉专用） */
  getList(params?: { status?: number; accountType?: number }): Promise<ApiResponse<FinanceAccountInfo[]>> {
    return request.get('/erp/finance/account/list', params)
  },

  /** 分页查询支付账户（多条件） */
  page(params: PaymentAccountQuery): Promise<ApiResponse<PageResponse<PaymentAccountInfo>>> {
    return request.get('/erp/finance/account/page', params)
  },

  /** 支付账户详情 */
  detail(id: number): Promise<ApiResponse<PaymentAccountInfo>> {
    return request.get(`/erp/finance/account/${id}`)
  },

  /** 生成下一个账户编号（不传 parentId 为顶级编号） */
  nextCode(parentId?: number): Promise<ApiResponse<string>> {
    return request.get('/erp/finance/account/next-code', parentId ? { parentId } : undefined)
  },

  /** 新增支付账户 */
  create(data: Partial<PaymentAccountInfo>): Promise<ApiResponse<PaymentAccountInfo>> {
    return request.post('/erp/finance/account', data)
  },

  /** 修改支付账户 */
  update(id: number, data: Partial<PaymentAccountInfo>): Promise<ApiResponse<PaymentAccountInfo>> {
    return request.put(`/erp/finance/account/${id}`, data)
  },

  /** 删除支付账户（预置账户 / 有下级 / 余额非 0 后端拒绝） */
  remove(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/erp/finance/account/${id}`)
  },

  /** 启用/停用账户（请求体为状态数字：0-停用 1-启用） */
  updateStatus(id: number, status: number): Promise<ApiResponse<void>> {
    return request.put(`/erp/finance/account/status/${id}`, status)
  },

  /** 余额调整（增量口径：正数增加、负数减少） */
  updateBalance(accountId: number, amount: number): Promise<ApiResponse<void>> {
    return request.put(`/erp/finance/account/balance/${accountId}`, amount)
  },

  /** 查询账户统计（与列表同口径过滤；统计卡片走后端，前端不再本地汇总） */
  getStatistics(params?: PaymentAccountQuery): Promise<ApiResponse<PaymentAccountStatistics>> {
    return request.get('/erp/finance/account/statistics', params)
  },

  /** 导出（后端返回真实 xlsx） */
  export(params: PaymentAccountQuery): Promise<Blob> {
    return request.get('/erp/finance/account/export', { params, responseType: 'blob' })
  }
}

// ── 银行账户（md/bank-account，资料 → 财务账户 → 银行账户） ──

/**
 * 银行账户（= 资金账户，与《支付账户》同源 finance_account 单一口径）
 * 对标 ql361 列：科目编号 / 科目名称 / 账户类型 / 是否用于商城线下转账收款
 */
export interface BankAccountInfo {
  id: number
  /** 科目编号（银行编号） */
  subjectCode?: string
  /** 科目名称（银行全称） */
  accountName: string
  /** 账户类型 1-银行账户 2-现金账户 3-内部账户 4-外部账户 */
  accountType?: number
  bankName?: string
  bankAccount?: string
  /** 户主名 */
  accountHolder?: string
  /** 助记码 */
  easyCode?: string
  /** 银行简称 */
  briefName?: string
  /** 收款码地址 */
  qrcodeUrl?: string
  /** 是否用于商城线下转账收款 0-否 1-是 */
  mallTransferEnabled?: number
  /** 上级账户ID */
  parentId?: number | null
  /** 上级账户名称（详情回显） */
  parentName?: string
  balance?: number
  currency?: string
  accountLevel?: number
  /** 状态 0-停用 1-启用 */
  status?: number
  /** 是否系统预置 0-否 1-是 */
  isSystem?: number
  sortNo?: number
  remark?: string
  /** 层级（根=1，树形缩进用） */
  level?: number
  /** 是否有下级 */
  hasChildren?: boolean
  createTime?: string
  updateTime?: string
}

/** 银行账户查询参数（与后端 BankAccountQueryDTO 一致） */
export interface BankAccountQuery {
  keyword?: string
  accountType?: number
  mallTransferEnabled?: number
  status?: number
  /** 显示停用 1=同时显示停用数据 */
  showDisabled?: number
  /** 显示层次结构 1=按父子层级树形返回 */
  showTree?: number
  parentId?: number
  pageNum?: number
  pageSize?: number
}

/** 银行账户 API（/api/erp/finance/bank-account，erp-finance BankAccountController） */
export const bankAccountApi = {
  /** 分页查询（支持显示停用/显示层次结构） */
  page(params: BankAccountQuery): Promise<ApiResponse<PageResponse<BankAccountInfo>>> {
    return request.get('/erp/finance/bank-account/page', params)
  },

  /** 查询详情 */
  detail(id: number): Promise<ApiResponse<BankAccountInfo>> {
    return request.get(`/erp/finance/bank-account/${id}`)
  },

  /** 上级账户下拉（树形顺序，仅启用） */
  options(): Promise<ApiResponse<BankAccountInfo[]>> {
    return request.get('/erp/finance/bank-account/options')
  },

  /** 生成下一个银行编号 */
  nextCode(parentId?: number): Promise<ApiResponse<string>> {
    return request.get('/erp/finance/bank-account/next-code', parentId ? { parentId } : undefined)
  },

  /** 新增银行账户 */
  create(data: Partial<BankAccountInfo>): Promise<ApiResponse<BankAccountInfo>> {
    return request.post('/erp/finance/bank-account', data)
  },

  /** 修改银行账户 */
  update(id: number, data: Partial<BankAccountInfo>): Promise<ApiResponse<BankAccountInfo>> {
    return request.put(`/erp/finance/bank-account/${id}`, data)
  },

  /** 删除银行账户 */
  remove(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/erp/finance/bank-account/${id}`)
  },

  /** 启用/停用（请求体为状态数字：0-停用 1-启用） */
  updateStatus(id: number, status: number): Promise<ApiResponse<BankAccountInfo>> {
    return request.put(`/erp/finance/bank-account/${id}/status`, status)
  },

  /** 导出（后端返回真实 xlsx） */
  export(params: BankAccountQuery): Promise<Blob> {
    return request.get('/erp/finance/bank-account/export', { params, responseType: 'blob' })
  }
}

// ── 线路（md/route，资料 → 配送管理 → 线路） ──

/**
 * 线路主数据（= 配送线路档案，后端 erp_route）
 * 对标 ql361 列：线路编号 / 线路名称 / 线路类型(自配·物流) / 物流公司 / 配送区域 / 备注
 * ⚠️ 与《配送路线单》执行单据（@/api/dms/route 的 deliveryRouteApi）严格区分
 */
export interface MdRouteArea {
  id?: number
  routeId?: number
  /** 配送区域类型 PROVINCE-省 CITY-市 DISTRICT-区县 */
  areaType?: string
  /** 配送区域编码（行政区划编码） */
  areaCode?: string
  areaName?: string
  sortNo?: number
}

export interface MdRouteInfo {
  id: number
  routeCode: string
  routeName: string
  /** 线路类型-自配 0-否 1-是 */
  routeSelf?: number
  /** 线路类型-物流 0-否 1-是 */
  routeLogistics?: number
  expressName?: string
  /** ENABLED-已启用 DISABLED-已停用 */
  status?: string
  remark?: string
  areas?: MdRouteArea[]
  /** 派生：线路类型文本 */
  routeTypeText?: string
  /** 派生：配送区域文本 */
  areaText?: string
  statusText?: string
  createTime?: string
  updateTime?: string
}

/** 线路查询参数（对标固定查询项） */
export interface MdRouteQuery {
  keyword?: string
  status?: string
  routeType?: string
  showDisabled?: number
  pageNum?: number
  pageSize?: number
}

/** 线路 API（/api/erp/md/route，erp-delivery-route RouteMasterController） */
export const mdRouteApi = {
  /** 分页查询 */
  page(params: MdRouteQuery): Promise<ApiResponse<PageResponse<MdRouteInfo>>> {
    return request.get('/erp/md/route/page', params)
  },

  /** 详情（含配送区域子表） */
  detail(id: number): Promise<ApiResponse<MdRouteInfo>> {
    return request.get(`/erp/md/route/${id}`)
  },

  /** 启用线路下拉（单据「配送线路」引用） */
  options(): Promise<ApiResponse<MdRouteInfo[]>> {
    return request.get('/erp/md/route/options')
  },

  /** 生成下一个线路编号 */
  nextCode(): Promise<ApiResponse<string>> {
    return request.get('/erp/md/route/next-code')
  },

  /** 新增 */
  create(data: Partial<MdRouteInfo>): Promise<ApiResponse<MdRouteInfo>> {
    return request.post('/erp/md/route', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdRouteInfo>): Promise<ApiResponse<MdRouteInfo>> {
    return request.put(`/erp/md/route/${id}`, data)
  },

  /** 删除 */
  remove(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/erp/md/route/${id}`)
  },

  /** 启用/停用（ENABLED / DISABLED） */
  updateStatus(id: number, status: string): Promise<ApiResponse<MdRouteInfo>> {
    return request.put(`/erp/md/route/${id}/status`, { status })
  },

  /** 批量启用/停用 */
  batchStatus(ids: number[], status: string): Promise<ApiResponse<number>> {
    return request.post('/erp/md/route/batch-status', { ids, status })
  },

  /** 导出（后端返回真实 xlsx） */
  export(params: MdRouteQuery): Promise<Blob> {
    return request.get('/erp/md/route/export', { params, responseType: 'blob' })
  }
}

// ── 其他收入（md/other-income，资料 → 财务账户 → 其他收入） ──

/** 其他收入 = 收入类会计科目视图（subject_type=5 损益类 且 direction=2 贷方），非独立字典表 */
export interface MdOtherIncomeInfo {
  id: number
  subjectCode: string
  subjectName: string
  mnemonicCode?: string
  fullName?: string
  auxiliaryTypeId?: number | null
  auxiliaryTypeName?: string
  direction?: number
  isEnabled?: boolean
}

export interface MdOtherIncomeQuery {
  pageNum?: number
  pageSize?: number
  keyword?: string
  /** true=含已停用收入科目 */
  includeDisabled?: boolean
}

/** 其他收入 API（/api/erp/md/other-income，erp-finance OtherIncomeSubjectController） */
export const mdOtherIncomeApi = {
  /** 分页查询收入科目 */
  page(params: MdOtherIncomeQuery): Promise<ApiResponse<PageResponse<MdOtherIncomeInfo>>> {
    return request.get('/erp/md/other-income/page', params)
  },

  /** 平铺列表（下拉/导出共用口径） */
  list(params?: MdOtherIncomeQuery): Promise<ApiResponse<MdOtherIncomeInfo[]>> {
    return request.get('/erp/md/other-income/list', params)
  },

  /** 核算项下拉（复用辅助核算类型主数据；方法名与 accountSubjectApi 对齐，供共享编辑器组件调用） */
  getAuxTypes(): Promise<ApiResponse<any[]>> {
    return request.get('/erp/md/other-income/aux-types')
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdOtherIncomeInfo>> {
    return request.get(`/erp/md/other-income/${id}`)
  },

  /** 新增收入 */
  create(data: Partial<MdOtherIncomeInfo>): Promise<ApiResponse<MdOtherIncomeInfo>> {
    return request.post('/erp/md/other-income', data)
  },

  /** 修改收入 */
  update(id: number, data: Partial<MdOtherIncomeInfo>): Promise<ApiResponse<MdOtherIncomeInfo>> {
    return request.put(`/erp/md/other-income/${id}`, data)
  },

  /** 删除收入 */
  remove(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/erp/md/other-income/${id}`)
  },

  /** 启用/停用 */
  toggleEnabled(id: number, enabled: boolean): Promise<ApiResponse<MdOtherIncomeInfo>> {
    return request.put(`/erp/md/other-income/${id}/enable`, null, { params: { enabled } })
  },

  /** 导出（后端返回真实 xlsx） */
  export(params: MdOtherIncomeQuery): Promise<Blob> {
    return request.get('/erp/md/other-income/export', { params, responseType: 'blob' })
  }
}

// ── 费用类型（md/expense-type，资料 → 财务账户 → 费用类型） ──

/**
 * 费用类型 = 费用类会计科目视图（subject_type=5 损益类 且 direction=1 借方），非独立字典表。
 * 对标依据（ql361 实测）：费用类型页与会计科目页调用同一接口
 * `cc.erp.bll.bas.account.getlist`，仅 bastype 不同（费用类型=fee/root=00004）；
 * 行内「修改」打开的编辑器标题为「会计科目」（科目编号/科目名称/助记码/科目全名/核算项/借-贷）。
 * ⚠️ 与《费用单》（finance:expense-doc，erp_expense_doc）严格区分：前者是科目主数据视图，后者是费用单据。
 */
export interface MdExpenseTypeInfo {
  id: number
  subjectCode: string
  subjectName: string
  parentId?: number | null
  /** 上级科目编码（列表展示用） */
  parentCode?: string
  /** 上级科目名称（列表展示用） */
  parentName?: string
  level?: number
  /** 科目分类：固定 5-损益类 */
  subjectType?: number
  /** 借贷方向：固定 1-借方（费用方向） */
  direction?: number
  isLeaf?: boolean
  isEnabled?: boolean
  mnemonicCode?: string
  fullName?: string
  auxiliaryTypeId?: number | null
  auxiliaryTypeName?: string
  remark?: string
  children?: MdExpenseTypeInfo[]
}

/** 费用类型查询参数（对标固定查询项：筛选条件 + 显示停用 + 显示层次结构） */
export interface MdExpenseTypeQuery {
  keyword?: string
  /** true=含已停用费用科目 */
  includeDisabled?: boolean
  /** true=树形（默认），false=平铺 */
  hierarchical?: boolean
}

/** 费用类型 API（/api/erp/md/expense-type，erp-finance ExpenseTypeSubjectController） */
export const mdExpenseTypeApi = {
  /** 费用类科目树（hierarchical=false 时返回平铺列表） */
  tree(params?: MdExpenseTypeQuery): Promise<ApiResponse<MdExpenseTypeInfo[]>> {
    return request.get('/erp/md/expense-type/tree', params)
  },

  /** 平铺列表（下拉/导出共用口径） */
  list(params?: MdExpenseTypeQuery): Promise<ApiResponse<MdExpenseTypeInfo[]>> {
    return request.get('/erp/md/expense-type/list', params)
  },

  /** 核算项下拉（复用辅助核算类型主数据；方法名与 accountSubjectApi 对齐，供共享编辑器组件调用） */
  getAuxTypes(): Promise<ApiResponse<any[]>> {
    return request.get('/erp/md/expense-type/aux-types')
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdExpenseTypeInfo>> {
    return request.get(`/erp/md/expense-type/${id}`)
  },

  /** 新增费用 */
  create(data: Partial<MdExpenseTypeInfo>): Promise<ApiResponse<MdExpenseTypeInfo>> {
    return request.post('/erp/md/expense-type', data)
  },

  /** 修改费用 */
  update(id: number, data: Partial<MdExpenseTypeInfo>): Promise<ApiResponse<MdExpenseTypeInfo>> {
    return request.put(`/erp/md/expense-type/${id}`, data)
  },

  /** 删除费用 */
  remove(id: number): Promise<ApiResponse<void>> {
    return request.delete(`/erp/md/expense-type/${id}`)
  },

  /** 启用/停用 */
  toggleEnabled(id: number, enabled: boolean): Promise<ApiResponse<MdExpenseTypeInfo>> {
    return request.put(`/erp/md/expense-type/${id}/enable`, null, { params: { enabled } })
  },

  /** 导出（后端返回真实 xlsx） */
  export(params: MdExpenseTypeQuery): Promise<Blob> {
    return request.get('/erp/md/expense-type/export', { params, responseType: 'blob' })
  }
}

// ── 基础档案：币种 / 汇率 / 税码 / 成本中心 / 原因码 ─────────────
//
// 后端：erp-partner 的 cn.aiedge.erp.basedata.controller（/api/erp/basedata/*），
// 前端请求路径不带 /api 前缀（与仓内既有封装一致）。
// 返回体统一 ResponseEntity<ApiResponse<T>>，由 request 拦截器解包为 data。
// 分页入参固定 pageNum / pageSize（见 tools/audit-pagination-params.py 口径）。

/** 币种档案（与 BasCurrency 实体字段一致） */
export interface MdCurrencyInfo {
  id: number
  /** ISO 4217 币种编码（如 CNY） */
  code: string
  /** 币种名称（如 人民币） */
  name: string
  /** 货币符号（如 ¥） */
  symbol?: string
  /** 小数位数（金额精度，默认 2） */
  decimalPlaces?: number
  sortOrder?: number
  /** 状态 0-停用 1-启用 */
  status?: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/** 币种查询参数（与 CurrencyController#page 一致） */
export interface MdCurrencyQuery {
  /** 编码/名称模糊匹配 */
  keyword?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 币种 API（/api/erp/basedata/currencies，CurrencyController） */
export const mdCurrencyApi = {
  /** 启用中的币种列表（不分页） */
  list(): Promise<ApiResponse<MdCurrencyInfo[]>> {
    return request.get('/erp/basedata/currencies')
  },

  /** 分页查询（含停用） */
  page(params: MdCurrencyQuery): Promise<ApiResponse<PageResponse<MdCurrencyInfo>>> {
    return request.get('/erp/basedata/currencies/page', params)
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdCurrencyInfo>> {
    return request.get(`/erp/basedata/currencies/${id}`)
  },

  /** 新增 */
  create(data: Partial<MdCurrencyInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/erp/basedata/currencies', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdCurrencyInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/currencies/${id}`, data)
  },

  /** 删除（被汇率引用时后端拒绝，提示改用停用） */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/basedata/currencies/${id}`)
  },

  /** 启用/停用（后端无独立状态端点，走局部 PUT：仅提交 status，MyBatis-Plus 只更新非空字段） */
  updateStatus(id: number, status: number): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/currencies/${id}`, { status })
  }
}

/** 汇率档案（与 BasExchangeRate 实体字段一致；自然键：源币种×目标币种×类型×生效日期） */
export interface MdExchangeRateInfo {
  id: number
  /** 源币种编码 */
  fromCode: string
  /** 目标币种编码 */
  toCode: string
  /** 汇率类型 SPOT-即期 BUY-买入 SELL-卖出 */
  rateType: string
  /** 生效日期 */
  effectiveDate?: string
  /** 汇率值（1 单位源币种 = rate 单位目标币种） */
  rate: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/** 汇率查询参数（与 ExchangeRateController#page 一致） */
export interface MdExchangeRateQuery {
  fromCode?: string
  toCode?: string
  rateType?: string
  /** 生效日期起（含） */
  startDate?: string
  /** 生效日期止（含） */
  endDate?: string
  pageNum?: number
  pageSize?: number
}

/** 汇率 API（/api/erp/basedata/exchange-rates，ExchangeRateController） */
export const mdExchangeRateApi = {
  /** 分页查询 */
  page(params: MdExchangeRateQuery): Promise<ApiResponse<PageResponse<MdExchangeRateInfo>>> {
    return request.get('/erp/basedata/exchange-rates/page', params)
  },

  /** 按日期取汇率（effective_date <= date 的最近一条；date 不传取当天） */
  latest(params: {
    fromCode: string
    toCode: string
    rateType?: string
    date?: string
  }): Promise<ApiResponse<MdExchangeRateInfo>> {
    return request.get('/erp/basedata/exchange-rates/latest', params)
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdExchangeRateInfo>> {
    return request.get(`/erp/basedata/exchange-rates/${id}`)
  },

  /** 新增 */
  create(data: Partial<MdExchangeRateInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/erp/basedata/exchange-rates', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdExchangeRateInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/exchange-rates/${id}`, data)
  },

  /** 删除 */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/basedata/exchange-rates/${id}`)
  }
}

/** 税码档案（与 BasTaxCode 实体字段一致；rate 为百分数 0~100） */
export interface MdTaxCodeInfo {
  id: number
  code: string
  name: string
  /** 税率（百分数 0~100，如 13 表示 13%） */
  rate?: number
  /** 税种 VAT-增值税 CONSUMPTION-消费税 */
  taxType?: string
  /** 方向 INPUT-进项 OUTPUT-销项 */
  direction?: string
  sortOrder?: number
  /** 状态 0-停用 1-启用 */
  status?: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/** 税码查询参数（与 TaxCodeController#page 一致） */
export interface MdTaxCodeQuery {
  keyword?: string
  taxType?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 税码 API（/api/erp/basedata/tax-codes，TaxCodeController） */
export const mdTaxCodeApi = {
  /** 启用中的税码列表（不分页） */
  list(): Promise<ApiResponse<MdTaxCodeInfo[]>> {
    return request.get('/erp/basedata/tax-codes')
  },

  /** 分页查询（含停用） */
  page(params: MdTaxCodeQuery): Promise<ApiResponse<PageResponse<MdTaxCodeInfo>>> {
    return request.get('/erp/basedata/tax-codes/page', params)
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdTaxCodeInfo>> {
    return request.get(`/erp/basedata/tax-codes/${id}`)
  },

  /** 新增 */
  create(data: Partial<MdTaxCodeInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/erp/basedata/tax-codes', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdTaxCodeInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/tax-codes/${id}`, data)
  },

  /** 删除 */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/basedata/tax-codes/${id}`)
  },

  /** 启用/停用（走局部 PUT） */
  updateStatus(id: number, status: number): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/tax-codes/${id}`, { status })
  }
}

/** 成本中心档案（与 BasCostCenter 实体字段一致；树形，parentId 顶层为 0） */
export interface MdCostCenterInfo {
  id: number
  code: string
  name: string
  /** 父节点 id，顶层为 0 */
  parentId?: number | null
  /** 成本中心类型（如 PRODUCTION 生产 / SALES 销售 / ADMIN 管理） */
  centerType?: string
  /** 负责人 */
  manager?: string
  sortOrder?: number
  /** 状态 0-停用 1-启用 */
  status?: number
  remark?: string
  createTime?: string
  updateTime?: string
  /** 树形列表用：子节点 */
  children?: MdCostCenterInfo[]
}

/** 成本中心查询参数（与 CostCenterController#page 一致） */
export interface MdCostCenterQuery {
  keyword?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 成本中心 API（/api/erp/basedata/cost-centers，CostCenterController） */
export const mdCostCenterApi = {
  /** 树形列表（status 不传返回全部） */
  tree(params?: { status?: number }): Promise<ApiResponse<MdCostCenterInfo[]>> {
    return request.get('/erp/basedata/cost-centers/tree', params)
  },

  /** 分页查询（平铺） */
  page(params: MdCostCenterQuery): Promise<ApiResponse<PageResponse<MdCostCenterInfo>>> {
    return request.get('/erp/basedata/cost-centers/page', params)
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdCostCenterInfo>> {
    return request.get(`/erp/basedata/cost-centers/${id}`)
  },

  /** 新增 */
  create(data: Partial<MdCostCenterInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/erp/basedata/cost-centers', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdCostCenterInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/cost-centers/${id}`, data)
  },

  /** 删除（有子节点时后端拒绝） */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/basedata/cost-centers/${id}`)
  },

  /** 启用/停用（走局部 PUT） */
  updateStatus(id: number, status: number): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/cost-centers/${id}`, { status })
  }
}

/** 原因码档案（与 BasReasonCode 实体字段一致） */
export interface MdReasonCodeInfo {
  id: number
  code: string
  name: string
  /** 分类 ADJUST-调整 TAKEOVER-盘盈亏 RETURN-退货 VARIANCE-差异 */
  category?: string
  /** 是否必填说明 0-否 1-是 */
  needRemark?: number
  sortOrder?: number
  /** 状态 0-停用 1-启用 */
  status?: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/** 原因码查询参数（与 ReasonCodeController#page 一致） */
export interface MdReasonCodeQuery {
  keyword?: string
  category?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 原因码 API（/api/erp/basedata/reason-codes，ReasonCodeController） */
export const mdReasonCodeApi = {
  /** 启用中的原因码列表（可按分类过滤） */
  list(params?: { category?: string }): Promise<ApiResponse<MdReasonCodeInfo[]>> {
    return request.get('/erp/basedata/reason-codes', params)
  },

  /** 分页查询（含停用） */
  page(params: MdReasonCodeQuery): Promise<ApiResponse<PageResponse<MdReasonCodeInfo>>> {
    return request.get('/erp/basedata/reason-codes/page', params)
  },

  /** 详情 */
  detail(id: number): Promise<ApiResponse<MdReasonCodeInfo>> {
    return request.get(`/erp/basedata/reason-codes/${id}`)
  },

  /** 新增 */
  create(data: Partial<MdReasonCodeInfo>): Promise<ApiResponse<boolean>> {
    return request.post('/erp/basedata/reason-codes', data)
  },

  /** 修改 */
  update(id: number, data: Partial<MdReasonCodeInfo>): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/reason-codes/${id}`, data)
  },

  /** 删除 */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/basedata/reason-codes/${id}`)
  },

  /** 启用/停用（走局部 PUT） */
  updateStatus(id: number, status: number): Promise<ApiResponse<boolean>> {
    return request.put(`/erp/basedata/reason-codes/${id}`, { status })
  }
}

// ── 价格规则（md/pricing-rule，资料 → 商品管理 → 价格规则，D1-B1 结构化定价规则引擎） ──
//
// 后端：erp-pricing 的 PricingRuleController（/api/erp/pricing/rules/*）。
// 前端请求路径不带 /api 前缀（与仓内既有封装一致）。
// 分页入参固定 pageNum / pageSize（tools/audit-pagination-params.py 口径）。
// 权限码与 V11.618.0 逐字一致：pricing:rule:list / create / update / delete / check。

/** 定价规则主表（与 PricingRule 实体字段一致） */
export interface MdPricingRuleInfo {
  id: number
  tenantId?: number
  /** 规则编码（租户内唯一） */
  code: string
  /** 规则名称 */
  name: string
  /** 业务类型：SALE 销售 / RETAIL 零售 / PURCHASE 采购 */
  bizType?: string
  /** 同级优先级，越大越优先 */
  priority?: number
  /** 生效起始时间（含） */
  effectiveFrom?: string | null
  /** 生效截止时间（含） */
  effectiveTo?: string | null
  /** 命中即短路：1 命中后不再看其它规则 */
  stopOnMatch?: number
  /** 动作类型：FIXED_PRICE / DISCOUNT_RATE / DISCOUNT_AMOUNT / MARKUP / ROUND */
  actionType?: string
  /** 动作参数（固定价金额 / 折扣率百分数 / 直减额 / 加价率百分数 / 取整步长） */
  actionValue?: number | null
  /** 状态：1 启用 / 0 停用 */
  status?: number
  /** 并列兜底排序号，越小越优先 */
  sortNo?: number
  remark?: string
  createTime?: string
  updateTime?: string
}

/** 适用范围（同一规则多行 OR 语义；无行 = 通用） */
export interface MdPricingRuleTarget {
  id?: number
  ruleId?: number
  /** CUSTOMER / CUSTOMER_GRADE / CUSTOMER_GROUP / PRODUCT / PRODUCT_CATEGORY / BRAND / CHANNEL / REGION */
  targetType: string
  /** 范围取值（id 或名称，按类型解释） */
  targetValue: string
}

/** 结构化条件行（同一规则多行 AND 语义；无行 = 无条件） */
export interface MdPricingRuleCondition {
  id?: number
  ruleId?: number
  /** QTY 数量 / AMOUNT 金额 / DATE 业务日期 / WEEKDAY 星期(1=周一) */
  field: string
  /** >= / <= / > / < / = / IN / BETWEEN */
  operator: string
  /** 比较值（IN 为逗号分隔；BETWEEN 为区间下界） */
  value?: string
  /** BETWEEN 区间上界，其它运算符为空 */
  value2?: string
}

/** 规则完整视图（规则头 + 适用范围 + 条件行） */
export interface MdPricingRuleView {
  rule: MdPricingRuleInfo
  targets: MdPricingRuleTarget[]
  conditions: MdPricingRuleCondition[]
}

/** 规则查询参数（与 PricingRuleController#page 一致） */
export interface MdPricingRuleQuery {
  /** 编码/名称模糊匹配 */
  keyword?: string
  bizType?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

/** 规则保存请求体（与 PricingRuleSaveRequest 一致） */
export interface MdPricingRuleSavePayload {
  rule: Partial<MdPricingRuleInfo>
  targets: MdPricingRuleTarget[]
  conditions: MdPricingRuleCondition[]
}

/** 取价预览入参（与 PricingRulePreviewRequest 一致） */
export interface MdPricingRulePreviewQuery {
  productId: number
  customerId?: number
  bizType?: string
  quantity?: number
}

/** 命中链单条（与 PricingRulePreview.Entry 一致） */
export interface MdPricingRulePreviewEntry {
  ruleId?: number
  ruleCode?: string
  ruleName?: string
  actionType?: string
  actionValue?: number | null
  /** 具体度（越大越优先） */
  specificity: number
  priority?: number
  stopOnMatch?: number
  /** 是否在生效期窗口内 */
  windowActive: boolean
  /** 适用范围是否匹配 */
  targetMatched: boolean
  /** 条件是否全部满足 */
  conditionMatched: boolean
  /** 是否构成有效命中 */
  matched: boolean
  price?: number | null
  /** 是否为最终胜出规则 */
  chosen: boolean
  /** 说明文案（为何命中 / 为何被压过） */
  note?: string
}

/** 取价预览结果（命中链，与 PricingRulePreview 一致） */
export interface MdPricingRulePreview {
  bizType?: string
  productId?: number
  customerId?: number
  quantity?: number
  basePrice?: number | null
  finalPrice?: number | null
  chosenRuleId?: number | null
  chosenRuleCode?: string | null
  chosenRuleName?: string | null
  pickStrategy?: string
  note?: string
  entries: MdPricingRulePreviewEntry[]
}

/** 价格规则 API（/api/erp/pricing/rules，erp-pricing PricingRuleController） */
export const pricingRuleApi = {
  /** 分页查询（keyword / bizType / status） */
  page(params: MdPricingRuleQuery): Promise<ApiResponse<PageResponse<MdPricingRuleInfo>>> {
    return request.get('/erp/pricing/rules/page', params)
  },

  /** 批量查询完整视图（列表展示适用范围/条件、编辑回显，一次 IN 取回子表） */
  details(ids: number[]): Promise<ApiResponse<MdPricingRuleView[]>> {
    return request.post('/erp/pricing/rules/details', ids)
  },

  /** 新增 */
  create(data: MdPricingRuleSavePayload): Promise<ApiResponse<number>> {
    return request.post('/erp/pricing/rules', data)
  },

  /** 修改 */
  update(id: number, data: MdPricingRuleSavePayload): Promise<ApiResponse<number>> {
    return request.put(`/erp/pricing/rules/${id}`, data)
  },

  /** 删除 */
  remove(id: number): Promise<ApiResponse<boolean>> {
    return request.delete(`/erp/pricing/rules/${id}`)
  },

  /** 冲突/重叠预检（警告不阻断；返回警告文案列表） */
  conflictCheck(data: MdPricingRuleSavePayload): Promise<ApiResponse<string[]>> {
    return request.post('/erp/pricing/rules/conflict-check', data)
  },

  /** 取价预览（命中链） */
  preview(data: MdPricingRulePreviewQuery): Promise<ApiResponse<MdPricingRulePreview>> {
    return request.post('/erp/pricing/rules/preview', data)
  }
}

export default {
  mdPositionApi,
  financeAccountApi,
  bankAccountApi,
  mdRouteApi,
  mdOtherIncomeApi,
  mdExpenseTypeApi,
  mdCurrencyApi,
  mdExchangeRateApi,
  mdTaxCodeApi,
  mdCostCenterApi,
  mdReasonCodeApi,
  pricingRuleApi
}
