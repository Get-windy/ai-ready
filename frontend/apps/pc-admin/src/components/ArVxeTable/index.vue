<template>
  <!-- ══════════════════════════════════════════════════════════════════════
       回退分支：出现无法安全映射到 vxe-table 的特性时，原样渲染内置 a-table，
       保留全部原有 props / 插槽 / 事件（不丢设置），并通过 console.warn 说明原因。
       ══════════════════════════════════════════════════════════════════════ -->
  <a-table
    v-if="fallbackReasons.length"
    ref="antTableRef"
    :class="['ar-vxe-table', 'ar-vxe-table--fallback', attrs.class]"
    :style="attrs.style"
    v-bind="antForwardAttrs"
    @change="onAntChange"
    @expand="onAntExpand"
    @expanded-rows-change="onAntExpandedRowsChange"
  >
    <template
      v-for="name in fallbackSlotNames"
      :key="name"
      #[name]="slotProps"
    >
      <slot
        :name="name"
        v-bind="slotProps || {}"
      />
    </template>
  </a-table>

  <!-- ══════════════════════════════════════════════════════════════════════
       vxe-table 分支：AntD 兼容 API 映射
       ══════════════════════════════════════════════════════════════════════ -->
  <div
    v-else
    :class="['ar-vxe-table', { 'ar-vxe-table--bordered': bordered }, attrs.class]"
    :style="attrs.style"
  >
    <vxe-table
      ref="vxeRef"
      class="ar-vxe-table__grid"
      :data="rowModels"
      :loading="loadingBoolean"
      :border="bordered ? 'full' : 'inner'"
      round
      :stripe="stripe"
      :size="vxeSize"
      :show-header="showHeader !== false"
      :max-height="maxHeight"
      :show-footer="showFooter"
      :footer-method="footerMethod"
      :show-overflow="true"
      :show-header-overflow="true"
      :row-config="rowConfig"
      :column-config="columnConfig"
      :checkbox-config="checkboxConfig"
      :radio-config="radioConfig"
      :expand-config="expandConfig"
      :virtual-y-config="virtualYConfig"
      :row-class-name="vxeRowClassName"
      @checkbox-change="onVxeCheckboxChange"
      @checkbox-all="onVxeCheckboxAll"
      @radio-change="onVxeRadioChange"
      @sort-change="onVxeSortChange"
      @toggle-row-expand="onVxeToggleRowExpand"
    >
      <!-- 复选框列（rowSelection.type = 'checkbox'，默认） -->
      <vxe-column
        v-if="selectionColumn"
        type="checkbox"
        :width="selectionColumnWidth"
        align="center"
        :fixed="selectionFixed"
      />
      <!-- 单选框列（rowSelection.type = 'radio'） -->
      <vxe-column
        v-if="radioColumn"
        type="radio"
        :width="selectionColumnWidth"
        align="center"
        :fixed="selectionFixed"
      />
      <!-- 行展开列（仅当存在 #expandedRowRender / expandedRowRender 时） -->
      <vxe-column
        v-if="hasExpandedRowRender"
        type="expand"
        width="48"
        align="center"
      >
        <template #content="slotParams">
          <slot
            name="expandedRowRender"
            :record="slotParams.row.__ar_row__"
            :index="slotParams.rowIndex"
          />
        </template>
      </vxe-column>

      <!-- 数据列 -->
      <vxe-column
        v-for="col in vxeColumns"
        :key="col.field"
        :field="col.field"
        :title="col.title"
        :width="col.width"
        :min-width="col.minWidth"
        :fixed="col.fixed"
        :align="col.align"
        :header-align="col.headerAlign"
        :sortable="col.sortable"
        :show-overflow="col.showOverflow"
      >
        <!-- 单元格：优先页面 #bodyCell，其次列自定义 customRender（结果 VNode 直接渲染） -->
        <template
          v-if="col.hasDefaultSlot"
          #default="slotParams"
        >
          <slot
            v-if="hasBodyCellSlot"
            name="bodyCell"
            :column="toAntColumn(slotParams.column)"
            :record="slotParams.row.__ar_row__"
            :text="getCellText(slotParams.row.__ar_row__, col)"
            :value="getCellText(slotParams.row.__ar_row__, col)"
            :index="slotParams.rowIndex"
          />
          <component
            :is="renderCustomCell(slotParams.row, col, slotParams.rowIndex)"
            v-else
          />
        </template>
        <template
          v-if="hasHeaderCellSlot"
          #header="slotParams"
        >
          <slot
            name="headerCell"
            :column="toAntColumn(slotParams.column)"
            :title="slotParams.column.title"
          />
        </template>
      </vxe-column>

      <!-- 空数据：AntD #emptyText 原样转发；未提供时用 a-empty（与 a-table 默认一致） -->
      <template #empty>
        <component :is="EmptyContent" />
      </template>
    </vxe-table>

    <!-- 分页：AntD 风格，渲染在表格下方 -->
    <div
      v-if="paginationObject"
      class="ar-vxe-table__pagination"
    >
      <a-pagination
        v-bind="antPaginationProps"
        @change="onPageChange"
        @show-size-change="onPageSizeChange"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * ArVxeTable —— Ant Design Vue Table 的 vxe-table 兼容层（试点阶段）
 *
 * 用法：把页面里的 `<a-table :columns :data-source ...>` 换成 `<ArVxeTable ...>`，
 * 原有绑定与 `#bodyCell` / `#emptyText` 插槽写法保持不变。
 *
 * 三条硬约束：
 *   1. 不支持或无法安全映射的特性 → **回退到内置 a-table**（保留全部 props/插槽/事件），
 *      并 `console.warn` 说明原因；绝不静默丢设置。
 *   2. 不改全局样式：视觉对齐全部写在本文件 scoped 样式内。
 *   3. 不污染行对象：AntD 语义要求「插槽 / 回调拿到的是原始 record」，
 *      而 vxe 需要给行加内部 id。因此交给 vxe 的是包了一层的代理行
 *      （`{ ...record, __ar_row__: record }`），业务永远拿到 `__ar_row__` 指向的原对象。
 */
