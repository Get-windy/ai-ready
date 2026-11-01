<template>
  <div
    ref="containerRef"
    class="vxe-table-list-container"
  >
    <!-- 顶部工具栏 -->
    <div
      v-if="showToolbar"
      class="table-toolbar"
    >
      <div class="toolbar-left">
        <a-space>
          <a-button
            v-if="showAdd && (!addPermission || hasPermission(addPermission))"
            ref="addBtnRef"
            type="primary"
            @click="debounceClick('add', () => emit('add'))"
          >
            <template #icon>
              <PlusOutlined />
            </template>
            {{ addText }}
          </a-button>
          <slot name="toolbar-actions" />
        </a-space>
      </div>
      <div class="toolbar-right">
        <a-space>
          <a-tooltip title="筛选面板 (Ctrl+F)">
            <a-button
              :type="showFilterPanel ? 'primary' : 'default'"
              size="small"
              @click="showFilterPanel = !showFilterPanel"
            >
              <template #icon>
                <FilterOutlined />
              </template>
              筛选
            </a-button>
          </a-tooltip>
          <a-input-search
            v-if="showSearch"
            ref="searchInputRef"
            v-model:value="searchKeyword"
            :placeholder="searchPlaceholder"
            style="width: 200px"
            size="small"
            allow-clear
            @search="handleSearch"
          />
          <a-tooltip title="刷新 (F5)">
            <a-button
              size="small"
              @click="debounceClick('refresh', () => emit('refresh'))"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
            </a-button>
          </a-tooltip>
          <a-tooltip
            v-if="showExport && (!exportPermission || hasPermission(exportPermission))"
            title="导出"
          >
            <a-button
              size="small"
              @click="debounceClick('export', () => emit('export'))"
            >
              <template #icon>
                <ExportOutlined />
              </template>
            </a-button>
          </a-tooltip>
        </a-space>
      </div>
    </div>

    <!-- 筛选面板 -->
    <div
      v-if="showFilterPanel"
      class="filter-panel"
    >
      <a-row :gutter="[12, 12]">
        <a-col
          v-for="filter in filterFields"
          :key="filter.key"
          :span="filter.span || 6"
        >
          <a-form-item
            :label="filter.label"
            :label-col="{ span: 8 }"
            :wrapper-col="{ span: 16 }"
          >
            <a-input
              v-if="filter.type === 'input'"
              v-model:value="filterValues[filter.key]"
              :placeholder="filter.placeholder || '请输入'"
              size="small"
              @change="handleFilterChange"
            />
            <a-select
              v-else-if="filter.type === 'select'"
              v-model:value="filterValues[filter.key]"
              :placeholder="filter.placeholder || '请选择'"
              :options="filter.options"
              size="small"
              allow-clear
              @change="handleFilterChange"
            />
            <a-range-picker
              v-else-if="filter.type === 'dateRange'"
              v-model:value="filterValues[filter.key]"
              size="small"
              style="width: 100%"
              @change="handleFilterChange"
            />
          </a-form-item>
        </a-col>
        <a-col
          :span="6"
          class="filter-actions"
        >
          <a-space>
            <a-button
              type="primary"
              size="small"
              @click="handleFilterSubmit"
            >
              查询
            </a-button>
            <a-button
              size="small"
              @click="handleFilterReset"
            >
              重置
            </a-button>
          </a-space>
        </a-col>
      </a-row>
    </div>

    <!-- 批量操作栏 -->
    <div
      v-if="realSelectedRows.length > 0"
      class="batch-bar"
    >
      <a-space>
        <span class="batch-info">已选择 {{ realSelectedRows.length }} 项</span>
        <a-button
          v-if="showBatchDelete && (!deletePermission || hasPermission(deletePermission))"
          danger
          size="small"
          @click="handleBatchDelete"
        >
          <template #icon>
            <DeleteOutlined />
          </template>
          批量删除
        </a-button>
        <slot
          name="batch-actions"
          :selected-rows="realSelectedRows"
        />
        <a-button
          type="link"
          size="small"
          @click="clearSelection"
        >
          取消选择
        </a-button>
      </a-space>
    </div>

    <!-- vxe-table 表格 -->
    <!--
      ⚠️ 已知问题：VxeTable v4.19.10 在此项目中 :columns 动态 prop 方式无法渲染表头/表体。
          修复方案：必须使用 <vxe-column> 子组件方式。v-bind="col" 可传递所有列定义属性。
    -->
    <vxe-table
      ref="tableRef"
      :data="tableData"
      :loading="loading"
      :height="tableHeight"
      :row-config="{ keyField: rowKey, isHover: true }"
      :cell-config="{ height: 32 }"
      :header-cell-config="{ height: 32 }"
      :checkbox-config="{ highlight: true, range: true, checkMethod: ({ row }) => !row.__empty_row }"
      :sort-config="{ trigger: 'cell', defaultSort: defaultSort as any }"
      :footer-config="{ show: showSummary, footerMethod: footerMethod }"
      :tree-config="treeConfig"
      :scroll-y="{ enabled: !treeConfig, gt: 20 }"
      :scroll-x="{ enabled: true, gt: 10 }"
      border
      auto-resize
      stripe
      show-header-overflow="title"
      show-overflow="title"
      empty-text="暂无数据"
      @checkbox-change="handleCheckboxChange"
      @checkbox-all="handleCheckboxAll"
      @sort-change="handleSortChange"
      @cell-click="handleCellClick"
      @cell-dblclick="handleCellDblClick"
    >
      <!-- 列定义：使用 v-for + v-bind 替代 :columns 动态 prop -->
      <!-- seq列和checkbox列由vxe-table自动渲染，不需要自定义模板 -->
      <vxe-column
        v-for="col in vxeColumns"
        :key="col.field || col.type"
        v-bind="col as any"
      >
        <!-- seq列和checkbox列：不添加自定义模板，让vxe-table自动处理 -->
        <!-- action列：渲染父组件的#action插槽（vxeColumns处理后的action列有slots.default='action_default'） -->
        <template
          v-if="col.slots?.default === 'action_default' || col.type === 'action'"
          #default="{ row, $rowIndex }"
        >
          <!-- 空行显示空白 -->
          <span v-if="row.__empty_row" />
          <slot
            v-else
            name="action"
            :record="row"
            :index="$rowIndex"
          >
            <span />
          </slot>
        </template>
        <!-- 有 slots 属性的列（非action列）：渲染父组件传入的插槽 -->
        <template
          v-else-if="col.type !== 'seq' && col.type !== 'checkbox' && col.slots?.default"
          #default="{ row, $rowIndex }"
        >
          <slot
            :name="col.slots.default"
            :record="row"
            :index="$rowIndex"
          >
            <!-- 空行显示空白，非空行显示默认值 -->
            <span v-if="row.__empty_row" />
            <span v-else>{{ row[col.field] ?? '' }}</span>
          </slot>
        </template>
        <!-- 数据勾选列（非行选择）：只读复选框，避免把 false 直接渲染成文本 -->
        <template
          v-else-if="col.dataCheckbox"
          #default="{ row }"
        >
          <a-checkbox
            :checked="isTruthyFlag(row[col.field])"
            disabled
          />
        </template>
        <!-- 数值列右对齐 + 等宽数字（排除seq、checkbox和action） -->
        <template
          v-else-if="col.type !== 'seq' && col.type !== 'checkbox' && col.type !== 'action' && col.align === 'right'"
          #default="{ row }"
        >
          <!-- 空行显示空白 -->
          <span
            v-if="row.__empty_row"
            class="cell-number"
          />
          <span
            v-else
            class="cell-number"
          >{{ row[col.field] ?? '' }}</span>
        </template>
        <!-- 有formatter的列：使用v-html渲染HTML内容，空行显示空白（排除seq、checkbox和action） -->
        <template
          v-else-if="col.type !== 'seq' && col.type !== 'checkbox' && col.type !== 'action' && col.formatter"
          #default="{ row, column, $rowIndex }"
        >
          <span v-if="row.__empty_row" />
          <span
            v-else
            v-html="formatCellValue(col, row, column, $rowIndex)"
          />
        </template>
        <!-- 赠品列：只读复选框。放在 slot/数值/formatter 之后 ——
             销售费用等页面的「赠品」是金额列（slot= moneyCell），不能被误判成勾选框。 -->
        <template
          v-else-if="isGiftColumnDef(col)"
          #default="{ row }"
        >
          <a-checkbox
            :checked="isTruthyFlag(row[col.field])"
            disabled
          />
        </template>
        <!-- 普通列：空行显示空白（排除seq、checkbox和action） -->
        <template
          v-else-if="col.type !== 'seq' && col.type !== 'checkbox' && col.type !== 'action'"
          #default="{ row }"
        >
          <span v-if="row.__empty_row" />
          <span v-else>{{ row[col.field] ?? '' }}</span>
        </template>
      </vxe-column>

      <!-- 自定义列插槽（兼容外部定义的方式） -->
      <template
        v-for="slotName in customSlotColumns"
        :key="slotName"
        #[slotName]="{ row, $rowIndex }"
      >
        <!-- 空行显示空白 -->
        <span v-if="row.__empty_row" />
        <slot
          v-else
          :name="slotName"
          :record="row"
          :index="$rowIndex"
        >
          <span />
        </slot>
      </template>

      <!-- 全局 bodyCell 插槽（转发到 vxe-table） -->
      <template #[dynamicBodyCellSlot]="{ row, rowIndex, column, columnIndex }">
        <slot
          name="bodyCell"
          :record="row"
          :index="rowIndex"
          :column="column"
          :column-index="columnIndex"
        >
          <span />
        </slot>
      </template>

      <!-- 空状态插槽 -->
      <template #empty>
        <slot name="empty">
          <div class="table-empty">
            <InboxOutlined class="table-empty-icon" />
            <p class="table-empty-text">
              暂无数据
            </p>
            <a-button
              v-if="showAdd"
              type="link"
              size="small"
              class="table-empty-action"
              @click="emit('add')"
            >
              <PlusOutlined /> 立即创建
            </a-button>
          </div>
        </slot>
      </template>
    </vxe-table>

    <!-- 分页 -->
    <div
      v-if="pagination"
      class="table-pagination"
    >
      <StandardPagination
        variant="classic"
        :current="currentPage"
        :page-size="pageSize"
        :total="paginationTotal"
        :page-size-options="[10, 20, 50, 100]"
        @change="handlePageChange"
      />
    </div>
  </div>
