<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <CategoryListLayout
        :show-category-panel="true"
        category-title="商品分类"
        :category-tree-data="categoryTreeData"
        :category-loading="categoryLoading"
        :selected-category-id="selectedCategoryId"
        :category-expanded-keys="expandedKeysTree"
        :show-table-footer="true"
        @category-select="handleCategorySelect"
        @category-expand="(keys: any[]) => (expandedKeysTree = keys)"
      >
        <!-- ═══ 工具栏左侧：查询方案 + 快捷日期 ═══ -->
        <template #toolbar-left>
          <div class="query-scheme-wrap">
            <a-select
              v-model:value="queryScheme"
              style="width: 130px"
              size="small"
              placeholder="--查询方案--"
            >
              <a-select-option value="">--查询方案--</a-select-option>
            </a-select>
            <a-button aria-label="新增" type="link" size="small" style="padding: 0 4px">
              <PlusOutlined />
            </a-button>
          </div>
          <a-space :size="4" class="quick-dates">
            <a-button
              v-for="d in quickDates"
              :key="d.key"
              :type="quickDate === d.key ? 'primary' : 'link'"
              size="small"
              @click="setQuickDate(d.key)"
            >
              {{ d.label }}
            </a-button>
          </a-space>
        </template>

        <!-- ═══ 工具栏右侧 ═══ -->
        <template #toolbar-right>
          <a-space :size="8">
            <a-button
              type="primary"
              :disabled="selectedRows.length === 0"
              style="background: var(--accent-orange-700); border-color: var(--accent-orange-700)"
              @click="handlePurchase"
            >
              <ShoppingCartOutlined /> 采购
            </a-button>
            <a-tooltip title="页面配置">
              <a-button aria-label="设置" size="small" @click="showPageConfig = true">
                <SettingOutlined />
              </a-button>
            </a-tooltip>
            <a-button size="small" @click="fetchData">
              <ReloadOutlined /> 刷新
            </a-button>
            <a-button size="small" @click="handlePrint">
              <PrinterOutlined /> 打印(PDF)
            </a-button>
            <a-button size="small" @click="handleExport">
              <ExportOutlined /> 导出
            </a-button>
          </a-space>
        </template>

        <!-- ═══ 搜索区域 ═══ -->
        <template #search-fields>
          <div class="search-area">
            <div class="search-grid">
              <!-- 日期 -->
              <div v-show="queryFieldVisible('dateRange')" class="search-field-item">
                <a-range-picker
                  v-model:value="dateRange"
                  size="small"
                  style="width: 100%"
                  @change="handleDateRangeChange"
                />
              </div>
              <!-- 商品 -->
              <div v-show="queryFieldVisible('productKeyword')" class="search-field-item">
                <a-input
                  v-model:value="searchParams.productKeyword"
                  placeholder="商品"
                  allow-clear
                  size="small"
                  @press-enter="handleSearch"
                />
              </div>
              <!-- 仓库 -->
              <div v-show="queryFieldVisible('warehouseId')" class="search-field-item">
                <a-select
                  v-model:value="searchParams.warehouseId"
                  placeholder="仓库"
                  allow-clear
                  size="small"
                  :options="warehouseOptions"
                  @change="handleSearch"
                />
              </div>
              <!-- 客户 -->
              <div v-show="queryFieldVisible('customerId')" class="search-field-item">
                <a-select
                  v-model:value="searchParams.customerId"
                  placeholder="客户"
                  allow-clear
                  size="small"
                  show-search
                  :filter-option="filterOption"
                  :options="customerOptions"
                  @change="handleSearch"
                />
              </div>
              <!-- 供应商 -->
              <div v-show="queryFieldVisible('supplierName')" class="search-field-item">
                <a-input
                  v-model:value="searchParams.supplierName"
                  placeholder="供应商"
                  allow-clear
                  size="small"
                  @press-enter="handleSearch"
                />
              </div>
              <!-- 经手人 -->
              <div v-show="queryFieldVisible('salesmanId')" class="search-field-item">
                <a-select
                  v-model:value="searchParams.salesmanId"
                  placeholder="经手人"
                  allow-clear
                  size="small"
                  show-search
                  :filter-option="filterOption"
                  :options="salesmanOptions"
                  @change="handleSearch"
                />
              </div>
              <!-- 单据状态 -->
              <div v-show="queryFieldVisible('orderStatus')" class="search-field-item">
                <div class="search-select-wrap">
                  <span class="search-select-label">单据状态</span>
                  <a-select v-model:value="searchParams.orderStatus" placeholder="全部" allow-clear size="small" @change="handleSearch">
                    <a-select-option value="">全部</a-select-option>
                    <a-select-option :value="2">待发货</a-select-option>
                    <a-select-option :value="3">部分发货</a-select-option>
                    <a-select-option :value="4">发货完成</a-select-option>
                    <a-select-option :value="5">交易完成</a-select-option>
                    <a-select-option :value="6">已取消</a-select-option>
                  </a-select>
                </div>
              </div>
              <!-- 订单来源 -->
              <div v-show="queryFieldVisible('orderSource')" class="search-field-item">
                <div class="search-select-wrap">
                  <span class="search-select-label">订单来源</span>
                  <a-select v-model:value="searchParams.orderSource" placeholder="全部" allow-clear size="small" @change="handleSearch">
                    <a-select-option value="">全部</a-select-option>
                    <a-select-option :value="1">内部销售</a-select-option>
                    <a-select-option :value="2">B2B商城</a-select-option>
                    <a-select-option :value="3">B2C零售</a-select-option>
                    <a-select-option :value="4">H5商城</a-select-option>
                    <a-select-option :value="5">小程序</a-select-option>
                  </a-select>
                </div>
              </div>
              <!-- 缺货数量= -->
              <div v-show="queryFieldVisible('shortageMode')" class="search-field-item">
                <div class="search-select-wrap">
                  <span class="search-select-label">缺货数量=</span>
                  <a-select v-model:value="shortageMode" size="small" @change="handleSearch">
                    <a-select-option :value="1">待发货数量-账面库存</a-select-option>
                    <a-select-option :value="2">待发货数量-未收货数量-账面库存</a-select-option>
                  </a-select>
                </div>
              </div>
              <!-- 查询按钮 + 仅显示缺货商品 -->
              <div class="search-field-item search-action-item">
                <a-button type="primary" size="small" @click="handleSearch">
                  <SearchOutlined /> 查询
                </a-button>
              </div>
              <div v-show="queryFieldVisible('onlyShortage')" class="search-field-item">
                <a-checkbox v-model:checked="onlyShortage" @change="handleSearch">
                  仅显示缺货商品
                </a-checkbox>
              </div>
            </div>
          </div>
        </template>

        <!-- ═══ 数据表格 ═══ -->
        <template #table>
          <BillTableList
            :columns="columns"
            :storage-key="'purchase-shortage-replenish-table-columns'"
            :data-source="tableData"
            :loading="loading"
            :pagination="billPagination"
            :show-toolbar="false"
            :show-search="false"
            :show-add="false"
            :show-export="false"
            :show-batch-delete="false"
            :selectable="true"
            row-key="id"
            @page-change="handlePageChange"
            @selection-change="handleSelectionChange"
          >
            <template #imageCell="{ record }">
              <a-avatar
                shape="square"
                :size="36"
                :src="record.image || undefined"
              >
                <template #icon>
                  <PictureOutlined />
                </template>
              </a-avatar>
            </template>
          </BillTableList>
        </template>

        <!-- ═══ 表格底部：合计 ═══ -->
        <template #table-footer>
          <div class="table-footer">
            <div class="footer-label">合计</div>
            <div class="footer-values">
              <span v-if="summaryData.orderQty">订单数量: {{ summaryData.orderQty }}</span>
              <span v-if="summaryData.amountWithTax">价税合计: {{ summaryData.amountWithTax }}</span>
              <span v-if="summaryData.shippedQty">已发货数量: {{ summaryData.shippedQty }}</span>
              <span v-if="summaryData.unshippedQty">待发货数量: {{ summaryData.unshippedQty }}</span>
              <span v-if="summaryData.inTransitQty">待收货数量: {{ summaryData.inTransitQty }}</span>
              <span>账面库存: {{ summaryData.bookQty }}</span>
              <span class="footer-highlight">缺货数量: {{ summaryData.shortageQty }}</span>
            </div>
          </div>
        </template>
      </CategoryListLayout>
    </PageContainer>

    <!-- ═══ 页面配置弹窗 ═══ -->
    <PageConfigPanel
      :open="showPageConfig"
      :query-fields-config="queryFieldsConfig"
      :function-buttons-config="functionButtonConfig"
      :storage-key="PAGE_CONFIG_STORAGE_KEY"
      @update:open="showPageConfig = $event"
      @change="handlePageConfigChange"
    />

    <!-- 打印：结果集打印（勾选则打勾选，否则打当前这批） -->
    <PrintDialog
      ref="printDialogRef"
      page-code="purchase-shortage-replenish"
      :print-data="printData"
    />
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, h } from 'vue'
import { useRouter } from 'vue-router'
import dayjs, { type Dayjs } from 'dayjs'
import { message } from 'ant-design-vue'
import {
  SearchOutlined, SettingOutlined, PlusOutlined, PrinterOutlined,
  ExportOutlined, ReloadOutlined, ShoppingCartOutlined, PictureOutlined,
} from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import PageConfigPanel from '@/components/PageConfigPanel/index.vue'
import { stockReportApi, type ShortageReplenishItem } from '@/api/analytics'
import PrintDialog from '@/components/PrintDialog/index.vue'
import { useListPrint } from '@/composables/useListPrint'
import { optionsApi } from '@/api/options'
import request from '@/utils/request'