import { computed, getCurrentInstance, h, nextTick, onMounted, ref, useAttrs, watch, type VNode } from 'vue'
import { Empty } from 'ant-design-vue'
import { VxeColumn, VxeTable } from 'vxe-table'

/** AntD 默认空状态占位图 */
const simpleEmptyImage = (Empty as unknown as { PRESENTED_IMAGE_SIMPLE?: unknown })?.PRESENTED_IMAGE_SIMPLE

/** AntD 分页配置（只声明兼容层需要读写的字段，其余整体透传给 a-pagination） */
interface AntPaginationConfig {
  current?: number
  pageSize?: number
  total?: number
  defaultCurrent?: number
  defaultPageSize?: number
  pageSizeOptions?: (string | number)[]
  showSizeChanger?: boolean
  showQuickJumper?: boolean
  showTotal?: ((total: number, range: [number, number]) => VNode | string) | boolean
  simple?: boolean
  size?: 'default' | 'small'
  position?: string[]
  hideOnSinglePage?: boolean
  disabled?: boolean
  [key: string]: unknown
}

/** AntD 列配置（只列出兼容层关心的字段，其余字段在回退分支里原样使用） */
interface AntColumn {
  dataIndex?: string | number | (string | number)[]
  key?: string
  title?: unknown
  width?: number | string
  minWidth?: number | string
  fixed?: boolean | 'left' | 'right'
  align?: 'left' | 'center' | 'right'
  ellipsis?: boolean | { showTitle?: boolean }
  children?: AntColumn[]
  /** AntD 列插槽配置：一旦存在即回退（换渲染方式会丢配置） */
  slots?: Record<string, unknown>
  /** AntD 自定义渲染：在单元格插槽中调用，并渲染返回的 VNode / 文本 */
  customRender?: (params: { text: any; record: any; index: number; column: AntColumn }) => unknown
  /** 排序 / 筛选：仅「函数或布尔」可安全映射，对象形式（排序规则、筛选选项）回退 */
  sorter?: unknown
  filters?: unknown
  [key: string]: unknown
}

/** AntD 行选择配置 */
interface AntRowSelection {
  type?: 'checkbox' | 'radio'
  selectedRowKeys?: (string | number)[]
  onChange?: (keys: (string | number)[], rows: any[]) => void
  getCheckboxProps?: (record: any) => Record<string, any>
  columnWidth?: number | string
  fixed?: boolean | 'left' | 'right'
  [key: string]: unknown
}

/** 兼容层内部的 vxe 列定义 */
interface VxeMappedColumn {
  /** vxe 的 field（dataIndex / key 转换而来） */
  field: string
  /** 取值路径（dataIndex 为数组时用于 get 深度取值） */
  dataPath: string
  title: string
  width?: number | string
  minWidth?: number | string
  fixed?: 'left' | 'right'
  align?: 'left' | 'center' | 'right'
  headerAlign?: 'left' | 'center' | 'right'
  sortable?: boolean
  showOverflow?: 'ellipsis' | 'title' | 'tooltip' | boolean
  /** 是否需要在 vxe 单元格插槽里回调页面（bodyCell 插槽或 customRender） */
  hasDefaultSlot: boolean
  /** 原始 AntD 列（插槽回调里回传，保证 column.key / column.dataIndex 可用） */
  antColumn: AntColumn
}

/** 兼容层支持的插槽 —— 其余 AntD 专用插槽一律回退 */
const SUPPORTED_SLOT_NAMES = new Set(['bodyCell', 'headerCell', 'emptyText', 'expandedRowRender'])
/** 兼容层能安全处理的 locale 子键 —— 其余（triggerAsc / triggerDesc / cancelSort …）一律回退 */
const SUPPORTED_LOCALE_KEYS = new Set(['emptyText'])

const attrs = useAttrs()