</template>

<script lang="ts">
export type { FilterField } from '@/components/TableList/TableList.vue'
</script>

<script setup lang="ts">
import { ref, reactive, computed, watch, onMounted, onUnmounted, nextTick, type PropType } from 'vue'
import { message, Modal } from 'ant-design-vue'

import {
  PlusOutlined,
  DeleteOutlined,
  ReloadOutlined,
  ExportOutlined,
  FilterOutlined,
  InboxOutlined,
} from '@ant-design/icons-vue'
import type { VxeTableInstance, VxeTablePropTypes } from 'vxe-table'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import { isMaskedValue } from '@/utils/money'

// ── 防抖工具 ──────────────────────────────────────────
const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now()
  const last = debounceMap.get(key) || 0
  if (now - last < delay) return
  debounceMap.set(key, now)
  fn()
}

// ========== Props ==========
const props = defineProps({
  columns: { type: Array as PropType<any[]>, required: true },
  dataSource: { type: Array as PropType<any[]>, default: () => [] },
  loading: { type: Boolean, default: false },
  rowKey: { type: String, default: 'id' },
  showToolbar: { type: Boolean, default: true },
  showSearch: { type: Boolean, default: true },
  searchPlaceholder: { type: String, default: '搜索...' },
  showAdd: { type: Boolean, default: true },
  addText: { type: String, default: '新增' },
  showDelete: { type: Boolean, default: false },
  showBatchDelete: { type: Boolean, default: true },
  showExport: { type: Boolean, default: false },
  selectable: { type: Boolean, default: true },
  filterFields: { type: Array as PropType<any[]>, default: () => [] },
  showSummary: { type: Boolean, default: false },
  summaryData: { type: Array as PropType<any[]>, default: undefined },

  // 树形配置（传入对象启用树形渲染，如 { childrenField: 'children', expandAll: false }）
  treeConfig: { type: Object as PropType<{ childrenField?: string; expandAll?: boolean; expandRowKeys?: string[] }>, default: undefined },

  // 分页 — 传入 false 可隐藏分页栏，传入对象则按配置显示
  pagination: {
    type: [Object, Boolean] as PropType<{ current?: number; pageSize?: number; total?: number } | boolean>,
    default: () => ({ current: 1, pageSize: 20, total: 0 })
  },

  // 默认排序
  defaultSort: { type: Object as PropType<{ field: string; order: string }>, default: undefined },

  // 权限标识
  addPermission: { type: String, default: '' },
  deletePermission: { type: String, default: '' },
  exportPermission: { type: String, default: '' },

  // 空行填充（表格数据不足时填充空白行以保持视觉完整）
  minEmptyRows: { type: Number, default: 20 },
})

