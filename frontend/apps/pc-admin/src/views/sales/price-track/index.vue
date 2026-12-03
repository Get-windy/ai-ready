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
        :show-table-footer="false"
        @category-select="handleCategorySelect"
        @category-expand="(keys: any[]) => (expandedKeysTree = keys)"
      >
        <!-- ═══ 第 1 排：日期快捷 + 功能按钮 ═══ -->
        <template #toolbar-left>
          <div class="date-shortcuts">
            <a
              v-for="s in dateShortcuts"
              :key="s.key"
              :class="['date-shortcut', { active: activeShortcut === s.key }]"
              @click="pickShortcut(s.key)"
            >
              {{ s.label }}
            </a>
          </div>
        </template>

        <template #toolbar-right>
          <a-space :size="8">
            <!-- 按钮权限：本页码族只有一个 sale:price:edit（读写共用，后端价格跟踪端点亦全部挂它），
                 故写操作统一用它；「打印/刷新」属查看，不拦。 -->
            <a-button v-permission="'sale:price:edit'" type="primary" @click="openAddModal">
              <PlusOutlined /> 新增
            </a-button>
            <a-button size="small" :loading="loading" @click="fetchData">
              <ReloadOutlined /> 刷新
            </a-button>
            <a-button size="small" @click="handlePrint">
              <PrinterOutlined /> 打印(F8)
            </a-button>
            <a-dropdown>
              <a-button size="small">更多 <DownOutlined /></a-button>
              <template #overlay>
                <a-menu>
                  <a-menu-item :disabled="selectedRowIds.length === 0" @click="handleBatchDelete">
                    <DeleteOutlined /> 批量删除
                  </a-menu-item>
                  <a-menu-item @click="handleImport"><ImportOutlined /> 导入</a-menu-item>
                  <a-menu-item @click="handleExport"><ExportOutlined /> 导出</a-menu-item>
                </a-menu>
              </template>
            </a-dropdown>
          </a-space>
        </template>

        <!-- ═══ 第 2 排：查询条件 + 查询 + 勾选项 ═══ -->
        <template #search-fields>
          <div class="search-area">
            <div class="search-grid">
              <a-range-picker
                v-model:value="dateRange"
                size="small"
                style="width: 220px"
                value-format="YYYY-MM-DD"
                @change="handleSearch"
              />
              <a-input
                v-model:value="queryValues.partnerName"
                placeholder="往来单位"
                allow-clear
                size="small"
                style="width: 160px"
                @press-enter="handleSearch"
              />
              <a-input
                v-model:value="queryValues.productName"
                placeholder="商品"
                allow-clear
                size="small"
                style="width: 160px"
                @press-enter="handleSearch"
              />
              <a-select
                v-model:value="queryValues.unitType"
                placeholder="单位类型"
                size="small"
                style="width: 140px"
                :options="unitOptions"
                @change="handleSearch"
              />
            </div>
            <div class="search-action-row">
              <a-button type="primary" size="small" @click="handleSearch">
                <SearchOutlined /> 查询
              </a-button>
              <a-checkbox v-model:checked="showSelected">仅显示已选中</a-checkbox>
              <a-checkbox v-model:checked="queryValues.onlyDiscounted" @change="handleSearch">仅显示有折扣</a-checkbox>
              <a-checkbox v-model:checked="queryValues.onlyHasSale" @change="handleSearch">仅显示有销售日期</a-checkbox>
            </div>
          </div>
        </template>

        <!-- ═══ 数据表格（列配置走表头齿轮：个人 / 全局） ═══ -->
        <template #table>
          <BillDetailTable
            :columns="columns"
            :data-source="visibleTableData"
            :loading="loading"
            :view-mode="true"
            :min-rows="1"
            :storage-key="storageKey"
            :global-config-key="storageKey"
            :show-pagination="true"
            v-model:current="pagination.current"
            v-model:page-size="pagination.pageSize"
            :total="pagination.total"
            @page-change="handlePageChange"
            @checkbox-change="handleRowCheck"
            @checkbox-all="handleRowCheckAll"
          >
            <template #actionCell="{ record }">
              <a-space v-if="!record.__ghost" :size="2">
                <a-button v-permission="'sale:price:edit'" type="link" size="small" @click="openEditModal(record)">修改</a-button>
                <a-button v-permission="'sale:price:edit'" type="link" size="small" danger @click="handleRowDelete(record)">删除</a-button>
                <a-button type="link" size="small" @click="openTrend(record)">
                  <LineChartOutlined /> 趋势
                </a-button>
              </a-space>
            </template>
          </BillDetailTable>
        </template>
      </CategoryListLayout>
    </PageContainer>

    <!-- ═══ 新增 / 修改：价格折扣弹窗 ═══ -->
    <a-modal
      v-model:open="showFormModal"
      :title="formMode === 'edit' ? '编辑销售价格' : '价格折扣'"
      :width="560"
      :confirm-loading="saving"
      :ok-text="formMode === 'edit' ? '保存' : '保存(Enter)'"
      :cancel-text="'关闭(Esc)'"
      @ok="handleFormSave"
    >
      <a-form
        ref="formRef"
        :model="form"
        :rules="formRules"
        :label-col="{ span: 6 }"
        :wrapper-col="{ span: 18 }"
      >
        <a-form-item label="往来单位" name="partnerId">
          <a-select
            v-model:value="form.partnerId"
            placeholder="搜索并选择往来单位"
            show-search
            allow-clear
            :filter-option="false"
            :options="partnerOptions"
            :loading="partnerSearching"
            @search="searchPartner"
            @change="handlePartnerChange"
          >
            <template #option="{ label, partnerName, partnerCode }">
              <span>{{ partnerName || label }}</span>
              <span style="color:var(--text-4);margin-left:6px">{{ partnerCode }}</span>
            </template>
          </a-select>
        </a-form-item>
        <a-form-item label="商品" name="productId">
          <ProductSelector
            mode="select"
            value-key="id"
            @change="handleProductChange"
          />
        </a-form-item>
        <a-form-item label="单位" name="unit">
          <a-select
            v-model:value="form.unit"
            placeholder="单位"
            allow-clear
            :options="unitOptions"
            show-search
          />
        </a-form-item>
        <a-form-item label="销售价" name="salePrice">
          <a-input-number
            v-model:value="form.salePrice"
            :min="0"
            :precision="2"
            style="width: 100%"
            placeholder="请输入销售价"
          />
        </a-form-item>
        <a-form-item label="销售折扣(%)" name="discountRate">
          <a-input-number
            v-model:value="form.discountRate"
            :min="0"
            :max="100"
            :precision="2"
            style="width: 100%"
            placeholder="缺省 100（无折扣）"
          />
        </a-form-item>
        <a-form-item label="销售日期" name="saleDate">
          <a-date-picker
            v-model:value="form.saleDate"
            style="width: 100%"
            value-format="YYYY-MM-DD"
            :placeholder="dayjs().format('YYYY-MM-DD')"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- ═══ 趋势弹窗：价格变动折线图 ═══ -->
    <a-modal
      v-model:open="showTrendModal"
      :title="`销售价格趋势 - ${trendProductName || ''}`"
      :width="720"
      :footer="null"
      :destroy-on-close="true"
    >
      <ARReportChart
        title="价格变动趋势"
        :option="trendOption"
        :loading="trendLoading"
        :height="340"
        empty-text="暂无价格变动记录"
      />
      <div v-if="trendData.length" class="trend-hint">
        <span class="trend-hint-dot" />鼠标悬停折线点可查看最近改价成交客户
      </div>
    </a-modal>

    <!-- ═══ 导入隐藏文件输入 ═══ -->
    <input ref="fileInputRef" type="file" accept=".xlsx,.xls" style="display:none" @change="handleImportFileChange" />

    <!-- 打印：结果集打印 -->
    <PrintDialog
      ref="printDialogRef"
      page-code="sales-price-track"
      :print-data="printData"
    />
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import {
  PlusOutlined, ReloadOutlined, PrinterOutlined, DownOutlined,
  DeleteOutlined, ExportOutlined, ImportOutlined, SearchOutlined, LineChartOutlined,
} from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import ProductSelector from '@/components/business/ProductSelector/ProductSelector.vue'
import ARReportChart from '@/components/ARReportChart/ARReportChart.vue'
import { productCategoryApi } from '@/api/erp/product'
import { salesPriceTrackApi } from '@/api/erp'
import { exportCsvWithLoading } from '@/utils/exportCsv'
import request from '@/utils/request'
import * as XLSX from 'xlsx'
import PrintDialog from '@/components/PrintDialog/index.vue'
import { useListPrint } from '@/composables/useListPrint'
import type { RuleObject } from 'ant-design-vue/es/form'