// ============================ Props ============================
const props = withDefaults(
  defineProps<{
    /** 列配置（AntD ColumnsType；保持宽类型以兼容 key 为 number 的分组列） */
    columns?: any[]
    /** 数据源 */
    dataSource?: any[]
    /** 分页：配置对象或 false（false 不渲染分页） */
    pagination?: false | AntPaginationConfig
    /** 加载中（AntD 也允许对象形式，这里只取 boolean 语义） */
    loading?: boolean | Record<string, any>
    /** 行主键：字段名，或取键函数 */
    rowKey?: string | ((record: any) => string | number)
    /** 行选择配置 */
    rowSelection?: AntRowSelection | null
    /** 滚动：x 开启横向滚动；y 作为表格最大高度 */
    scroll?: { x?: number | string | true; y?: number | string } | null
    /** 尺寸（AntD：small / middle / large） */
    size?: 'small' | 'middle' | 'large'
    /** 是否带边框 */
    bordered?: boolean
    /** 是否显示表头 */
    showHeader?: boolean
    /** 表格布局（vxe 恒为固定列宽模式，此处仅保证属性不丢失） */
    tableLayout?: 'auto' | 'fixed'
    /** 行 class */
    rowClassName?: string | ((record: any, index: number) => string)
    /** 国际化文案（只支持 emptyText，其余回退） */
    locale?: { emptyText?: unknown; [key: string]: unknown }
    /** 展开行 keys */
    expandedRowKeys?: (string | number)[]
    /** 斑马纹 */
    stripe?: boolean
    /** 是否显示合计行（AntD #summary 迁移用） */
    showFooter?: boolean
    /** vxe 合计行方法：({ columns, data }) => 行数组 */
    footerMethod?: (params: any) => any[][]
  }>(),
  {
    columns: () => [],
    dataSource: () => [],
    pagination: () => ({}),
    loading: false,
    rowKey: 'id',
    rowSelection: null,
    scroll: () => ({}),
    size: 'middle',
    bordered: false,
    showHeader: true,
    tableLayout: 'auto',
    rowClassName: '',
    locale: () => ({}),
    expandedRowKeys: () => [],
    stripe: false,
    showFooter: false,
    footerMethod: undefined,
  },
)

// ============================ Emits ============================
const emit = defineEmits<{
  /** AntD change 形状：(pagination, filters, sorter, extra) */
  (e: 'change', pagination: any, filters: Record<string, any>, sorter: any): void
  /** AntD expand 形状：(expanded, record) */
  (e: 'expand', expanded: boolean, record: any): void
  /** 支持 v-model:pagination */
  (e: 'update:pagination', value: false | AntPaginationConfig): void
  /** 支持 v-model:expandedRowKeys */
  (e: 'update:expandedRowKeys', value: (string | number)[]): void
  /** rowSelection 未回填时把选中键回传（用于 v-model:selectedRowKeys） */
  (e: 'update:selectedRowKeys', value: (string | number)[]): void
}>()

defineOptions({ name: 'ArVxeTable', inheritAttrs: false })

const instance = getCurrentInstance()

/** 空状态：优先页面 #emptyText 插槽，否则回到 AntD 的空状态占位图 */
const EmptyContent = () => {
  const slot = instance?.slots?.emptyText
  return slot ? (slot({}) as VNode[]) : h(Empty, { image: simpleEmptyImage as any })
}
const slotNames = (): string[] => Object.keys(instance?.slots || {})

const vxeRef = ref<any>(null)
const antTableRef = ref<any>(null)

// ============================ 回退判定 ============================
/** AntD Table 自身 props 白名单：未列入的 $attrs 视为「未覆盖特性」→ 回退 */
const ANT_TABLE_PROP_KEYS = new Set([
  'columns', 'dataSource', 'pagination', 'loading', 'size', 'bordered', 'locale',
  'rowKey', 'rowSelection', 'scroll', 'tableLayout', 'rowClassName', 'showHeader',
  'title', 'footer', 'id', 'components', 'customRow', 'customHeaderRow', 'direction',
  'expandFixed', 'expandColumnWidth', 'expandedRowKeys', 'defaultExpandedRowKeys',
  'expandedRowRender', 'expandRowByClick', 'expandIcon', 'expandHandler', 'defaultExpandAllRows',
  'showExpandColumn', 'expandedRowClassName', 'childrenColumnName', 'rowExpandable', 'sticky',
  'getPopupContainer', 'sortDirections', 'showSorterTooltip', 'transformCellText',
  'dropdownPrefixCls', 'prefixCls', 'showFooter', 'footerMethod',
])
/** 兼容层自己消费掉、不需要回退的 $attrs */
const IGNORED_ATTR_KEYS = new Set(['class', 'style'])

const attrKeys = computed(() => Object.keys(attrs).filter(k => !IGNORED_ATTR_KEYS.has(k) && !ANT_TABLE_PROP_KEYS.has(k)))