const emit = defineEmits<{
  'add': []
  'edit': [record: any]
  'view': [record: any]
  'delete': [record: any]
  'batch-delete': [ids: any[]]
  'refresh': []
  'search': [keyword: string]
  'export': []
  'page-change': [page: number, pageSize: number]
  'selection-change': [rows: any[], ids: any[]]
  'sort-change': [field: string, order: string]
  'filter-change': [filters: Record<string, any>]
  'cell-click': [record: any, column: any]
  'cell-dblclick': [record: any, column: any]
}>()

// ========== State ==========
const tableRef = ref<VxeTableInstance>()
const searchInputRef = ref<any>(null)
const addBtnRef = ref<any>(null)
const searchKeyword = ref('')
const showFilterPanel = ref(false)
const selectedRows = ref<any[]>([])
const filterValues = reactive<Record<string, any>>({})

// 过滤掉空行后的真实选中行
const realSelectedRows = computed(() => selectedRows.value.filter(r => !r.__empty_row))

// 分页
const currentPage = ref(props.pagination?.current || 1)
const pageSize = ref(props.pagination?.pageSize || 20)
const paginationTotal = ref(props.pagination?.total || 0)

// 表格高度 — 初始使用视口剩余高度，后续由 ResizeObserver 精确计算
const tableHeight = ref(Math.max(300, typeof window !== 'undefined' ? window.innerHeight - 250 : 400))

