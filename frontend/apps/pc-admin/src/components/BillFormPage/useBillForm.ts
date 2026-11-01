/**
 * useBillForm — BillFormPage 通用表单逻辑 composable
 *
 * 从 OrderFormPage/useFormLogic 提取，供所有使用 BillFormPage 的单据页面复用。
 * 提供：表单数据管理、下拉选项加载、明细行增删、验证、提交、快捷键。
 */
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import optionsApi, { mapPartyOption } from '@/api/options'
import { generateCodeDemo, generateCodeAsync } from '@/utils/codeGenerator'

// ── 类型 ──

export type BillField = {
  key: string
  label: string
  type: 'select' | 'input' | 'date' | 'number'
  required?: boolean
  optionsRef?: 'customers' | 'suppliers' | 'warehouses' | 'users' | 'products'
  options?: { label: string; value: string | number }[]
}

export interface BillFormApi {
  create: (data: any) => Promise<any>
  update?: (id: number | string, data: any) => Promise<any>
  getById?: (id: number | string) => Promise<any>
}

export interface UseBillFormOptions {
  /** 单据编号前缀（如 'XSDD-', 'PO', 'SH'） */
  billPrefix?: string
  /** CRUD API */
  api: BillFormApi
  /** 提交后跳转路径 */
  redirectPath?: string
  /** 基本信息字段配置（用于初始化和验证） */
  fields?: BillField[]
  /** 显式模式（不指定则从路由推断） */
  mode?: 'create' | 'edit' | 'view'
  /** 需要加载的下拉选项类型（不指定则全部加载） */
  optionTypes?: ('customers' | 'suppliers' | 'warehouses' | 'users' | 'products' | 'partners')[]
  /** 明细行默认字段模板 */
  productDefaults?: Record<string, any>
  /** 基本信息字段变更回调 */
  onFieldChange?: (fieldKey: string, value: any, formData: Record<string, any>) => void
  /** 自定义提交数据转换 */
  transformPayload?: (formData: Record<string, any>, status: number) => any
  /** 后端序号接口路径（传入则异步获取真实序号，否则用随机演示序号） */
  codeApiPath?: string
  /** 保存成功回调（清理dirty标记等） */
  afterSave?: (status: number) => void
  /** 详情加载后回调：页面可在此把嵌套 DTO（order/快照/结算等）映射到表单顶层字段 */
  // 第二个参数为表单响应式对象（内部以 onDetailLoaded?.(data, formData) 调用），页面据此做字段名映射
  onDetailLoaded?: (data: any, formData: Record<string, any>) => void
  /**
   * 只读判定（如「单据已过账/非草稿」）。传入后 composable 会算出 `isLocked` 并：
   *   ① 禁止 doSubmit（页脚按钮的兜底）
   *   ② 禁用 Ctrl+S / Ctrl+Enter 快捷键
   * 页面再把 `isLocked` 传给 BillFormPage 的 `mode='view'`（字段只读 + 隐藏页脚），
   * BillDetailTable 会经由 provide/inject 自动进入只读，无需页面额外接线。
   * 不传 = 永不锁定（新建页/无状态概念的表单）。
   */
  lockWhen?: (formData: Record<string, any>) => boolean
}

// ── 当前活动表单的商品池 ──
// BillDetailTable 内置的「商品选择器」选中商品后，需要把该商品并入**当前表单**的 optionRefs.products，
// 这样页面已有的 handleCellChange（按 productId 从池里带出规格/单位/价格等）才能正常工作。
// 同一时刻页面内至多挂载一个单据表单，故用模块级回调「最近注册者生效」。
let activeProductPoolMerger: ((item: any) => void) | null = null

/** 供 BillDetailTable 调用：把选中的商品并入当前活动表单的商品池 */
export function mergeProductIntoActiveForm(item: any) {
  if (item && activeProductPoolMerger) activeProductPoolMerger(item)
}

// ── Composable ──