const router = useRouter()
defineOptions({ name: 'PurchaseShortageReplenish' })

const handleError = (e: any) => console.warn('[缺货补货] ErrorBoundary:', e)

// ═══ 状态 ═══
const loading = ref(false)
const tableData = ref<ShortageReplenishItem[]>([])
const showPageConfig = ref(false)
const queryScheme = ref('')
const selectedRows = ref<ShortageReplenishItem[]>([])

// ═══ 分类树 ═══
const categoryLoading = ref(false)
const categoryTreeData = ref<any[]>([])
const expandedKeysTree = ref<(string | number)[]>([])
const selectedCategoryId = ref<string | number>('__all__')

// ═══ 快捷日期 ═══
const quickDate = ref('lastWeek') // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）
const quickDates = [
  { key: 'yesterday', label: '昨日' },
  { key: 'today', label: '今日' },
  { key: 'thisWeek', label: '本周' },
  { key: 'lastWeek', label: '近一周' },
  { key: 'thisMonth', label: '本月' },
  { key: 'lastMonth', label: '上月' },
  { key: 'last3Months', label: '近三月' },
  { key: 'thisYear', label: '本年' },
]
const dateRange = ref<[Dayjs, Dayjs] | null>([dayjs().subtract(6, 'day'), dayjs()]) // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）