// ========== 列转换 ==========
interface VxeColumnDef {
  type?: string
  field?: string
  title?: string
  width?: number | string
  minWidth?: number | string
  sortable?: boolean
  fixed?: string
  align?: string
  /** vxe-table 的 showOverflow 支持 boolean（关/开）或字符串模式（'ellipsis'/'title'/'tooltip'） */
  showOverflow?: boolean | string
  slots?: Record<string, string>
  formatter?: (...args: any[]) => any
  treeNode?: boolean
  [key: string]: any
}

const vxeColumns = computed<VxeColumnDef[]>(() => {
  const cols: VxeColumnDef[] = []

  // 序号列（固定在最左侧）
  cols.push({
    type: 'seq',
    title: '序号',
    width: 60,
    fixed: 'left',
    align: 'center',
  })

  // 选择列
  if (props.selectable) {
    cols.push({
      type: 'checkbox',
      width: 50,
      fixed: 'left',
    })
  }

  // 安全处理列定义
  const columnList = Array.isArray(props.columns) ? props.columns : []
  columnList.forEach((col: any, index: number) => {
    // 确保 field 有值，使用 dataIndex、key 或生成默认值
    const field = col.field || col.dataIndex || col.key || `col_${index}`
    const vxeCol: VxeColumnDef = {
      field,
      title: col.title || '',
      width: col.width || 100,
      minWidth: col.minWidth || 60,
      sortable: col.sortable || false,
      fixed: col.fixed,
      align: col.align || 'left',
      showOverflow: 'title',
      // 保留树形列标记，确保 vxe-table treeConfig 生效
      treeNode: col.treeNode || undefined,
    }

    // 如果列定义中有 formatter 函数，使用它（遮蔽码直接放行，见 formatCellValue 的说明）
    if (col.formatter && typeof col.formatter === 'function') {
      vxeCol.formatter = ({ cellValue, row }: any) => isMaskedValue(cellValue)
        ? String(cellValue)
        : col.formatter({ cellValue, row })
    }

    // 数据勾选列（type:'checkbox' 且不是行选择列）→ 只读复选框
    if (col.type === 'checkbox'
        && !/^(row)?(checkbox|check|select|selection|selected)$/i.test(String(col.key || col.field || ''))) {
      (vxeCol as any).dataCheckbox = true
    }

    // 操作列特殊处理：宽度自适应内容撑开（多按钮不溢出），minWidth 保证最小可容纳
    if (col.type === 'action' || col.key === 'action' || col.dataIndex === 'action' || col.field === '_action') {
      // 操作列：宽度不写死，按内容自适应撑开（多按钮不溢出），minWidth 保证最小可容纳
      vxeCol.width = col.width
      vxeCol.minWidth = col.minWidth || 160
      vxeCol.fixed = col.fixed || 'right'
      vxeCol.showOverflow = false
      // 操作列使用插槽
      vxeCol.slots = { default: 'action_default' }
    }
    // 自定义列插槽 - 支持 slotName 和 slots 两种方式，保留原始插槽名
    else if (col.slotName) {
      vxeCol.slots = { default: col.slotName }
    }
    else if (col.slots && col.slots.default) {
      // 直接保留原始插槽名，不添加前缀
      vxeCol.slots = col.slots
    }

    cols.push(vxeCol)
  })

  return cols
})