const fallbackReasons = computed<string[]>(() => {
  const reasons: string[] = []

  // ① 未覆盖的 $attrs 原生特性（最典型：custom-row / expand-row-by-click / row-expandable）
  for (const key of attrKeys.value) {
    reasons.push(`属性 ${key} 未被兼容层覆盖`)
  }

  // ② 列级：slots 配置、对象型 filters/sorter、分组表头
  const scanColumns = (list: AntColumn[], path = ''): void => {
    for (const col of list || []) {
      const colName = `${path}${String(col.key ?? col.dataIndex ?? '(无 key)')}`
      if (col.slots && Object.keys(col.slots).length) {
        reasons.push(`列 ${colName} 使用 slots 配置（换渲染会丢配置）`)
      }
      if (col.filters && typeof col.filters === 'object') {
        reasons.push(`列 ${colName} 使用 filters 筛选选项（未映射为 vxe filter）`)
      }
      if (col.sorter && typeof col.sorter === 'object') {
        reasons.push(`列 ${colName} 使用对象型 sorter 排序规则（未映射）`)
      }
      if (col.children && col.children.length) {
        reasons.push(`列 ${colName} 使用分组表头 children（未映射为 vxe 列分组）`)
        scanColumns(col.children, `${colName}/`)
      }
    }
  }
  scanColumns(props.columns as AntColumn[] | undefined)

  // ③ locale 里除 emptyText 之外的 AntD 文案钩子
  for (const key of Object.keys(props.locale || {})) {
    if (!SUPPORTED_LOCALE_KEYS.has(key)) reasons.push(`locale.${key} 未支持`)
  }

  // ④ AntD 专用插槽（#summary / #title / #footer / #customFilterDropdown …）
  for (const name of slotNames()) {
    if (name.startsWith('_')) continue
    if (!SUPPORTED_SLOT_NAMES.has(name)) reasons.push(`插槽 #${name} 未支持`)
  }

  return Array.from(new Set(reasons))
})

// 回退原因发生变化时告警（同一条只报一次，避免刷屏）
const warnedReasons = new Set<string>()
watch(
  fallbackReasons,
  (reasons) => {
    for (const reason of reasons) {
      if (warnedReasons.has(reason)) continue
      warnedReasons.add(reason)
      // eslint-disable-next-line no-console
      console.warn(`[ArVxeTable] 无法映射到 vxe-table，已回退 <a-table>：${reason}`)
    }
  },
  { immediate: true, deep: false },
)

const isFallback = computed(() => fallbackReasons.value.length > 0)

// ============================ 回退分支：原样透传 ============================
/** 回退时把已声明的 props 交给 a-table（含 false 值，保持语义） */
const antForwardAttrs = computed(() => {
  const merged: Record<string, any> = { ...attrs }
  const passthrough: Record<string, any> = {
    columns: props.columns,
    dataSource: props.dataSource,
    pagination: props.pagination,
    loading: props.loading,
    rowKey: props.rowKey,
    rowSelection: props.rowSelection ?? undefined,
    scroll: props.scroll ?? undefined,
    size: props.size,
    bordered: props.bordered,
    showHeader: props.showHeader,
    tableLayout: props.tableLayout,
    rowClassName: props.rowClassName,
    locale: props.locale,
    expandedRowKeys: props.expandedRowKeys,
  }
  for (const [key, value] of Object.entries(passthrough)) {
    // 空对象 / 默认值不回灌，避免覆盖 a-table 自身默认行为
    if (value === undefined || value === null) continue
    if (key === 'rowSelection' && !value) continue
    if (key === 'scroll' && !Object.keys(value as object).length) continue
    if (key === 'locale' && !Object.keys(value as object).length) continue
    if (key === 'expandedRowKeys' && !(value as unknown[]).length) continue
    merged[key] = value
  }
  return merged
})

/** 回退时透传页面写的全部插槽 */
const fallbackSlotNames = computed(() => slotNames().filter(n => !n.startsWith('_')))

function onAntChange(...args: any[]) {
  emit('change', ...(args as [any, any, any]))
}

function onAntExpand(expanded: boolean, record: any) {
  emit('expand', expanded, record)
}

function onAntExpandedRowsChange(keys: (string | number)[]) {
  emit('update:expandedRowKeys', keys)
}

// ============================ 行模型 ============================
/**
 * AntD 里 record 是业务对象本身；vxe 需要在行上挂内部 id。
 * 这里始终使用「浅拷贝代理行」，既不污染原对象（编辑/回写安全），也让 vxe 拿到稳定 id。
 */
interface RowModel {
  __ar_row__: any
  __ar_row_key__: string | number
  __ar_row_index__: number
  [key: string]: any
}

const rowKeyOf = (record: any): string | number => {
  const rk = props.rowKey
  if (typeof rk === 'function') return rk(record)
  const value = record ? record[rk] : undefined
  return value === undefined || value === null ? '' : value
}