// ═══ 搜索参数 ═══
const searchParams = reactive({
  productKeyword: '',
  warehouseId: undefined as number | undefined,
  customerId: undefined as number | undefined,
  supplierName: '',
  salesmanId: undefined as number | undefined,
  orderStatus: '' as number | '',
  orderSource: '' as number | '',
  // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）
  startDate: dayjs().subtract(6, 'day').format('YYYY-MM-DD'),
  endDate: dayjs().format('YYYY-MM-DD'),
})
const shortageMode = ref(1)
const onlyShortage = ref(false)

// ═══ 下拉选项 ═══
const warehouseOptions = ref<{ label: string; value: number }[]>([])
const customerOptions = ref<{ label: string; value: number }[]>([])
const salesmanOptions = ref<{ label: string; value: number }[]>([])

function filterOption(input: string, option: any): boolean {
  return String(option?.label || '').toLowerCase().includes(input.toLowerCase())
}

// ═══ 分页 ═══
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })
const billPagination = computed(() => ({
  current: pagination.current,
  pageSize: pagination.pageSize,
  total: pagination.total,
}))

// ═══ 格式化 ═══
function formatQty(v: any): string {
  if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '0'
  return Number(v).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}
function formatMoney(v: any): string {
  if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '0.00'
  return Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

// ═══ 16列表格 ═══
const columns = [
  { title: '', key: 'rowNo', type: 'rowNo', width: 40, fixed: 'left' },
  { key: 'rowCheck', title: '', type: 'checkbox', width: 40, fixed: 'left' },
  { title: '图片', field: 'image', key: 'image', width: 60, type: 'slot', slotName: 'imageCell' },
  { title: '商品名称', field: 'productName', key: 'productName', width: 180, ellipsis: true },
  { title: '商品货号', field: 'productCode', key: 'productCode', width: 110 },
  { title: '规格', field: 'specification', key: 'specification', width: 100, defaultHidden: true },
  { title: '型号', field: 'model', key: 'model', width: 100, defaultHidden: true },
  { title: '产地', field: 'origin', key: 'origin', width: 100, defaultHidden: true },
  { title: '品牌', field: 'brand', key: 'brand', width: 100, defaultHidden: true },
  { title: '单位', field: 'unit', key: 'unit', width: 70 },
  { title: '订单数量', field: 'orderQty', key: 'orderQty', width: 100, align: 'right', formatter: formatQty },
  { title: '价税合计', field: 'amountWithTax', key: 'amountWithTax', width: 110, align: 'right', formatter: formatMoney },
  { title: '已发货数量', field: 'shippedQty', key: 'shippedQty', width: 100, align: 'right', formatter: formatQty },
  { title: '待发货数量', field: 'unshippedQty', key: 'unshippedQty', width: 100, align: 'right', formatter: formatQty },
  { title: '待收货数量', field: 'inTransitQty', key: 'inTransitQty', width: 100, align: 'right', formatter: formatQty },
  { title: '账面库存', field: 'bookQty', key: 'bookQty', width: 100, align: 'right', formatter: formatQty },
  { title: '缺货数量', field: 'shortageQty', key: 'shortageQty', width: 100, align: 'right', formatter: formatQty },
  { title: '备注', field: 'remark', key: 'remark', width: 140 },
]

// ═══ 页面配置 ═══
const queryFieldsConfig = ref([
  { key: 'dateRange', label: '日期', visible: true },
  { key: 'productKeyword', label: '商品', visible: true },
  { key: 'warehouseId', label: '仓库', visible: true },
  { key: 'customerId', label: '客户', visible: true },
  { key: 'supplierName', label: '供应商', visible: true },
  { key: 'salesmanId', label: '经手人', visible: true },
  { key: 'orderStatus', label: '单据状态', visible: true },
  { key: 'orderSource', label: '订单来源', visible: true },
  { key: 'shortageMode', label: '缺货数量=', visible: true },
  { key: 'onlyShortage', label: '仅显示缺货商品', visible: true },
])

const functionButtonConfig = ref([
  { key: 'purchase', label: '采购', enabled: true },
  { key: 'refresh', label: '刷新', enabled: true },
  { key: 'print', label: '打印(PDF)', enabled: true },
  { key: 'export', label: '导出', enabled: true },
])

/** 页面配置在 localStorage 的键，与上面 PageConfigPanel 的 storage-key 同源（改一处即可） */
const PAGE_CONFIG_STORAGE_KEY = 'purchase-shortage-replenish-page-config'

/** 查询条件是否可见（由页面配置弹窗的「查询条件」页签控制） */
function queryFieldVisible(key: string): boolean {
  const field = queryFieldsConfig.value.find(f => f.key === key)
  return field ? field.visible : true
}

/**
 * 应用一份页面配置。
 * 本页搜索区走 CategoryListLayout 的 #search-fields 插槽自渲染，
 * 组件层无法代劳，必须自己把配置落到字段显隐上，否则弹窗里的勾选毫无效果。
 */
function applyPageConfig(config: { queryFields?: any[]; functionButtons?: any[] }) {
  if (Array.isArray(config?.queryFields)) {
    queryFieldsConfig.value = queryFieldsConfig.value.map(df => {
      const saved = config.queryFields!.find((f: any) => f.key === df.key)
      return saved ? { ...df, visible: saved.visible !== false } : df
    })
  }
  if (Array.isArray(config?.functionButtons)) {
    functionButtonConfig.value = functionButtonConfig.value.map(df => {
      const saved = config.functionButtons!.find((f: any) => f.key === df.key)
      return saved ? { ...df, enabled: saved.enabled !== false } : df
    })
  }
}

function handlePageConfigChange(config: any) {
  applyPageConfig(config || {})
}

/** 挂载时还原已保存配置：PageConfigPanel 只在被打开时才读 localStorage，不会主动同步给页面 */
function restoreSavedPageConfig() {
  try {
    const raw = localStorage.getItem(PAGE_CONFIG_STORAGE_KEY)
    if (raw) {
      applyPageConfig(JSON.parse(raw))
    }
  } catch { /* 配置损坏时按默认展示 */ }
}

// ═══ 日期处理 ═══
function setQuickDate(key: string) {
  quickDate.value = key
  const today = dayjs()
  let start: Dayjs
  let end: Dayjs
  switch (key) {
    case 'yesterday': start = end = today.subtract(1, 'day'); break
    case 'today': start = end = today; break
    case 'thisWeek': start = today.startOf('week'); end = today; break
    case 'lastWeek': start = today.subtract(6, 'day'); end = today; break
    case 'thisMonth': start = today.startOf('month'); end = today; break
    case 'lastMonth': start = today.subtract(1, 'month').startOf('month'); end = today.subtract(1, 'month').endOf('month'); break
    case 'last3Months': start = today.subtract(3, 'month'); end = today; break
    case 'thisYear': start = today.startOf('year'); end = today; break
    default: return
  }
  dateRange.value = [start, end]
  searchParams.startDate = start.format('YYYY-MM-DD')
  searchParams.endDate = end.format('YYYY-MM-DD')
  handleSearch()
}

const handleDateRangeChange = (dates: [Dayjs, Dayjs] | null) => {
  if (dates?.length === 2) {
    searchParams.startDate = dates[0]?.format('YYYY-MM-DD') || ''
    searchParams.endDate = dates[1]?.format('YYYY-MM-DD') || ''
  } else {
    searchParams.startDate = ''
    searchParams.endDate = ''
  }
}

// ═══ 数据处理 ═══
const summaryData = computed(() => {
  const data = tableData.value
  const sum = (key: keyof ShortageReplenishItem) =>
    data.reduce((acc, r) => acc + (Number(r[key]) || 0), 0)
  return {
    orderQty: sum('orderQty') ? formatQty(sum('orderQty')) : '',
    amountWithTax: sum('amountWithTax') ? formatMoney(sum('amountWithTax')) : '',
    shippedQty: sum('shippedQty') ? formatQty(sum('shippedQty')) : '',
    unshippedQty: sum('unshippedQty') ? formatQty(sum('unshippedQty')) : '',
    inTransitQty: sum('inTransitQty') ? formatQty(sum('inTransitQty')) : '',
    bookQty: formatQty(sum('bookQty')),
    shortageQty: formatQty(sum('shortageQty')),
  }
})

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize,
      shortageMode: shortageMode.value,
      onlyShortage: onlyShortage.value,
    }
    if (searchParams.startDate) params.startDate = searchParams.startDate
    if (searchParams.endDate) params.endDate = searchParams.endDate
    if (searchParams.productKeyword) params.productKeyword = searchParams.productKeyword
    if (searchParams.warehouseId != null) params.warehouseId = searchParams.warehouseId
    if (searchParams.customerId != null) params.customerId = searchParams.customerId
    if (searchParams.supplierName) params.supplierName = searchParams.supplierName
    if (searchParams.salesmanId != null) params.salesmanId = searchParams.salesmanId
    if (searchParams.orderStatus !== '') params.orderStatus = searchParams.orderStatus
    if (searchParams.orderSource !== '') params.orderSource = searchParams.orderSource
    if (selectedCategoryId.value && selectedCategoryId.value !== '__all__') {
      params.categoryId = selectedCategoryId.value
    }
    const res: any = await stockReportApi.shortageReplenishPage(params)
    tableData.value = res?.records || []
    pagination.total = Number(res?.total) || 0
  } catch (e) {
    tableData.value = []
    pagination.total = 0
    console.warn('[缺货补货] 加载失败', e)
    message.error('查询失败，请检查网络后重试')
  } finally {
    loading.value = false
  }
}