// 收集所有自定义列插槽名称 - 支持 slotName 和 slots.default 两种方式
const customSlotColumns = computed(() => {
  const columnList = Array.isArray(props.columns) ? props.columns : []
  const slots = columnList
    .filter((col: any) => {
      // 排除操作列和已经有内部模板处理的列
      const isActionCol = col.type === 'action' || col.key === 'action' || col.dataIndex === 'action' || col.field === '_action'
      if (isActionCol) return false
      // 包含 slotName 或 slots.default 的列
      return col.slotName || (col.slots && col.slots.default)
    })
    .map((col: any) => col.slotName || col.slots?.default)
  // 去重
  return [...new Set(slots)]
})

/** 赠品列识别（field/title 双口径，兼容 gift / isGift / is_gift）。 */
function isGiftColumnDef(col: any): boolean {
  const field = String(col?.field ?? '')
  const title = String(col?.title ?? '').trim()
  return /^(is_?)?gift(_?flag)?$/i.test(field) || title === '赠品' || title === '是否赠品'
}

/** 兼容 true/1/'1'/'true'/'Y' 等布尔写法。 */
function isTruthyFlag(value: any): boolean {
  return value === true || value === 1 || value === '1'
    || value === 'true' || value === 'Y' || value === 'y'
}

// ========== 数据处理 ==========
let _fillerSeq = 0
const _fillerNs = `__vxe_f_${Date.now().toString(36)}_`

const tableData = computed(() => {
  const keyField = props.rowKey || 'id'
  const seen = new Map<string, boolean>()
  const deduped: any[] = []

  for (const item of props.dataSource) {
    const key = item?.[keyField]
    const keyStr = key != null ? String(key) : ''
    if (keyStr && seen.has(keyStr)) {
      console.warn(`[VxeTableList] 检测到重复 rowKey (${keyField}=${keyStr})，已自动去重。请检查数据源是否包含重复 ID。`)
      continue
    }
    if (keyStr) {
      seen.set(keyStr, true)
    }
    deduped.push(item)
  }

  // 空行填充（树形模式下不填充，避免干扰树结构）
  if (!props.treeConfig) {
    const minRows = props.minEmptyRows
    const emptyCount = Math.max(0, minRows - deduped.length)
    for (let i = 0; i < emptyCount; i++) {
      deduped.push({
        [keyField]: `${_fillerNs}${_fillerSeq++}`,
        __empty_row: true,
      })
    }
  }

  return deduped
})

// ========== 单元格格式化 ==========
/**
 * 调用列自带的 formatter 渲染单元格。
 * 字段级权限遮蔽码（"**"）原样返回：页面 formatter 往往做 Number()/toFixed(),
 * 交给它们会把 "**" 变成 NaN / 0.00 / 空，等于把「无权限」显示成「无数据」。
 */