export function useBillForm(options: UseBillFormOptions) {
  const {
    billPrefix = 'NO',
    api,
    redirectPath,
    fields = [],
    mode: explicitMode,
    optionTypes,
    productDefaults = {},
    onFieldChange,
    transformPayload,
    codeApiPath,
    afterSave,
    onDetailLoaded,
    lockWhen,
  } = options

  const router = useRouter()
  const route = useRoute()

  // ── 表单数据 ──
  const formData = reactive<Record<string, any>>({
    id: undefined,
    orderNo: '',
    date: '',
    products: [] as any[],
  })

  // 初始化字段默认值
  for (const field of fields) {
    if (!(field.key in formData)) {
      formData[field.key] = field.type === 'number' ? 0 : undefined
    }
  }

  const loadingOptions = ref(false)
  const saving = ref(false)

  // ── 下拉选项 ──
  const optionRefs = reactive<Record<string, any[]>>({
    customers: [],
    suppliers: [],
    warehouses: [],
    users: [],
    products: [],
  })

  const filterOption = (input: string, option: any) => {
    if (!option) return false
    const text = option?.label || option?.name || option?.children?.[0]?.children || ''
    if (!text) return false
    return text.toString().toLowerCase().includes(input.toLowerCase())
  }

  /**
   * 路由上的单据 id：可能是 string[]（通配路由的 params 类型），统一取首个字符串，
   * 避免把数组传给 api.update / loadDetail（它们只接受 number | string）。
   */
  function routeIdParam(): string | undefined {
    const raw = route.params.id || route.query.id
    const id = Array.isArray(raw) ? raw[0] : raw
    // 过滤路由里被拼进来的哨兵值：/form/undefined、/form/null —— 路由参数永远是**字符串**，
    // 不拦的话 "undefined" 是 truthy，会被当成有效 id 去请求 /xxx/undefined 并拿 400
    //（列表页用 `record.id` 拼 URL、而该行没有 id 时就会产生这种链接）。
    // 过滤掉之后按「新增」模式渲染，比发一个必定失败的请求更合理。
    if (id == null || id === '' || id === 'undefined' || id === 'null') return undefined
    return String(id)
  }

  // ── 模式推断 ──
  const effectiveMode = computed(() => {
    if (explicitMode) return explicitMode
    return routeIdParam() ? 'edit' : 'create'
  })

  // ── 单据锁定（已过账/非草稿等）：页面据此进入只读，并兜住提交入口 ──
  const isLocked = computed(() => !!lockWhen?.(formData))

  // ── 单据编号（使用系统级 codeGenerator）──
  async function generateBillNo() {
    if (codeApiPath) {
      formData.orderNo = await generateCodeAsync(billPrefix, codeApiPath)
    } else {
      formData.orderNo = generateCodeDemo(billPrefix)
    }
  }

  // ── 加载下拉选项 ──
  async function loadOptions() {
    loadingOptions.value = true
    const types = optionTypes || ['customers', 'warehouses', 'users', 'products']
    try {
      const loaders: Record<string, () => Promise<any>> = {
        customers: () => optionsApi.getCustomers().catch(() => []),
        suppliers: () => optionsApi.getSuppliers?.().catch(() => []),
        warehouses: () => optionsApi.getWarehouses().catch(() => []),
        users: () => optionsApi.getUsers().catch(() => []),
        products: () => optionsApi.getProducts().catch(() => []),
        // 通用「往来单位」（不区分客户/供应商），供「其他出库单」等页面
        partners: () => optionsApi.getPartners?.().catch(() => []),
      }
      const results = await Promise.all(types.map(t => loaders[t]?.() ?? Promise.resolve([])))
      // 注意：这里是**整体替换**选项池。loadDetail 与 loadOptions 并发，
      // 详情通常先返回并补过池外选项（见 ensureDetailOptions），若在此处直接覆盖会把补的项冲掉，
      // 表现为「明细里池外的商品又变回一串数字」。故替换后再补一次（幂等）。
      types.forEach((t, i) => { optionRefs[t] = results[i] || [] })
      ensureDetailOptions()
    } finally {
      loadingOptions.value = false
    }
  }

  /**
   * 详情回显兜底：下拉选项按分页上限加载，单据引用的往来单位/商品可能不在池内，
   * a-select 找不到对应 label 时会退化成直接显示原始 id（一串数字）。这里按 id 去重补一条最小选项。
   */
  function ensureOption(type: string, id: any, name: any) {
    if (id === undefined || id === null || id === '') return
    const arr = optionRefs[type]
    if (!Array.isArray(arr)) return
    const key = String(id)
    if (arr.some((x: any) => String(x?.id) === key)) return
    arr.push({ id: key, name: name || key, code: '' })
  }

  function ensureDetailOptions() {
    const types = optionTypes || ['customers', 'warehouses', 'users', 'products']
    if (types.includes('customers')) ensureOption('customers', formData.customerId, formData.customerName)
    if (types.includes('suppliers')) ensureOption('suppliers', formData.supplierId, formData.supplierName)
    if (types.includes('warehouses')) ensureOption('warehouses', formData.warehouseId, formData.warehouseName)
    if (types.includes('products')) {
      for (const p of (formData.products || []) as any[]) {
        ensureOption('products', p?.productId, p?.productName || p?.name)
      }
    }
  }

  /**
   * 主数据弹窗（BillFormPage 的 type='master' 字段）选中后调用。
   * 先按统一口径把该条**完整归一化后并入选项池**（页面现有的 onFieldChange 会从池里
   * 取等级/电话/地址/开户行等字段，缺字段会把这些值带成空），再写回 id 并触发 fieldChange。
   */
  function handlePickerSelect(fieldKey: string, record: any) {
    if (!record || !fieldKey) return
    if (fieldKey === 'customerId' || fieldKey === 'supplierId') {
      const type = fieldKey === 'customerId' ? 'customers' : 'suppliers'
      const item = mapPartyOption(record)
      const arr = optionRefs[type]
      const key = String(item.id)
      const hit = arr.findIndex((x: any) => String(x?.id) === key)
      if (hit >= 0) arr.splice(hit, 1, item)
      else arr.push(item)
    }
    formData[fieldKey] = record.id
    handleFieldChange(fieldKey, record.id)
  }

  // ── 编辑模式：加载详情 ──
  // 注意：id 必须原样透传（雪花ID超出 JS Number 安全范围，Number(id) 会精度丢失导致查不到单据）
  async function loadDetail(id: number | string) {
    if (!api.getById) return
    try {
      const data = await api.getById(id)
      if (data) {
        // 展平嵌套主表：{ order: {...}, items: [...] } → order 的标量字段直接落入表单顶层，
        // 便于 onDetailLoaded 钩子做字段名映射（如 orderDate→date、purchaserId→buyerId）
        if (data.order && typeof data.order === 'object') {
          Object.assign(formData, data.order)
        } else {
          Object.assign(formData, data)
        }
        // 兼容后端字段名映射（returnType → returnApplyType 等）
        if (data.returnType !== undefined && formData.returnApplyType === undefined) {
          formData.returnApplyType = data.returnType
        }
        // 兼容后端 approverId → approvedBy 映射
        if (data.approvedBy !== undefined && formData.approverId === undefined) {
          formData.approverId = data.approvedBy
        }
        // 兼容后端单据编号字段（outboundNo/inboundNo/returnNo → orderNo）
        if (formData.orderNo === '' || formData.orderNo === undefined) {
          const billNo = data.outboundNo || data.inboundNo || data.returnNo || data.receiptNo || data.transferNo || ''
          if (billNo) formData.orderNo = billNo
        }
        // 兼容后端返回 items 或 details 字段
        const rawItems = data.items || data.details || []
        if (rawItems.length) {
          formData.products = rawItems.map((d: any, i: number) => ({
            ...d,
            // 标准化后端字段名为前端字段名
            specification: d.specification || d.productSpec || '',
            unit: d.unit || d.productUnit || '',
            quantity: d.quantity ?? d.outboundQuantity ?? d.returnQuantity ?? d.inboundQuantity ?? 0,
            id: d.id || `detail-${i}`,
          }))
        }
        // 页面级 DTO→表单字段映射钩子（嵌套主表/快照/结算/扩展信息）
        onDetailLoaded?.(data, formData)
        // 补全下拉选项，避免回显时名称退化成 id（见 ensureDetailOptions 注释）
        ensureDetailOptions()
      }
    } catch (err: any) {
      message.error('加载详情失败: ' + (err?.message || ''))
    }
  }

  // ── 明细行操作 ──
  function handleAddProduct() {
    formData.products.push({
      id: Date.now().toString() + Math.random().toString(36).slice(2, 6),
      productId: undefined,
      productCode: '',
      productName: '',
      specification: '',
      quantity: 0,
      unit: '',
      unitPrice: 0,
      taxRate: 13,
      remark: '',
      ...productDefaults,
    })
  }

  function handleRemoveProduct(index: number) {
    formData.products.splice(index, 1)
  }

  function handleProductChange(val: number, index: number) {
    const p = optionRefs.products.find((x: any) => x.id === val)
    if (p && formData.products[index]) {
      const row = formData.products[index]
      row.productCode = p.code || ''
      row.productName = p.name || ''
      row.specification = p.specification || ''
      row.unit = p.unit || ''
      row.unitPrice = p.salePrice || p.price || 0
    }
  }

  // ── 字段变更回调 ──
  function handleFieldChange(fieldKey: string, val: any) {
    onFieldChange?.(fieldKey, val, formData)
  }

  // ── 验证 ──
  function validate(): boolean {
    for (const field of fields) {
      if (field.required && !formData[field.key]) {
        message.warning(`请填写${field.label}`)
        return false
      }
    }
    if (formData.products.length === 0) {
      message.warning('请添加明细')
      return false
    }
    return true
  }

  // ── 构建提交数据 ──
  function buildPayload(status: number) {
    if (transformPayload) return transformPayload(formData, status)
    return {
      ...formData,
      status,
      details: formData.products.map((p: any) => ({
        productId: p.productId,
        productCode: p.productCode,
        productName: p.productName,
        specification: p.specification,
        quantity: p.quantity,
        unit: p.unit,
        unitPrice: p.unitPrice,
        amount: (p.quantity || 0) * (p.unitPrice || 0),
        taxRate: p.taxRate,
        taxAmount: (p.quantity || 0) * (p.unitPrice || 0) * (p.taxRate || 0) / 100,
        totalAmount: (p.quantity || 0) * (p.unitPrice || 0) * (1 + (p.taxRate || 0) / 100),
        remark: p.remark,
      })),
    }
  }

  // ── 提交 ──
  async function doSubmit(status: number) {
    if (isLocked.value) {
      message.warning('当前单据状态不允许修改')
      return
    }
    if (!validate()) return
    saving.value = true
    try {
      const payload = buildPayload(status)
      const editId = routeIdParam()
      if (effectiveMode.value === 'edit' && editId && api.update) {
        await api.update(editId, payload)
      } else {
        await api.create(payload)
      }
      message.success(status === 0 ? '保存草稿成功' : '提交成功')
      afterSave?.(status)
      if (redirectPath) router.push(redirectPath)
    } catch (err: any) {
      message.error(err?.message || '操作失败')
    } finally {
      saving.value = false
    }
  }

  function handleSaveDraft() { doSubmit(0) }
  function handleSubmit() { doSubmit(1) }

  // ── 快捷键 ──
  function handleKeydown(e: KeyboardEvent) {
    if (isLocked.value) return
    if ((e.ctrlKey || e.metaKey) && e.key === 's') { e.preventDefault(); handleSaveDraft() }
    if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); handleSubmit() }
  }

  // ── 计算属性 ──
  /**
   * 参与计算的数值：字段级权限会把无权限的单价/税率下发改成 `"**"`，
   * 直接参与 `*` 会得到 NaN，进而把整张单的合计打成 `¥NaN`。
   * 这里按 0 兜底（**不是**把遮蔽值当真实价格算），保证界面与保存流程不崩；
   * 「看不到价格却要按真实价成交」应由后端保存时重新定价，前端拿不到真值。
   */
  const calcNum = (v: unknown): number => {
    const n = Number(v)
    return Number.isFinite(n) ? n : 0
  }
  const totalQuantity = computed(() => formData.products.reduce((s: number, p: any) => s + calcNum(p.quantity), 0))
  const totalAmount = computed(() => formData.products.reduce((s: number, p: any) => s + calcNum(p.quantity) * calcNum(p.unitPrice), 0))
  const totalTaxAmount = computed(() => formData.products.reduce((s: number, p: any) => s + calcNum(p.quantity) * calcNum(p.unitPrice) * calcNum(p.taxRate) / 100, 0))
  const totalWithTax = computed(() => formData.products.reduce((s: number, p: any) => s + calcNum(p.quantity) * calcNum(p.unitPrice) * (1 + calcNum(p.taxRate) / 100), 0))
  const totalWithTaxFormatted = computed(() => `¥${totalWithTax.value.toFixed(2)}`)

  // ── 复制模式：带出既有单据的内容，但作为**新单**保存 ──
  // 源单 id 来自 ?copyFrom=（单据查询页的「复制」按钮）。它只带内容、不带身份：
  // 单据号必须重新取号、状态回草稿、id 清空 —— 否则保存会走 update 覆盖掉原单。
  // 放在这里（而不是各页面）是因为入库/退货/换货等单据表单共用本 composable。
  async function loadCopySource(sourceId: number | string) {
    await loadDetail(sourceId)
    formData.id = undefined
    formData.status = 0
    formData.orderNo = ''
    // 明细行去掉原主键，确保按新增插入而不是更新原单明细
    formData.products = (formData.products || []).map((p: any, i: number) => ({ ...p, id: `detail-${i}` }))
    await generateBillNo()
  }

  // ── 生命周期 ──
  onMounted(() => {
    const editId = routeIdParam()
    const copyFrom = route.query.copyFrom
    // 编辑/查看模式不取新号：generateBillNo 是异步的，会晚于 loadDetail 回来并覆盖真实单号。
    // 复制模式也由 loadCopySource 在载入内容之后重新取号，此处不重复调用（避免两次取号互相覆盖）。
    if (!copyFrom && !(editId && effectiveMode.value === 'edit')) {
      generateBillNo()  // async, fires and forgets
    }
    loadOptions()
    document.addEventListener('keydown', handleKeydown)
    if (copyFrom) {
      loadCopySource(String(copyFrom))
    } else if (editId && effectiveMode.value === 'edit') {
      loadDetail(editId)
    }
  })

  onUnmounted(() => {
    document.removeEventListener('keydown', handleKeydown)
  })

  return {
    formData,
    loadingOptions,
    saving,
    optionRefs,
    filterOption,
    effectiveMode,
    /** 单据是否已锁定（lockWhen 判定）——页面据此传 BillFormPage 的 mode='view' */
    isLocked,
    /** 供页面在同路由 query 变化（?id 切换）时手动重载详情 */
    loadDetail,
    handleAddProduct,
    handleRemoveProduct,
    handleProductChange,
    handleFieldChange,
    /** 主数据弹窗（type='master' 字段）选中回调，页面绑 BillFormPage 的 @picker-select */
    handlePickerSelect,
    handleSaveDraft,
    handleSubmit,
    /** 构建提交数据（供「先落单再走业务动作」的页面复用，如零售单先 create 再 /settle） */
    buildPayload,
    // 计算
    totalQuantity,
    totalAmount,
    totalTaxAmount,
    totalWithTax,
    totalWithTaxFormatted,
  }
}