const handleSearch = () => { pagination.current = 1; fetchData() }
const handlePageChange = (page: number, pageSize: number) => {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

function handleSelectionChange(rows: any[]) {
  selectedRows.value = rows || []
}

// ═══ 分类树 ═══
async function loadCategoryTree() {
  categoryLoading.value = true
  try {
    const res: any = await request.get('/erp/product-category/tree')
    const tree = Array.isArray(res?.data) ? res.data : (Array.isArray(res) ? res : [])
    categoryTreeData.value = [{ id: '__all__', categoryName: '全部商品', children: tree }]
    expandedKeysTree.value = ['__all__', ...tree.filter((c: any) => c.children?.length).map((c: any) => c.id)]
  } catch (e) {
    console.warn('[缺货补货] 分类树加载失败', e)
    categoryTreeData.value = [{ id: '__all__', categoryName: '全部商品', children: [] }]
  } finally {
    categoryLoading.value = false
  }
}

function handleCategorySelect(keys: any[]) {
  selectedCategoryId.value = keys && keys.length ? keys[0] : '__all__'
  handleSearch()
}

// ═══ 下拉选项 ═══
async function loadOptions() {
  try {
    const wh = await optionsApi.getWarehouses()
    warehouseOptions.value = (wh || []).map((w: any) => ({ label: w.name || w.warehouseName || w.warehouse_name, value: w.id }))
  } catch { warehouseOptions.value = [] }
  try {
    const cus = await optionsApi.getCustomers()
    customerOptions.value = (cus || []).map((c: any) => ({ label: c.name || c.partyName || c.partnerName, value: c.id }))
  } catch { customerOptions.value = [] }
  try {
    const us = await optionsApi.getUsers()
    salesmanOptions.value = (us || []).map((u: any) => ({ label: u.name, value: u.id }))
  } catch { salesmanOptions.value = [] }
}

// ═══ 导出 ═══
function handleExport() {
  if (!tableData.value.length) {
    message.warning('没有可导出的数据')
    return
  }
  const exportCols = columns.filter(c => c.key !== 'image' && c.type !== 'slot' && c.type !== 'checkbox')
  const headers = exportCols.map(c => c.title)
  const rows = tableData.value.map(row =>
    exportCols.map(col => {
      const val = row[col.key as keyof ShortageReplenishItem]
      const display = col.formatter ? col.formatter(val as any) : (val ?? '')
      return `"${String(display).replace(/"/g, '""')}"`
    })
  )
  const csv = [headers.join(','), ...rows.map(r => r.join(','))].join('\n')
  const blob = new Blob(['\uFEFF' + csv], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `缺货补货_${dayjs().format('YYYYMMDD_HHmmss')}.csv`
  a.click()
  URL.revokeObjectURL(url)
  message.success('导出成功')
}

// ═══ 打印（结果集打印） ═══
// 原先是 window.print() —— 打出来是整个后台界面。勾选了就打勾选的，否则打当前这批。
const { printDialogRef, printData, handlePrint } = useListPrint({
  useDataColumns: true,
  pageCode: 'purchase-shortage-replenish',
  title: '缺货补货',
  columns: () => columns,
  rows: () => tableData.value,
  selectedRows: () => selectedRows.value,
  emptyTip: '没有可打印的数据',
})

// ═══ 采购：跳转采购订单表单，预填选中商品 ═══
function handlePurchase() {
  const productIds = Array.from(new Set(selectedRows.value.map(r => r.productId).filter(Boolean)))
  if (!productIds.length) {
    message.warning('请先勾选需要采购的商品')
    return
  }
  router.push({
    path: '/erp/purchase/form',
    query: { productIds: productIds.join(',') },
  })
}

onMounted(() => {
  restoreSavedPageConfig()
  loadCategoryTree()
  loadOptions()
  setQuickDate('lastWeek')
})
</script>

<style scoped>
.query-scheme-wrap { display: flex; align-items: center; gap: 2px; }
.quick-dates :deep(.ant-btn-link) { color: var(--text-2); padding: 0 8px; height: 24px; line-height: 24px; }
.quick-dates :deep(.ant-btn-primary) { color: #fff; background: var(--accent-orange-700); border-color: var(--warning-600); }
.quick-dates :deep(.ant-btn-primary:hover) { background: var(--accent-orange-700); border-color: var(--warning-600); }

.search-area { padding: 8px 16px; background: var(--surface); border-bottom: 1px solid var(--border-subtle); flex-shrink: 0; }
.search-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 12px; align-items: center; }
.search-field-item { display: flex; min-width: 0; }
.search-field-item :deep(.ant-input-wrapper),
.search-field-item :deep(.ant-input-affix-wrapper) { width: 100%; font-size: 13px; }
.search-field-item :deep(.ant-select) { width: 100%; }
.search-field-item :deep(.ant-select .ant-select-selector) { font-size: 13px; }
.search-field-item :deep(.ant-picker) { width: 100%; }
.search-select-wrap { display: flex; align-items: center; width: 100%; border: 1px solid var(--border-default); border-radius: var(--radius-xs); background: var(--surface); }
.search-select-wrap:hover { border-color: #6d8eff; }
.search-select-label { font-size: 13px; color: var(--text-2); white-space: nowrap; flex-shrink: 0; padding-left: 8px; }
.search-select-wrap :deep(.ant-select) { flex: 1; min-width: 0; }
.search-select-wrap :deep(.ant-select .ant-select-selector) { border: none !important; border-radius: 0 !important; box-shadow: none !important; padding-top: 0 !important; padding-bottom: 0 !important; display: flex; align-items: center; }
.search-action-item { flex-shrink: 0; }

.table-footer { display: flex; align-items: center; padding: 6px 12px; background: var(--surface-sunken); border: 1px solid var(--border-subtle); border-top: none; font-size: 12px; color: var(--text-1); }
.footer-label { font-weight: 600; min-width: 90px; }
.footer-values { flex: 1; display: flex; gap: 18px; flex-wrap: wrap; }
.footer-highlight { color: var(--danger-500); font-weight: 600; }
</style>