function formatCellValue(col: any, row: any, column: any, rowIndex: number): string {
  const cellValue = row?.[col.field]
  if (isMaskedValue(cellValue)) return String(cellValue)
  return col.formatter({ cellValue, row, $rowIndex: rowIndex, column })
}

// ========== 汇总行 ==========
const footerMethod = computed<VxeTablePropTypes.FooterMethod>(() => {
  if (!props.showSummary || !props.summaryData?.length) return undefined

  return ({ columns, data }: any) => {
    const footerData: any[][] = []
    const row: any[] = []

    columns.forEach((col: any, index: number) => {
      if (col.type === 'checkbox') {
        row.push('')
      } else if (index === (props.selectable ? 1 : 0)) {
        row.push('合计')
      } else {
        // 查找对应的汇总数据（按列标题匹配）
        const summaryItem = props.summaryData?.find((s: any) => s.label === col.title)
        if (summaryItem) {
          if (summaryItem.type === 'currency') {
            // 遮蔽码不能经过 Number().toFixed()，否则合计行显示「¥NaN」
            row.push(isMaskedValue(summaryItem.value)
              ? String(summaryItem.value)
              : `¥${Number(summaryItem.value).toFixed(2)}`)
          } else {
            row.push(summaryItem.value)
          }
        } else {
          row.push('')
        }
      }
    })

    footerData.push(row)
    return footerData
  }
})

// ========== 事件处理 ==========
function handleSearch() {
  emit('search', searchKeyword.value)
}

function handleFilterChange() {
  // 自动触发查询
}

function handleFilterSubmit() {
  emit('filter-change', { ...filterValues })
}

function handleFilterReset() {
  Object.keys(filterValues).forEach(k => {
    filterValues[k] = undefined
  })
  emit('filter-change', {})
}

function handlePageChange(page: number, size: number) {
  currentPage.value = page
  pageSize.value = size
  emit('page-change', page, size)
}

function handleCheckboxChange({ records }: any) {
  const real = records.filter((r: any) => !r.__empty_row)
  selectedRows.value = real
  emit('selection-change', real, real.map(r => r[props.rowKey]))
}

function handleCheckboxAll({ records }: any) {
  const real = records.filter((r: any) => !r.__empty_row)
  selectedRows.value = real
  emit('selection-change', real, real.map(r => r[props.rowKey]))
}

function handleSortChange({ property, order }: any) {
  if (property) {
    emit('sort-change', property, order || '')
  }
}

function handleCellClick({ row, column }: any) {
  if (!row.__empty_row) {
    emit('cell-click', row, column)
  }
}

function handleCellDblClick({ row, column }: any) {
  if (!row.__empty_row) {
    emit('cell-dblclick', row, column)
  }
}

function hasPermission(permission: string): boolean {
  // 如果未传入权限标识，默认允许
  if (!permission) return true
  // 尝试从全局权限列表中检查（需项目已注入 $permissions）
  const app = (window as any).__app?.config?.globalProperties
  if (app?.$permissions) {
    return app.$permissions.includes(permission)
  }
  // 若无权限系统，默认放行
  return true
}