defineOptions({ name: 'SalesPriceTrack' })

const storageKey = 'sales-price-track-columns'
const handleError = (e: any) => console.warn('[销售价格跟踪] ErrorBoundary:', e)

// ═══ 日期快捷 ═══
const dateShortcuts = [
  { key: 'yesterday', label: '昨日' },
  { key: 'today', label: '今日' },
  { key: 'thisWeek', label: '本周' },
  { key: 'recentWeek', label: '近一周' },
  { key: 'thisMonth', label: '本月' },
  { key: 'lastMonth', label: '上月' },
  { key: 'last3Month', label: '近三月' },
  { key: 'thisYear', label: '本年' },
]
const activeShortcut = ref('recentWeek') // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）
const dateRange = ref<[string, string] | null>([dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')])

function calcRange(key: string): [string, string] {
  const now = dayjs()
  switch (key) {
    case 'yesterday': return [now.subtract(1, 'day').format('YYYY-MM-DD'), now.subtract(1, 'day').format('YYYY-MM-DD')]
    case 'today': return [now.format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    // 修正：全局 dayjs 为 zh-cn（周一起始），再 +1 天起点落到周二、漏掉周一
    case 'thisWeek': return [now.startOf('week').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    case 'recentWeek': return [now.subtract(6, 'day').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    case 'thisMonth': return [now.startOf('month').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    case 'lastMonth': return [now.subtract(1, 'month').startOf('month').format('YYYY-MM-DD'), now.subtract(1, 'month').endOf('month').format('YYYY-MM-DD')]
    case 'last3Month': return [now.subtract(2, 'month').startOf('month').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    case 'thisYear': return [now.startOf('year').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
    default: return [now.subtract(6, 'day').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')]
  }
}
function pickShortcut(key: string) {
  activeShortcut.value = key
  dateRange.value = calcRange(key)
  handleSearch()
}

// ═══ 查询条件 ═══
const queryValues = reactive({
  partnerName: '',
  productName: '',
  unitType: '',
  onlyDiscounted: false,
  onlyHasSale: false,
})
const showSelected = ref(false)
const selectedCategoryId = ref<string | number>('__all__')

// ═══ 商品分类树 ═══
const categoryLoading = ref(false)
const categoryTreeData = ref<any[]>([])
const expandedKeysTree = ref<(string | number)[]>([])

async function loadCategoryTree() {
  categoryLoading.value = true
  try {
    const tree: any = await productCategoryApi.getTree()
    const list = Array.isArray(tree) ? tree : []
    categoryTreeData.value = [{ id: '__all__', categoryName: '全部商品', children: list }]
    expandedKeysTree.value = ['__all__', ...list.filter((c: any) => c.children?.length).map((c: any) => c.id)]
  } catch (e) {
    console.warn('[销售价格跟踪] 分类树加载失败', e)
    categoryTreeData.value = [{ id: '__all__', categoryName: '全部商品', children: [] }]
  } finally {
    categoryLoading.value = false
  }
}
function handleCategorySelect(keys: any[]) {
  selectedCategoryId.value = keys && keys.length ? keys[0] : '__all__'
  handleSearch()
}

// ═══ 单位选项（动态去重 + 兜底常用单位，与后端台账 unit 精确匹配） ═══
const COMMON_UNITS = ['件', '箱', '千克', 'kg', '罐', '个', '瓶', '包', '袋', '台', '套']
const unitOptions = computed(() => {
  const fromData = Array.from(new Set(tableData.value.map((r: any) => r.unit).filter(Boolean))) as string[]
  return [
    { label: '全部', value: '' },
    ...Array.from(new Set([...COMMON_UNITS, ...fromData])).map(u => ({ label: u, value: u })),
  ]
})

// ═══ 表格列（文档 13 列；规格/型号/产地/最后修改时间默认隐藏，可在列配置勾选） ═══
// 列表页传 :min-rows="1"：仅保证表头/列配置齿轮渲染，不填充整屏可编辑空行（组件注释约定）
const columns: any[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'rowCheck', title: '', type: 'checkbox', width: 40 },
  { key: 'action', title: '操作', type: 'action', width: 150, fixed: 'right', slotName: 'actionCell' },
  { key: 'productName', title: '商品名称', width: 220, ellipsis: true },
  { key: 'productCode', title: '货号', width: 100 },
  { key: 'unit', title: '商品单位', width: 90 },
  { key: 'barcode', title: '条码', width: 130 },
  { key: 'specification', title: '规格', width: 110, ellipsis: true, defaultHidden: true },
  { key: 'model', title: '型号', width: 100, defaultHidden: true },
  { key: 'origin', title: '产地', width: 100, defaultHidden: true },
  { key: 'partnerCode', title: '往来单位编号', width: 140 },
  { key: 'partnerName', title: '往来单位名称', width: 220, ellipsis: true },
  { key: 'salePrice', title: '最近销售价', width: 110, align: 'right', formatter: (v: any) => formatMoney(v) },
  { key: 'discountRate', title: '最近销售折扣（%）', width: 140, align: 'right', formatter: (v: any) => formatMoney(v) },
  { key: 'saleDate', title: '最近销售日期', width: 120, formatter: (v: any) => formatDate(v) },
  { key: 'lastModifyTime', title: '最后修改时间', width: 160, defaultHidden: true, formatter: (v: any) => formatDate(v) },
]

// ═══ 数据状态 ═══
const loading = ref(false)
const tableData = ref<any[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })
const selectedRowIds = ref<any[]>([])

// 仅显示已选中：对当前页结果过滤（与分页 total 无关，仅影响本页展示）
const visibleTableData = computed(() => {
  if (!showSelected.value) return tableData.value
  const set = new Set(selectedRowIds.value)
  return tableData.value.filter((r: any) => set.has(r.id))
})

// ═══ 格式化 ═══
function formatMoney(v: any): string {
  if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '-'
  return Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
function formatDate(v: any): string {
  if (!v) return '-'
  const s = String(v).replace('T', ' ')
  return s.length >= 10 ? s.slice(0, 10) : s
}

// ═══ 数据加载 ═══
async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      current: pagination.current,
      size: pagination.pageSize,
      productName: queryValues.productName || undefined,
      partnerName: queryValues.partnerName || undefined,
      unitType: queryValues.unitType || undefined,
      startDate: dateRange.value?.[0] || undefined,
      endDate: dateRange.value?.[1] || undefined,
      onlyDiscounted: queryValues.onlyDiscounted || undefined,
      onlyHasSale: queryValues.onlyHasSale || undefined,
    }
    if (selectedCategoryId.value && selectedCategoryId.value !== '__all__') {
      params.categoryId = selectedCategoryId.value
    }
    Object.keys(params).forEach(k => { if (params[k] === undefined || params[k] === '') delete params[k] })

    const res: any = await salesPriceTrackApi.page(params as any)
    const page: any = res?.records ? res : { records: Array.isArray(res) ? res : [], total: res?.total }
    tableData.value = page.records || []
    pagination.total = Number(page.total) || 0
  } catch (e) {
    console.warn('[销售价格跟踪] 加载失败', e)
    tableData.value = []
    pagination.total = 0
    message.error('查询失败，请检查网络后重试')
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  pagination.current = 1
  fetchData()
}
function handlePageChange(p: { page: number; pageSize: number }) {
  pagination.current = p.page
  pagination.pageSize = p.pageSize
  fetchData()
}

// ═══ 行选择 ═══
function handleRowCheck(record: any, _index: number, checked: boolean) {
  const id = record.id
  if (checked) { if (!selectedRowIds.value.includes(id)) selectedRowIds.value.push(id) }
  else { selectedRowIds.value = selectedRowIds.value.filter((k: any) => k !== id) }
}
function handleRowCheckAll(checked: boolean, records: any[]) {
  selectedRowIds.value = checked ? records.map((r: any) => r.id) : []
}

// ═══ 新增 / 修改弹窗 ═══
const showFormModal = ref(false)
const saving = ref(false)
const formMode = ref<'add' | 'edit'>('add')
const formRef = ref<any>(null)
const form = reactive<any>({
  id: undefined,
  partnerId: undefined,
  partnerCode: undefined,
  partnerName: undefined,
  productId: undefined,
  productCode: undefined,
  productName: undefined,
  unit: undefined,
  barcode: undefined,
  specification: undefined,
  model: undefined,
  origin: undefined,
  salePrice: undefined,
  discountRate: 100,
  saleDate: dayjs().format('YYYY-MM-DD'),
})
const formRules: Record<string, RuleObject | RuleObject[]> = {
  partnerId: [{ required: true, message: '请选择往来单位', trigger: 'change' }],
  productId: [{ required: true, message: '请选择商品', trigger: 'change' }],
  salePrice: [{ required: true, message: '请输入销售价', trigger: 'blur' }],
}
const partnerOptions = ref<any[]>([])
const partnerSearching = ref(false)

function searchPartner(keyword: string) {
  partnerSearching.value = true
  request.get('/erp/party/search', { params: { keyword: keyword || '' } })
    .then((res: any) => {
      const list = Array.isArray(res?.data) ? res.data : (Array.isArray(res) ? res : [])
      partnerOptions.value = (list || []).map((p: any) => ({
        value: p.id,
        label: p.partyName,
        partnerName: p.partyName,
        partnerCode: p.partyCode,
      }))
    })
    .catch(() => { partnerOptions.value = [] })
    .finally(() => { partnerSearching.value = false })
}
function handlePartnerChange(v: any) {
  const opt = partnerOptions.value.find(o => o.value === v)
  if (opt) {
    form.partnerName = opt.partnerName
    form.partnerCode = opt.partnerCode
  }
}
function handleProductChange(product: any) {
  if (product) {
    form.productId = product.id
    form.productName = product.productName || product.name
    form.productCode = product.productCode || product.itemCode || ''
    if (product.unit) form.unit = product.unit
    form.barcode = product.barcode || ''
    form.specification = product.spec || product.specification || ''
    form.model = product.model || ''
    form.origin = product.origin || ''
  }
}

function openAddModal() {
  formMode.value = 'add'
  Object.assign(form, {
    id: undefined,
    partnerId: undefined, partnerCode: undefined, partnerName: undefined,
    productId: undefined, productCode: undefined, productName: undefined,
    unit: undefined, barcode: undefined, specification: undefined,
    model: undefined, origin: undefined,
    salePrice: undefined, discountRate: 100,
    saleDate: dayjs().format('YYYY-MM-DD'),
  })
  partnerOptions.value = []
  showFormModal.value = true
}
function openEditModal(record: any) {
  formMode.value = 'edit'
  Object.assign(form, {
    id: record.id,
    partnerId: record.partnerId,
    partnerCode: record.partnerCode || undefined,
    partnerName: record.partnerName || undefined,
    productId: record.productId,
    productCode: record.productCode || undefined,
    productName: record.productName || undefined,
    unit: record.unit || undefined,
    barcode: record.barcode || undefined,
    specification: record.specification || undefined,
    model: record.model || undefined,
    origin: record.origin || undefined,
    salePrice: record.salePrice,
    discountRate: record.discountRate ?? 100,
    saleDate: record.saleDate || dayjs().format('YYYY-MM-DD'),
  })
  partnerOptions.value = record.partnerName
    ? [{ value: record.partnerId, label: record.partnerName, partnerName: record.partnerName, partnerCode: record.partnerCode }]
    : []
  showFormModal.value = true
}

async function handleFormSave() {
  try {
    await formRef.value?.validate()
  } catch { return }

  saving.value = true
  try {
    if (formMode.value === 'edit') {
      await salesPriceTrackApi.update(form.id, form)
      message.success('已保存')
    } else {
      await salesPriceTrackApi.save(form)
      message.success('已保存价格折扣')
    }
    showFormModal.value = false
    fetchData()
  } catch (e) {
    console.warn('[销售价格跟踪] 保存失败', e)
    message.error('保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 删除 ═══
function handleRowDelete(record: any) {
  Modal.confirm({
    title: '删除价格',
    content: `确认删除「${record.productName}」在「${record.partnerName}」的价格记录吗？`,
    okText: '确认删除',
    cancelText: '取消',
    onOk: async () => {
      try {
        await salesPriceTrackApi.remove(record.id)
        message.success('已删除')
        fetchData()
      } catch { message.error('删除失败') }
    },
  })
}
function handleBatchDelete() {
  if (!selectedRowIds.value.length) { message.warning('请先勾选需要删除的记录'); return }
  Modal.confirm({
    title: '批量删除',
    content: `确认删除选中的 ${selectedRowIds.value.length} 条价格记录吗？`,
    okText: '确认删除',
    cancelText: '取消',
    onOk: async () => {
      try {
        await salesPriceTrackApi.batchRemove(selectedRowIds.value)
        message.success('已批量删除')
        selectedRowIds.value = []
        fetchData()
      } catch { message.error('批量删除失败') }
    },
  })
}

// ═══ 趋势 ═══
const showTrendModal = ref(false)
const trendLoading = ref(false)
const trendData = ref<any[]>([])
const trendProductName = ref('')

async function openTrend(record: any) {
  trendProductName.value = record.productName
  showTrendModal.value = true
  trendLoading.value = true
  trendData.value = []
  try {
    const list: any = await salesPriceTrackApi.trend(record.productId)
    const arr = Array.isArray(list?.data) ? list.data : (Array.isArray(list) ? list : [])
    trendData.value = (arr || []).sort((a: any, b: any) => String(a.saleDate).localeCompare(String(b.saleDate)))
  } catch (e) {
    console.warn('[销售价格跟踪] 趋势加载失败', e)
    trendData.value = []
  } finally {
    trendLoading.value = false
  }
}

const trendOption = computed(() => {
  const sorted = [...trendData.value].sort((a: any, b: any) => String(a.saleDate).localeCompare(String(b.saleDate)))
  const dates = sorted.map((r: any) => formatDate(r.saleDate))
  const prices = sorted.map((r: any) => (r.salePrice === null || r.salePrice === undefined ? null : Number(r.salePrice)))
  return {
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        const p = Array.isArray(params) ? params[0] : params
        if (!p) return ''
        const record = sorted[p.dataIndex] || {}
        const price = formatMoney(record.salePrice)
        const rate = record.discountRate === null || record.discountRate === undefined ? '-' : formatMoney(record.discountRate)
        return `日期：${formatDate(record.saleDate)}<br/>销售价：¥${price}<br/>折扣：${rate}%<br/>成交客户：${record.partnerName || '-'}`
      },
    },
    grid: { left: 70, right: 30, top: 30, bottom: 30 },
    xAxis: { type: 'category', data: dates, axisLabel: { rotate: 30 } },
    yAxis: { type: 'value', name: '销售价(元)' },
    series: [{
      name: '销售价',
      type: 'line',
      smooth: true,
      symbolSize: 8,
      itemStyle: { color: '#2f6bff' },
      data: prices,
    }],
  }
})

// ═══ 导入 ═══
const fileInputRef = ref<HTMLInputElement | null>(null)
function handleImport() {
  fileInputRef.value?.click()
}
async function handleImportFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  try {
    const buf = await file.arrayBuffer()
    const wb = XLSX.read(buf, { type: 'array' })
    const sheet = wb.Sheets[wb.SheetNames[0]]
    const rows: any[] = XLSX.utils.sheet_to_json(sheet, { defval: '' })
    if (!rows.length) { message.warning('文件中没有可导入的数据'); return }

    let ok = 0
    let fail = 0
    // 本次导入内复用一次批量拉取的商品索引（替代原先「每行一次 /erp/product/page」的 N+1）
    productIndex = null
    for (const row of rows) {
      const productName = row['商品名称'] || row['商品'] || ''
      const partnerName = row['往来单位名称'] || row['往来单位'] || row['客户'] || ''
      const price = Number(row['销售价'] || row['最近销售价']) || 0
      const rate = row['销售折扣'] === '' || row['销售折扣'] === undefined ? 100 : Number(row['销售折扣'])
      const date = row['销售日期'] ? String(row['销售日期']).slice(0, 10) : dayjs().format('YYYY-MM-DD')
      if (!productName || !partnerName || price <= 0) { fail += 1; continue }

      const product = await lookupProduct(productName)
      const partner = await lookupPartner(partnerName)
      if (!product || !partner) { fail += 1; continue }

      try {
        await request.post('/sales/price-track', {
          productId: product.id,
          partnerId: partner.partnerId,
          unit: product.unit || row['单位'] || undefined,
          salePrice: price,
          discountRate: isNaN(rate) ? 100 : rate,
          saleDate: date,
        })
        ok += 1
      } catch { fail += 1 }
    }
    message.success(`导入完成：成功 ${ok} 条，失败 ${fail} 条`)
    fetchData()
  } catch (err) {
    console.warn('[销售价格跟踪] 导入失败', err)
    message.error('导入失败，请检查文件格式')
  } finally {
    input.value = ''
    productIndex = null
  }
}
/**
 * 商品名 → 商品 的本次导入索引。
 * 原实现是「Excel 每行调一次 /erp/product/page」，导入 N 行就是 N 次请求；
 * 改为导入开始时翻页取全量商品后在内存匹配（原 pageSize=5000 在 maxLimit 收紧后会被静默截断）。
 * 拉取失败时抛错，lookupProduct 会退回单条搜索兜底，行为不变。
 */
let productIndex: Map<string, any> | null = null
async function ensureProductIndex(): Promise<Map<string, any>> {
  if (productIndex) return productIndex
  const records: any[] = []
  for (let pageNum = 1; pageNum <= 20; pageNum++) {
    const res: any = await request.get('/erp/product/page', { params: { pageNum, pageSize: 500 } })
    const pageRecords: any[] = res?.data?.records || res?.records || []
    records.push(...pageRecords)
    const total = Number(res?.data?.total ?? res?.total) || 0
    if (pageRecords.length < 500 || (total > 0 && records.length >= total)) break
  }
  const map = new Map<string, any>()
  for (const r of records) {
    if (r?.productName) map.set(r.productName, r)
  }
  productIndex = map
  return map
}
async function lookupProduct(productName: string): Promise<any> {
  try {
    const index = await ensureProductIndex()
    const hit = index.get(productName)
    if (hit) return hit
  } catch { /* 索引不可用时走下面的单条搜索兜底 */ }
  try {
    const res: any = await request.get('/erp/product/page', { params: { keyword: productName, current: 1, size: 5 } })
    const records = res?.data?.records || res?.records || []
    return records.find((r: any) => r.productName === productName) || records[0] || null
  } catch { return null }
}
async function lookupPartner(partnerName: string): Promise<any> {
  try {
    const res: any = await request.get('/erp/party/search', { params: { keyword: partnerName } })
    const list = Array.isArray(res?.data) ? res.data : (Array.isArray(res) ? res : [])
    const found = list.find((p: any) => p.partyName === partnerName) || list[0]
    return found ? { partnerId: found.id, partnerName: found.partyName } : null
  } catch { return null }
}

// ═══ 导出（真实数据 → CSV） ═══
async function handleExport() {
  if (!tableData.value.length) { message.warning('没有可导出的数据'); return }
  const headers = ['商品名称', '货号', '商品单位', '条码', '规格', '型号', '产地',
    '往来单位编号', '往来单位名称', '最近销售价', '最近销售折扣（%）', '最近销售日期', '最后修改时间']
  const rows = tableData.value.map(r => [
    r.productName ?? '', r.productCode ?? '', r.unit ?? '', r.barcode ?? '',
    r.specification ?? '', r.model ?? '', r.origin ?? '',
    r.partnerCode ?? '', r.partnerName ?? '',
    r.salePrice ?? 0, r.discountRate ?? 100, formatDate(r.saleDate), formatDate(r.lastModifyTime),
  ])
  await exportCsvWithLoading(headers, rows, `销售价格跟踪-${dayjs().format('YYYYMMDD')}`)
}

// ═══ 打印（结果集打印）：销售价格跟踪 ═══
// 原先是自己拼 HTML + 浏览器打印，现在交给 PrintDialog：列与行由页面给，模板负责版式。
// 打印列与原来的表格逐列对齐（# 行号、金额千分位、日期截断都在 printRows 里先算好）。
const printColumns: any[] = [
  { title: '#', key: '__seq', width: 40, align: 'center' },
  { title: '商品名称', key: 'productName' },
  { title: '货号', key: 'productCode' },
  { title: '商品单位', key: 'unit' },
  { title: '往来单位编号', key: 'partnerCode' },
  { title: '往来单位名称', key: 'partnerName' },
  { title: '最近销售价', key: 'salePrice', align: 'right' },
  { title: '最近销售折扣（%）', key: 'discountRate', align: 'right' },
  { title: '最近销售日期', key: 'saleDate' },
]

/** 打印行：先把单元格文本按原打印口径算好，模板只负责排版 */
function printRows(): any[] {
  return tableData.value.map((r: any, i: number) => ({
    __seq: i + 1,
    productName: r.productName,
    productCode: r.productCode,
    unit: r.unit,
    partnerCode: r.partnerCode,
    partnerName: r.partnerName,
    salePrice: formatMoney(r.salePrice),
    discountRate: formatMoney(r.discountRate),
    saleDate: formatDate(r.saleDate),
  }))
}

const { printDialogRef, printData, handlePrint } = useListPrint({
  useDataColumns: true,
  pageCode: 'sales-price-track',
  // 原打印抬头的「统计日期/记录数」元信息行并入标题；打印时间由引擎按本次打印时间给
  title: () => `销售价格跟踪（统计日期：${dateRange.value?.[0] || ''} ~ ${dateRange.value?.[1] || ''}，记录数：${tableData.value.length}）`,
  columns: () => printColumns,
  rows: () => printRows(),
  emptyTip: '没有可打印的数据',
})

// ═══ F8 快捷键 ═══
function onKeydown(e: KeyboardEvent) {
  if (e.key === 'F8') {
    e.preventDefault()
    handlePrint()
  }
}

onMounted(() => {
  dateRange.value = calcRange('recentWeek')
  loadCategoryTree()
  fetchData()
  window.addEventListener('keydown', onKeydown)
})
onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.search-area { padding: 8px 16px; background: var(--surface); border-bottom: 1px solid var(--border-subtle); flex-shrink: 0; }
.date-shortcuts { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.date-shortcut {
  font-size: 12px; color: var(--text-2); padding: 2px 8px; border-radius: var(--radius-xs); cursor: pointer; background: var(--surface-sunken);
}
.date-shortcut:hover { color: var(--brand-500); background: #eef3ff; }
.date-shortcut.active { background: #eef3ff; color: var(--brand-500); font-weight: 600; }
.search-grid { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.search-action-row { display: flex; align-items: center; gap: 16px; margin-top: 8px; }
.trend-hint {
  margin-top: 8px; font-size: 12px; color: var(--text-3); display: flex; align-items: center; gap: 6px;
}
.trend-hint-dot {
  display: inline-block; width: 8px; height: 8px; border-radius: 50%; background: var(--brand-500);
}
</style>