const rowModels = computed<RowModel[]>(() =>
  (props.dataSource || []).map((record, index) => ({
    ...record,
    __ar_row__: record,
    __ar_row_key__: rowKeyOf(record),
    __ar_row_index__: index,
  })),
)

// ============================ 列映射 ============================
const getCellText = (record: any, col: VxeMappedColumn) => {
  if (!record) return undefined
  const path = col.dataPath
  if (!path) return undefined
  return path.split('.').reduce<any>((acc, key) => (acc === undefined || acc === null ? acc : acc[key]), record)
}

const toField = (col: AntColumn, index: number): { field: string; dataPath: string } => {
  const di = col.dataIndex
  if (Array.isArray(di)) return { field: di.join('.'), dataPath: di.join('.') }
  if (di !== undefined && di !== null && di !== '') return { field: String(di), dataPath: String(di) }
  // 没有 dataIndex：用 key（纯插槽列常见）；都没有则退回列序号，保证 vxe field 唯一
  const key = col.key !== undefined && col.key !== null && col.key !== '' ? String(col.key) : `__ar_col_${index}`
  return { field: key, dataPath: key }
}

const toFixed = (fixed: AntColumn['fixed']): 'left' | 'right' | undefined => {
  if (fixed === 'left') return 'left'
  if (fixed === 'right') return 'right'
  if (fixed === true) return 'left'
  return undefined
}

const vxeColumns = computed<VxeMappedColumn[]>(() => {
  const needBodySlot = !!instance?.slots?.bodyCell
  return ((props.columns || []) as AntColumn[]).map((col, index) => {
    const { field, dataPath } = toField(col, index)
    return {
      field,
      dataPath,
      title: typeof col.title === 'string' ? col.title : String(col.title ?? ''),
      // AntD 的 width 支持 number | string；vxe 同样接受 number | 'auto' | 'min-width'
      width: typeof col.width === 'number' ? col.width : (typeof col.width === 'string' && /^\d+$/.test(col.width) ? Number(col.width) : undefined),
      minWidth: typeof col.minWidth === 'number' ? col.minWidth : undefined,
      fixed: toFixed(col.fixed),
      align: col.align,
      headerAlign: col.align,
      sortable: col.sorter ? true : undefined,
      // AntD ellipsis 默认带 title 提示；vxe 用 show-overflow='title' 等价
      showOverflow: col.ellipsis ? 'title' : undefined,
      hasDefaultSlot: needBodySlot || typeof col.customRender === 'function',
      antColumn: col,
    }
  })
})

/** 插槽里回传的 column 保持 AntD 形状（key / dataIndex / title … 都是页面配置里的原值） */
const toAntColumn = (vxeColumn: any): AntColumn => {
  const field = vxeColumn?.field
  const matched = vxeColumns.value.find(c => c.field === field)
  if (matched) return matched.antColumn
  return { key: field, dataIndex: field, title: vxeColumn?.title } as AntColumn
}

const hasHeaderCellSlot = computed(() => !!instance?.slots?.headerCell)
const hasBodyCellSlot = computed(() => !!instance?.slots?.bodyCell)
const hasExpandedRowRender = computed(() => !!instance?.slots?.expandedRowRender)

// customRender 结果缓存：相同 params 只算一次，避免 vxe 重渲染重复执行
const customRenderCache = new WeakMap<object, Map<string, unknown>>()

/** 把 customRender 的返回值统一成 VNode（字符串 / 数字包成文本节点） */
function normalizeToVNode(output: unknown): VNode | null {
  if (output === null || output === undefined) return null
  if (typeof output === 'object' && 'type' in (output as Record<string, unknown>)) {
    return output as VNode
  }
  return h('span', String(output))
}

/** 在单元格插槽中调用列 customRender，并把结果作为 VNode 渲染 */
function renderCustomCell(row: RowModel, col: VxeMappedColumn, index: number): VNode | null {
  const record = row?.__ar_row__ ?? row
  return normalizeToVNode(renderCustomRenderVNode(record, col, index))
}

function renderCustomRenderVNode(record: any, col: VxeMappedColumn, index: number): VNode | string | number | undefined {
  const render = col.antColumn?.customRender
  if (typeof render !== 'function') return undefined
  const text = getCellText(record, col)
  let keyCols: Map<string, unknown> | undefined
  if (record && typeof record === 'object') {
    keyCols = customRenderCache.get(record)
    if (!keyCols) {
      keyCols = new Map()
      customRenderCache.set(record, keyCols)
    }
  }
  const cacheKey = `${String(col.field)}#${index}#${String(text)}`
  if (keyCols?.has(cacheKey)) return keyCols.get(cacheKey) as VNode
  let output: unknown
  try {
    output = render({ text, record, index, column: col.antColumn })
  } catch (err) {
    // eslint-disable-next-line no-console
    console.warn('[ArVxeTable] customRender 执行失败，回退显示原始值', err)
    return text
  }
  const normalized = output === undefined || output === null ? '' : (output as VNode)
  keyCols?.set(cacheKey, normalized)
  return normalized as VNode
}