function handleBatchDelete() {
  if (realSelectedRows.value.length === 0) return
  const count = realSelectedRows.value.length
  Modal.confirm({
    title: '确认删除',
    content: `确定要删除选中的 ${count} 项吗？此操作不可撤销。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: () => {
      emit('batch-delete', realSelectedRows.value.map(r => r[props.rowKey]))
      message.success(`已删除 ${count} 项`)
    },
  })
}

function clearSelection() {
  selectedRows.value = []
  tableRef.value?.clearCheckboxRow()
  tableRef.value?.clearCheckboxReserve()
  emit('selection-change', [], [])
}

// ========== 高度计算 ==========
const containerRef = ref<HTMLDivElement | null>(null)
let resizeObserver: ResizeObserver | null = null

function updateTableHeight() {
  // 获取容器元素
  nextTick(() => {
    const container = containerRef.value
    if (!container) {
      tableHeight.value = Math.max(300, window.innerHeight - 300)
      return
    }

    // 计算容器内各固定元素的高度
    const toolbar = container.querySelector('.table-toolbar')
    const filter = container.querySelector('.filter-panel')
    const batch = container.querySelector('.batch-bar')
    const pagination = container.querySelector('.table-pagination')

    let fixedHeight = 0
    if (toolbar) fixedHeight += toolbar.getBoundingClientRect().height
    if (filter) fixedHeight += filter.getBoundingClientRect().height
    if (batch) fixedHeight += batch.getBoundingClientRect().height
    if (pagination) fixedHeight += pagination.getBoundingClientRect().height

    const containerHeight = container.getBoundingClientRect().height
    tableHeight.value = Math.max(200, containerHeight - fixedHeight)
  })
}

// 用于 vxe-table bodyCell 插槽的动态名称（绕过类型检查）
const dynamicBodyCellSlot = 'bodyCell' as any

// ========== 键盘快捷键 ==========
function handleKeydown(e: KeyboardEvent) {
  // Ctrl+F / F3 → 聚焦搜索框
  if ((e.ctrlKey && e.key === 'f') || e.key === 'F3') {
    e.preventDefault()
    if (searchInputRef.value) {
      searchInputRef.value.focus()
    }
    return
  }
  // Ctrl+N → 新增
  if (e.ctrlKey && e.key === 'n') {
    e.preventDefault()
    if (props.showAdd && (!props.addPermission || hasPermission(props.addPermission))) {
      debounceClick('add', () => emit('add'))
    }
    return
  }
  // F5 → 刷新
  if (e.key === 'F5') {
    e.preventDefault()
    debounceClick('refresh', () => emit('refresh'))
    return
  }
}

// ========== 暴露方法 ==========
defineExpose({
  clearSelection,
  selectedRows,
  searchKeyword,
  getTableRef: () => tableRef.value,
  refresh: () => emit('refresh'),
})

// ========== 生命周期 ==========
onMounted(() => {
  updateTableHeight()

  // 使用 ResizeObserver 精确监听容器尺寸变化
  if (containerRef.value) {
    resizeObserver = new ResizeObserver(() => {
      updateTableHeight()
    })
    resizeObserver.observe(containerRef.value)
  }

  // 初始化筛选字段
  props.filterFields.forEach((f: any) => {
    if (!(f.key in filterValues)) {
      filterValues[f.key] = f.defaultValue ?? undefined
    }
  })

  // 键盘快捷键
  document.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  document.removeEventListener('keydown', handleKeydown)
})

// 监听分页变化
watch(() => props.pagination, (p) => {
  if (p) {
    currentPage.value = p.current || 1
    pageSize.value = p.pageSize || 20
    paginationTotal.value = p.total || 0
  }
}, { immediate: true, deep: true })
</script>

<style scoped>
.vxe-table-list-container {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--surface, #fff);
  overflow: hidden;
}

.table-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-default, #e2e8f0);
  flex-shrink: 0;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
}

.filter-panel {
  padding: 16px;
  background: var(--surface-sunken, #f5f7fb);
  border-bottom: 1px solid var(--border-default, #e2e8f0);
  flex-shrink: 0;
}

.filter-actions {
  display: flex;
  align-items: flex-end;
  padding-bottom: 22px;
}

.batch-bar {
  display: flex;
  align-items: center;
  padding: 8px 16px;
  background: var(--brand-50, #eef3ff);
  border-bottom: 1px solid #91d5ff;
  flex-shrink: 0;
}

.batch-info {
  color: var(--brand-500, #2f6bff);
  font-weight: 500;
}

/* 与「商城订单」等页统一走 StandardPagination 经典分页栏；
   分页栏自带边框与内边距，这里只保留让位与底色，避免出现双层边框。 */
.table-pagination {
  border-top: 1px solid var(--border-default, #e2e8f0);
  background: var(--surface-sunken, #f5f7fb);
  flex-shrink: 0;
}
.table-pagination :deep(.standard-pagination) {
  border-top: none;
  background: transparent;
  padding: 8px 16px;
}

.table-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 40px 0;
}

.table-empty-icon {
  font-size: 48px;
  color: #d9d9d9;
}

.table-empty-text {
  color: var(--text-3, #64748b);
  margin-top: 12px;
}

.table-empty-action {
  margin-top: 12px;
}

/* ── vxe-table 生产级样式覆盖 ────────────────────── */
:deep(.vxe-table) {
  font-size: 13px;
  line-height: 1.5;
  color: var(--text-1, #0f172a);
}

/* 禁用文本选中（操作区） */
:deep(.vxe-table--body-wrapper),
:deep(.vxe-table--header-wrapper) {
  user-select: none;
}

/* 数据行按需启用选中 */
:deep(.vxe-table--body .vxe-body--row:not(.vxe-body--row--stripe)) .vxe-body--column {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 表头样式：深色边框 + 背景 */
:deep(.vxe-table--header .vxe-header--row) {
  height: 32px !important;
}

:deep(.vxe-table--header .vxe-header--column) {
  background: var(--surface-sunken, #f5f7fb) !important;
  font-weight: 600 !important;
  color: var(--text-1, #0f172a) !important;
  padding: 5px 10px !important;
  height: 32px !important;
  line-height: 22px !important;
  border-top: 1px solid var(--border-default, #e2e8f0) !important;
  border-right: 1px solid var(--border-default, #e2e8f0) !important;
  border-bottom: 2px solid #b0b0b0 !important;
}

:deep(.vxe-table--header .vxe-header--column:first-child) {
  border-left: 1px solid var(--border-default, #e2e8f0) !important;
}

/* 表体单元格：完整网格边框 */
:deep(.vxe-table--body .vxe-body--row) {
  height: 32px;
}

:deep(.vxe-table--body .vxe-body--column) {
  padding: 3px 10px !important;
  border-right: 1px solid var(--border-default, #e2e8f0) !important;
  border-bottom: 1px solid var(--border-default, #e2e8f0) !important;
}

:deep(.vxe-table--body .vxe-body--column:first-child) {
  border-left: 1px solid var(--border-default, #e2e8f0) !important;
}

/* 末行底部边框 */
:deep(.vxe-table--body .vxe-body--row:last-child .vxe-body--column) {
  border-bottom: 1px solid var(--border-default, #e2e8f0) !important;
}

/* 固定列分隔线（2px solid #c0c0c0） */
:deep(.vxe-table--fixed-left-wrapper::after) {
  content: '';
  position: absolute;
  top: 0;
  right: -1px;
  width: 2px;
  height: 100%;
  background: #c0c0c0;
  pointer-events: none;
  z-index: 10;
}

:deep(.vxe-table--fixed-right-wrapper::before) {
  content: '';
  position: absolute;
  top: 0;
  left: -1px;
  width: 2px;
  height: 100%;
  background: #c0c0c0;
  pointer-events: none;
  z-index: 10;
}

/* 固定列表头与表体对齐 */
:deep(.vxe-table--fixed-left-wrapper .vxe-header--column),
:deep(.vxe-table--fixed-right-wrapper .vxe-header--column) {
  border-bottom: 2px solid #b0b0b0 !important;
}

/* 斑马纹行 */
:deep(.vxe-table--body .vxe-body--row--stripe) {
  background: var(--surface-sunken, #f5f7fb);
}

/* 悬停高亮 */
:deep(.vxe-table--body .vxe-body--row--hover) {
  background: var(--brand-50, #eef3ff) !important;
}

/* 选中行 */
:deep(.vxe-table--body .vxe-body--row--checked) {
  background: #bae7ff !important;
}

/* 汇总行 */
:deep(.vxe-table--footer .vxe-footer--column) {
  background: var(--surface-sunken, #f5f7fb) !important;
  font-weight: 600 !important;
  padding: 5px 10px !important;
  border-top: 2px solid #b0b0b0 !important;
  border-right: 1px solid var(--border-default, #e2e8f0) !important;
}

:deep(.vxe-table--footer .vxe-footer--column:first-child) {
  border-left: 1px solid var(--border-default, #e2e8f0) !important;
}

/* 等宽数字（数值列） */
.cell-number {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
</style>