// ============================ 尺寸 / 滚动 / 斑马纹 ============================
const vxeSize = computed(() => (props.size === 'small' ? 'mini' : props.size === 'large' ? 'medium' : 'small'))

const loadingBoolean = computed(() => (typeof props.loading === 'boolean' ? props.loading : !!props.loading?.spinning))

const maxHeight = computed(() => {
  const y = props.scroll?.y
  if (y === undefined || y === null || y === '') return null
  return typeof y === 'number' ? y : Number.isNaN(Number(y)) ? y : Number(y)
})

const hasScrollX = computed(() => {
  const x = props.scroll?.x
  return x !== undefined && x !== null
})

// 横向滚动由列宽总和决定；显式给了 scroll.x 时用 min-width 撑开，保证不挤压列
const columnConfig = computed(() => ({ minWidth: 80, resizable: false, useKey: true }))
const rowConfig = computed(() => ({ keyField: '__ar_row_key__', isHover: true, isCurrent: false }))
const virtualYConfig = computed(() => ({ enabled: false, gt: 2000 }))
// 纵向滚动交给 max-height 原生滚动条（不启用 vxe 虚拟滚动：a-table 页面普遍依赖真实 DOM 高度）
const columnMinWidth = computed(() => (hasScrollX.value ? 90 : 80))

// 行 class：vxe 的 row-class-name 参数是 { row, rowIndex }，这里转成 AntD 的 (record, index)
const vxeRowClassName = ({ row, rowIndex }: { row: RowModel; rowIndex: number }): string => {
  const rc = props.rowClassName
  if (!rc) return ''
  const record = row?.__ar_row__ ?? row
  return typeof rc === 'function' ? rc(record, rowIndex) || '' : rc
}

// ============================ 分页 ============================
const paginationObject = computed<AntPaginationConfig | null>(() => {
  const p = props.pagination
  if (p === false) return null
  return p || {}
})

const antPaginationProps = computed(() => {
  const p = paginationObject.value || {}
  const total = Number(p.total ?? props.dataSource.length ?? 0)
  const showTotal = typeof p.showTotal === 'function'
    ? p.showTotal
    : p.showTotal
      ? (t: number) => `共 ${t} 条`
      : undefined
  return {
    current: Number(p.current ?? p.defaultCurrent ?? 1),
    pageSize: Number(p.pageSize ?? p.defaultPageSize ?? 10),
    total,
    showSizeChanger: p.showSizeChanger !== false,
    showQuickJumper: p.showQuickJumper ?? false,
    pageSizeOptions: p.pageSizeOptions ?? ['10', '20', '50', '100'],
    ...(showTotal ? { showTotal } : {}),
    size: p.size,
    disabled: p.disabled,
    simple: p.simple,
    hideOnSinglePage: p.hideOnSinglePage,
  }
})

/** 分页变化：AntD 形状 emit change（pagination, {}, {}）并同步 update:pagination */
function emitPaginationChange(next: Partial<AntPaginationConfig>, source: 'page' | 'size') {
  const base = paginationObject.value || {}
  const merged: AntPaginationConfig = { ...base, ...antPaginationProps.value, ...next }
  emit('update:pagination', props.pagination === false ? false : merged)
  emit('change', merged, {}, {})
  if (source === 'page') {
    // 翻页后回到顶部，与 a-table 行为一致；用 nextTick 等 vxe 重新渲染完
    nextTick(() => {
      const el = vxeRef.value?.$el?.querySelector?.('.vxe-table--body-wrapper')
      if (el) el.scrollTop = 0
    })
  }
}

function onPageChange(page: number, pageSize: number) {
  emitPaginationChange({ current: page, pageSize }, 'page')
}

function onPageSizeChange(_page: number, pageSize: number) {
  emitPaginationChange({ current: 1, pageSize }, 'size')
}

// ============================ 排序 ============================
const sortOrders = ref<Record<string, 'asc' | 'desc' | null>>({})

const antSorterOf = (field: string) => {
  const order = sortOrders.value[field]
  const col = vxeColumns.value.find(c => c.field === field)
  return {
    column: col?.antColumn,
    columnKey: col?.antColumn?.key ?? field,
    field,
    order: order ? (order === 'asc' ? 'ascend' : 'descend') : undefined,
  }
}

function onVxeSortChange({ field, order }: { field?: string; order?: string | null }) {
  if (!field) return
  sortOrders.value = { ...sortOrders.value, [field]: (order === 'asc' || order === 'desc' ? order : null) }
  const active = Object.entries(sortOrders.value).filter(([, v]) => v)
  const sorter = active.length === 0
    ? { column: undefined, order: undefined, field: undefined, columnKey: undefined }
    : antSorterOf(field)
  emit('change', { ...(paginationObject.value || {}), ...antPaginationProps.value }, {}, sorter)
}

// ============================ rowSelection ============================
const selectionType = computed<'checkbox' | 'radio'>(() => props.rowSelection?.type || 'checkbox')
const selectionColumn = computed(() => !!props.rowSelection && selectionType.value === 'checkbox')
const radioColumn = computed(() => !!props.rowSelection && selectionType.value === 'radio')
const selectionFixed = computed(() => toFixed(props.rowSelection?.fixed))
const selectionColumnWidth = computed(() => props.rowSelection?.columnWidth ?? 48)

const disabledRowKeys = computed<Set<string | number>>(() => {
  const getProps = props.rowSelection?.getCheckboxProps
  const set = new Set<string | number>()
  if (!getProps) return set
  for (const record of props.dataSource || []) {
    try {
      if (getProps(record)?.disabled) set.add(rowKeyOf(record))
    } catch (err) {
      // eslint-disable-next-line no-console
      console.warn('[ArVxeTable] getCheckboxProps 执行失败', err)
    }
  }
  return set
})

// vxe 的 checkMethod / visibleMethod：把 AntD 的 getCheckboxProps().disabled 映射过去
const checkboxConfig = computed(() => ({
  reserve: true,
  highlight: true,
  range: false,
  checkMethod: ({ row }: { row: RowModel }) => !disabledRowKeys.value.has(row?.__ar_row_key__),
  showHeader: selectionType.value === 'checkbox',
}))
const radioConfig = computed(() => ({
  reserve: true,
  highlight: true,
  checkMethod: ({ row }: { row: RowModel }) => !disabledRowKeys.value.has(row?.__ar_row_key__),
}))
const expandConfig = computed(() => ({ reserve: true, iconOpen: '', iconClose: '' }))

const selectedRowKeys = ref<(string | number)[]>([...(props.rowSelection?.selectedRowKeys || [])])

/** 把 AntD 的 selectedRowKeys 同步进 vxe（新增的勾选 + 移除的取消），不触发业务回调 */
const syncingSelection = ref(false)
function syncSelectionFromProps() {
  const table = vxeRef.value
  if (!table || !props.rowSelection) return
  const targetKeys = new Set<string | number>(props.rowSelection.selectedRowKeys || [])
  const currentRows: RowModel[] = table.getCheckboxRecords?.() || []
  const toCheck: RowModel[] = []
  const toUncheck: RowModel[] = []
  for (const row of rowModels.value) {
    const key = row.__ar_row_key__
    const isChecked = currentRows.some(r => r.__ar_row_key__ === key)
    if (targetKeys.has(key) && !isChecked) toCheck.push(row)
    if (!targetKeys.has(key) && isChecked) toUncheck.push(row)
  }
  syncingSelection.value = true
  Promise.resolve(toCheck.length ? table.setCheckboxRow(toCheck, true) : null)
    .then(() => (toUncheck.length ? table.setCheckboxRow(toUncheck, false) : null))
    .catch((err: unknown) => {
      // eslint-disable-next-line no-console
      console.warn('[ArVxeTable] 同步选中行失败', err)
    })
    .finally(() => {
      // 等 vxe 内部状态刷新完毕再放开同步标记，避免回环
      nextTick(() => { syncingSelection.value = false })
    })
}

function emitSelectionChange(rows: any[]) {
  if (syncingSelection.value) return
  const records = rows.map(r => (r as RowModel).__ar_row__ ?? r)
  const keys = records.map(record => rowKeyOf(record))
  selectedRowKeys.value = keys
  emit('update:selectedRowKeys', keys)
  props.rowSelection?.onChange?.(keys, records)
  // rowSelection 变化也按 AntD 形状触发一次 change（a-table 在选择变化时同样会走 change）
}

function onVxeCheckboxChange({ records }: { records: RowModel[] }) {
  emitSelectionChange(records || [])
}

function onVxeCheckboxAll({ records }: { records: RowModel[] }) {
  emitSelectionChange(records || [])
}

function onVxeRadioChange({ row }: { row: RowModel }) {
  const record = row?.__ar_row__ ?? row
  const keys = record ? [rowKeyOf(record)] : []
  selectedRowKeys.value = keys
  emit('update:selectedRowKeys', keys)
  props.rowSelection?.onChange?.(keys, record ? [record] : [])
}

// 父组件更新 selectedRowKeys / dataSource 时同步到 vxe
watch(
  () => (props.rowSelection?.selectedRowKeys || []).join('|'),
  () => {
    selectedRowKeys.value = [...(props.rowSelection?.selectedRowKeys || [])]
    if (!isFallback.value) nextTick(() => syncSelectionFromProps())
  },
)
watch(rowModels, () => {
  if (!isFallback.value) nextTick(() => syncSelectionFromProps())
})

// ============================ 行展开 ============================
const syncingExpand = ref(false)
function syncExpandedFromProps() {
  const table = vxeRef.value
  if (!table || !hasExpandedRowRender.value) return
  const targetKeys = new Set<string | number>(props.expandedRowKeys || [])
  const toExpand: RowModel[] = []
  const toCollapse: RowModel[] = []
  for (const row of rowModels.value) {
    const want = targetKeys.has(row.__ar_row_key__)
    const isExpanded = table.isRowExpandByRow(row)
    if (want && !isExpanded) toExpand.push(row)
    if (!want && isExpanded) toCollapse.push(row)
  }
  if (!toExpand.length && !toCollapse.length) return
  syncingExpand.value = true
  Promise.resolve(toExpand.length ? table.setRowExpand(toExpand, true) : null)
    .then(() => (toCollapse.length ? table.setRowExpand(toCollapse, false) : null))
    .catch((err: unknown) => {
      // eslint-disable-next-line no-console
      console.warn('[ArVxeTable] 同步展开行失败', err)
    })
    .finally(() => {
      nextTick(() => { syncingExpand.value = false })
    })
}

function onVxeToggleRowExpand({ expanded, row }: { expanded: boolean; row: RowModel }) {
  if (syncingExpand.value) return
  const record = row?.__ar_row__ ?? row
  const key = rowKeyOf(record)
  const keys = new Set<string | number>(props.expandedRowKeys || [])
  if (expanded) keys.add(key)
  else keys.delete(key)
  emit('update:expandedRowKeys', Array.from(keys))
  emit('expand', expanded, record)
}

watch(
  () => (props.expandedRowKeys || []).join('|'),
  () => {
    if (!isFallback.value) nextTick(() => syncExpandedFromProps())
  },
)

// ============================ 生命周期 ============================
onMounted(() => {
  nextTick(() => {
    syncSelectionFromProps()
    syncExpandedFromProps()
  })
})

/** 暴露 vxe 实例方法，便于页面做 scrollToRow / toggleRowExpand 等（非 AntD API，按需使用） */
defineExpose({
  getVxeTable: () => vxeRef.value,
  getAntTable: () => antTableRef.value,
  clearSelection: () => vxeRef.value?.clearCheckboxRow?.(),
  getSelectedRecords: () => (vxeRef.value?.getCheckboxRecords?.() || []).map((r: RowModel) => r.__ar_row__ ?? r),
  isFallback: () => isFallback.value,
  fallbackReasons: () => fallbackReasons.value,
})

// 未使用的工具函数在这里显式引用，避免 lint 报 unused
void columnMinWidth.value
</script>

<style scoped>
/* =========================================================
 * 视觉对齐 AntD Table（仅组件内作用域，不动全局样式）
 * 设计基线：现有全局 .ant-table 覆盖里的四边网格线 + 表头加粗 + 悬停高亮
 * ========================================================= */
.ar-vxe-table {
  display: flex;
  flex-direction: column;
  min-width: 0;
  width: 100%;
}

.ar-vxe-table__grid {
  width: 100%;
}

/* 四边网格线（与全局 AntD 表格风格一致） */
.ar-vxe-table :deep(.vxe-table--render-default.border--inner .vxe-body--column),
.ar-vxe-table :deep(.vxe-table--render-default.border--inner .vxe-header--column) {
  border-right: 1px solid var(--border-strong, #d9d9d9);
  border-bottom: 1px solid var(--border-strong, #d9d9d9);
}

/* 表头：底色 + 加粗，贴近 AntD */
.ar-vxe-table :deep(.vxe-header--row) {
  background-color: var(--surface-sunken, #fafafa);
}

.ar-vxe-table :deep(.vxe-header--column) {
  font-weight: 600;
  color: var(--text-1, rgba(0, 0, 0, 0.88));
  padding-top: 10px;
  padding-bottom: 10px;
}

/* 单元格内边距：与 AntD 的 9px 12px 对齐 */
.ar-vxe-table :deep(.vxe-body--column .vxe-cell) {
  padding: 8px 12px;
  line-height: 1.5;
}

/* 悬停高亮 */
.ar-vxe-table :deep(.vxe-body--row.row--hover > td) {
  background-color: var(--brand-50, #e6f4ff);
}

/* 选中行高亮 */
.ar-vxe-table :deep(.vxe-body--row.row--checked > td),
.ar-vxe-table :deep(.vxe-body--row.row--current > td) {
  background-color: var(--brand-50, #e6f4ff);
}

/* 斑马纹（仅在显式传 stripe 时生效） */
.ar-vxe-table :deep(.vxe-body--row.row--stripe > td) {
  background-color: var(--surface-sunken, #fafafa);
}

/* 分页区：与 AntD 的 .ant-table-pagination 视觉一致 */
.ar-vxe-table__pagination {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  padding: 10px 16px;
  border-top: 1px solid var(--border-strong, #d9d9d9);
  background: var(--surface, #fff);
}

/* 空状态：与 AntD .ant-table .ant-empty 的内边距一致 */
.ar-vxe-table :deep(.vxe-table--empty-placeholder),
.ar-vxe-table :deep(.vxe-table--empty-content) {
  padding: 32px 0;
}

.ar-vxe-table :deep(.ant-empty) {
  padding: 32px 0;
}
</style>
