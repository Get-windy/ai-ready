<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="receivable-page-header">
          <div class="receivable-page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>财务管理</a-breadcrumb-item>
              <a-breadcrumb-item>应收账款</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="receivable-page-header-title">
              应收账款
            </h2>
          </div>
          <div class="receivable-page-header-right">
            <span
              v-if="lastUpdateTime"
              class="update-time"
            >更新于 {{ lastUpdateTime }}</span>
            <span
              v-if="autoRefreshCountdown > 0"
              class="auto-refresh-badge"
            >
              <SyncOutlined /> {{ autoRefreshCountdown }}s
            </span>
            <a-button
              size="small"
              :loading="refreshLoading"
              @click="debounceClick('refresh', fetchData)"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
            <span class="shortcut-hints">
              <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
              <span class="shortcut-hint"><kbd>Ctrl+N</kbd> 新增</span>
            </span>
          </div>
        </div>
      </template>

      <!-- ref 供页面侧双击行入口使用（表格自身的双击事件冒泡到该容器） -->
      <div
        ref="tableWrap"
        class="finance-receivable-page"
      >
        <!-- 统计卡片 -->
        <div class="stat-cards">
          <div class="stat-card stat-total">
            <div class="stat-card-body">
              <div class="stat-card-value">
                ¥{{ formatAmount(stats.totalAmount) }}
              </div>
              <div class="stat-card-label">
                应收总额
              </div>
            </div>
            <DollarOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-written-off">
            <div class="stat-card-body">
              <div class="stat-card-value">
                ¥{{ formatAmount(stats.writtenOffAmount) }}
              </div>
              <div class="stat-card-label">
                已核销
              </div>
            </div>
            <CheckCircleOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-balance">
            <div class="stat-card-body">
              <div class="stat-card-value">
                ¥{{ formatAmount(stats.balanceAmount) }}
              </div>
              <div class="stat-card-label">
                未核销
              </div>
            </div>
            <ExclamationCircleOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-overdue">
            <div class="stat-card-body">
              <div class="stat-card-value">
                ¥{{ formatAmount(overdueAmount) }}
              </div>
              <div class="stat-card-label">
                逾期金额
              </div>
            </div>
            <WarningOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-count">
            <div class="stat-card-body">
              <div class="stat-card-value">
                {{ pagination.total }}
              </div>
              <div class="stat-card-label">
                应收笔数
              </div>
            </div>
            <FileTextOutlined class="stat-card-icon" />
          </div>
        </div>

        <PageTabs
          v-model:active-key="activeTab"
          :tabs="PAGE_TABS"
        >
          <!-- 列表标签 -->
          <a-tab-pane
            key="list"
            tab="应收列表"
          >
            <BillTableList
              ref="tableRef"
              :min-empty-rows="12"
              :columns="columns"
              :data-source="tableData"
              :loading="loading"
              :pagination="pagination"
              :row-key="'id'"
              :filter-fields="filterFields"
              :show-search="false"
              export-permission="finance:receivable:list"
              :show-add="true"
              :show-edit="false"
              :show-delete="false"
              add-text="新增应收"
              :selectable="true"
              @refresh="fetchData"
              @add="handleAdd"
              @page-change="handlePageChange"
              @filter-change="handleFilterChange"
              @selection-change="handleSelectionChange"
            >
              <template #toolbar-actions>
                <span
                  v-if="lastUpdated"
                  class="list-update-timestamp"
                  :title="dayjs(lastUpdated).format('YYYY-MM-DD HH:mm:ss')"
                >
                  更新 {{ dayjs(lastUpdated).format('HH:mm') }}
                </span>
              </template>
              <template #batch-actions>
              <!-- 预留批量操作 -->
              </template>

              <template #empty>
                <div class="table-empty">
                  <template v-if="hasError">
                    <WarningOutlined
                      class="table-empty-icon"
                      style="color: #faad14"
                    />
                    <p class="table-empty-text">
                      加载失败
                    </p>
                    <a-button
                      type="primary"
                      size="small"
                      class="table-empty-action"
                      @click="fetchData"
                    >
                      <ReloadOutlined /> 重试
                    </a-button>
                  </template>
                  <template v-else>
                    <SearchOutlined
                      v-if="hasActiveFilters"
                      class="table-empty-icon"
                    />
                    <InboxOutlined
                      v-else
                      class="table-empty-icon"
                    />
                    <p
                      v-if="hasActiveFilters"
                      class="table-empty-text"
                    >
                      没有符合条件的应收记录，<a @click="handleResetFilters">清除筛选</a>
                    </p>
                    <p
                      v-else
                      class="table-empty-text"
                    >
                      暂无应收账款数据
                    </p>
                  </template>
                </div>
              </template>

              <template #statusCell="{ record }">
                <a-tag :color="statusColorMap[record.status] || 'default'">
                  {{ statusLabelMap[record.status] || '未知' }}
                </a-tag>
              </template>
              <template #action="{ record }">
                <a-space
                  :size="0"
                  class="action-cell-inner"
                >
                  <PrintButton
                    page-code="finance-receivable"
                    template-type="receivable"
                    :business-id="record.id"
                    :record="receivablePrintPayload(record)"
                    business-type="receivable"
                    button-text=""
                    button-size="small"
                    button-type="link"
                    tooltip="打印"
                  />
                  <a-tooltip :title="record.status === 'written_off' || record.status === 'bad_debt' ? '' : '核销'">
                    <a-button aria-label="完成"
                      v-permission="'finance:receivable:writeoff'"
                      type="link"
                      size="small"
                      :disabled="record.status === 'written_off' || record.status === 'bad_debt'"
                      @click="handleWriteOff(record)"
                    >
                      <template #icon>
                        <CheckCircleOutlined />
                      </template>
                    </a-button>
                  </a-tooltip>
                  <a-dropdown trigger="click">
                    <a-button aria-label="更多"
                      type="link"
                      size="small"
                      class="action-more-btn"
                    >
                      <template #icon>
                        <EllipsisOutlined />
                      </template>
                    </a-button>
                    <template #overlay>
                      <a-menu @click="({ key }: any) => handleActionMenuClick(key as string, record)">
                        <a-menu-item
                          key="badDebt"
                          v-permission="'finance:receivable:baddebt'"
                          :disabled="record.status === 'written_off' || record.status === 'bad_debt'"
                          danger
                        >
                          <DeleteOutlined /> 坏账标记
                        </a-menu-item>
                      </a-menu>
                    </template>
                  </a-dropdown>
                </a-space>
              </template>
            </BillTableList>
          </a-tab-pane>

          <!-- 账龄分析标签 -->
          <a-tab-pane
            key="aging"
            tab="账龄分析"
          >
            <div
              ref="agingChartRef"
              style="height: 400px"
            />
          </a-tab-pane>
        </PageTabs>

        <!-- 核销弹窗 -->
        <FullScreenDetail
          :visible="writeOffVisible"
          title="应收账款核销"
          :save-loading="writeOffLoading"
          @save="handleWriteOffConfirm"
          @close="handleWriteOffCancel"
        >
          <a-descriptions
            v-if="writeOffTarget"
            :column="1"
            bordered
            size="small"
          >
            <a-descriptions-item label="客户">
              {{ writeOffTarget.customerName }}
            </a-descriptions-item>
            <a-descriptions-item label="来源单号">
              {{ writeOffTarget.sourceNo }}
            </a-descriptions-item>
            <a-descriptions-item label="应收总额">
              {{ formatAmount(writeOffTarget.totalAmount) }}
            </a-descriptions-item>
            <a-descriptions-item label="已核销金额">
              {{ formatAmount(writeOffTarget.paidAmount) }}
            </a-descriptions-item>
            <a-descriptions-item label="剩余金额">
              {{ formatAmount(writeOffTarget.remainingAmount) }}
            </a-descriptions-item>
          </a-descriptions>
          <a-form
            layout="vertical"
            style="margin-top: 16px"
          >
            <a-form-item
              label="核销金额"
              required
            >
              <a-input-number
                v-model:value="writeOffAmount"
                :min="0.01"
                :max="writeOffTarget?.remainingAmount || 0"
                :precision="2"
                size="small"
                style="width: 100%"
                placeholder="请输入核销金额"
              />
            </a-form-item>
          </a-form>
        </FullScreenDetail>

        <!-- 新增应收弹窗 -->
        <FullScreenDetail
          :visible="addVisible"
          title="新增应收账款"
          :dirty="formDirty"
          :save-loading="addLoading"
          @save="handleAddConfirm"
          @close="handleAddCancel"
        >
          <a-form
            ref="addFormRef"
            :model="addForm"
            :rules="addFormRules"
            :label-col="{ span: 6 }"
            :wrapper-col="{ span: 16 }"
          >
            <a-form-item
              label="客户名称"
              name="customerName"
            >
              <a-input
                v-model:value="addForm.customerName"
                placeholder="请输入客户名称"
              />
            </a-form-item>
            <a-form-item
              label="来源单号"
              name="sourceNo"
            >
              <a-input
                v-model:value="addForm.sourceNo"
                placeholder="请输入来源单号"
              />
            </a-form-item>
            <a-form-item
              label="应收金额"
              name="totalAmount"
            >
              <a-input-number
                v-model:value="addForm.totalAmount"
                :min="0.01"
                :precision="2"
                style="width: 100%"
                placeholder="请输入应收金额"
              />
            </a-form-item>
            <a-form-item
              label="到期日期"
              name="dueDate"
            >
              <a-date-picker
                v-model:value="addForm.dueDate"
                style="width: 100%"
                placeholder="请选择到期日期"
              />
            </a-form-item>
            <a-form-item
              label="备注"
              name="remark"
            >
              <a-textarea
                v-model:value="addForm.remark"
                :rows="3"
                placeholder="备注信息"
              />
            </a-form-item>
          </a-form>
        </FullScreenDetail>
      </div>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, onUnmounted, nextTick, watch } from 'vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import { message, Modal } from 'ant-design-vue'
import type { TableProps } from 'ant-design-vue'
import {
  SearchOutlined, CheckCircleOutlined, DeleteOutlined, EllipsisOutlined, InboxOutlined,
  DollarOutlined, ExclamationCircleOutlined, WarningOutlined, FileTextOutlined,
  SyncOutlined, ReloadOutlined
} from '@ant-design/icons-vue'
import dayjs from 'dayjs'
import * as echarts from 'echarts'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import { useRowDblclick } from '@/composables/useRowDblclick'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import PageTabs from '@/components/PageTabs/PageTabs.vue'
import FullScreenDetail from '@/components/FullScreenDetail/FullScreenDetail.vue'
import { receivableApi } from '@/api/finance'

const PAGE_TABS = [
  { key: 'list', label: '应收列表' },
  { key: 'aging', label: '账龄分析' }
]

const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now(); const last = debounceMap.get(key) || 0
  if (now - last < delay) return; debounceMap.set(key, now); fn()
}

const tableRef = ref()
const activeTab = ref('list')
const loading = ref(false)
const hasError = ref(false)
const refreshLoading = ref(false)
const tableData = ref<any[]>([])
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

const searchForm = reactive({
  customerName: '',
  status: undefined as number | undefined
})

const filterFields = [
  { key: 'customerName', label: '客户', type: 'input' as const, placeholder: '客户名称' },
  { key: 'status', label: '状态', type: 'select' as const, options: [
    { label: '未核销', value: 'normal' },
    { label: '逾期', value: 'overdue' },
    { label: '部分核销', value: 'partial' },
    { label: '已核销', value: 'written_off' },
    { label: '坏账', value: 'bad_debt' }
  ]}
]

const pagination = reactive({
  current: 1,
  pageSize: 10,
  total: 0,
  showSizeChanger: true,
  showQuickJumper: true,
  showTotal: (total: number) => `共 ${total} 条`
})
const lastUpdated = ref('')

const hasActiveFilters = computed(() => {
  return Object.values(searchForm).some(v => v !== undefined && v !== null && v !== '')
})

// ── 统计数据 ────────────────────────────────────────────
const stats = reactive({
  totalAmount: 0,
  writtenOffAmount: 0,
  balanceAmount: 0
})

const overdueAmount = computed(() => {
  return tableData.value
    .filter(r => isOverdue(r.dueDate) && r.remainingAmount > 0)
    .reduce((sum, item) => sum + (item.remainingAmount || 0), 0)
})

const statusColorMap: Record<string, string> = {
  normal: 'error',
  overdue: 'error',
  partial: 'warning',
  written_off: 'success',
  bad_debt: 'default'
}

const statusLabelMap: Record<string, string> = {
  normal: '未核销',
  overdue: '逾期',
  partial: '部分核销',
  written_off: '已核销',
  bad_debt: '坏账'
}

/** 打印单行应收明细：结果集模板按 rows/columns 渲染，状态先转中文 */
function receivablePrintPayload(record: any) {
  return {
    title: '应收明细',
    printTime: new Date().toLocaleString('zh-CN'),
    columns: [
      { key: 'sourceNo', title: '来源单号' },
      { key: 'customerName', title: '客户' },
      { key: 'totalAmount', title: '总额', align: 'right' },
      { key: 'paidAmount', title: '已核销', align: 'right' },
      { key: 'remainingAmount', title: '余额', align: 'right' },
      { key: 'dueDate', title: '到期日' },
      { key: 'statusText', title: '状态' },
    ],
    rows: [{ ...record, statusText: statusLabelMap[record.status] || record.status || '' }],
    totalText: '共 1 条',
  }
}

const columns = computed(() => [
  { title: '来源单号', field: 'sourceNo', width: 150 },
  { title: '客户', field: 'customerName', width: 150 },
  { title: '总额', field: 'totalAmount', width: 120, align: 'right', formatter: ({ cellValue }: any) => cellValue ? `¥${formatAmount(cellValue)}` : '-' },
  { title: '已核销', field: 'paidAmount', width: 120, align: 'right', formatter: ({ cellValue }: any) => cellValue ? `¥${formatAmount(cellValue)}` : '-' },
  { title: '余额', field: 'remainingAmount', width: 120, align: 'right', formatter: ({ cellValue }: any) => cellValue ? `¥${formatAmount(cellValue)}` : '-' },
  { title: '到期日', field: 'dueDate', width: 110 },
  { title: '状态', field: 'status', width: 100, align: 'center', slotName: 'statusCell' },
  { title: '操作', type: 'action', width: 160, fixed: 'right' }
])

// 核销弹窗
const writeOffVisible = ref(false)
const writeOffLoading = ref(false)
const writeOffTarget = ref<any>(null)
const writeOffAmount = ref(0)

// 账龄图表
const agingChartRef = ref<HTMLDivElement>()
let agingChart: echarts.ECharts | null = null

const fetchData = async () => {
  loading.value = true
  refreshLoading.value = true
  try {
    const params: any = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize
    }
    if (searchForm.customerName) params.customerName = searchForm.customerName
    if (searchForm.status !== undefined) params.status = searchForm.status

    const res = await receivableApi.getPage(params)
    if (res.data) {
      tableData.value = res.records || res.list || []
      pagination.total = res.total || 0
      lastUpdated.value = new Date().toISOString()
      // 更新统计（优先使用后端汇总数据）
      if (res.totalAmount !== undefined) {
        stats.totalAmount = res.totalAmount
        stats.writtenOffAmount = res.totalPaidAmount || 0
        stats.balanceAmount = res.totalRemainingAmount || 0
      } else {
        stats.totalAmount = tableData.value.reduce((sum, item) => sum + (item.totalAmount || 0), 0)
        stats.writtenOffAmount = tableData.value.reduce((sum, item) => sum + (item.paidAmount || 0), 0)
        stats.balanceAmount = tableData.value.reduce((sum, item) => sum + (item.remainingAmount || 0), 0)
      }
    }
    hasError.value = false
  } catch (err) {
    console.warn('[应收账款] 获取数据失败', err)
    message.error('获取应收账款数据失败')
    tableData.value = []
    pagination.total = 0
    hasError.value = true
  } finally {
    loading.value = false
    refreshLoading.value = false
    lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
  }
}

const fetchAgingData = async () => {
  try {
    const res = await receivableApi.getAging()
    if (res.data) {
      initAgingChart(res.data)
    }
  } catch (err) {
    console.warn('[应收账款] 获取账龄分析失败', err)
    message.warning('获取账龄分析数据失败')
  }
}

const initAgingChart = (data: any) => {
  if (!agingChartRef.value) return
  agingChart?.dispose()
  agingChart = echarts.init(agingChartRef.value)

  const buckets = data.buckets || data || []
  const categories = buckets.map((b: any) => b.label || b.name || '')
  const values = buckets.map((b: any) => b.amount || b.value || 0)

  agingChart.setOption({
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        const p = params[0]
        return `${p.name}<br/>金额：¥${Number(p.value).toLocaleString('zh-CN', { minimumFractionDigits: 2 })}`
      }
    },
    grid: { left: '3%', right: '4%', bottom: '3%', containLabel: true },
    xAxis: { type: 'category', data: categories, axisLabel: { rotate: 15 } },
    yAxis: { type: 'value', name: '金额 (元)' },
    series: [{
      type: 'bar',
      data: values,
      itemStyle: {
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: '#1890ff' },
          { offset: 1, color: '#69c0ff' }
        ])
      },
      barMaxWidth: 60
    }]
  })
}

const handleView = (record: any) => {
  message.info(`查看详情: ${record.customerName}`)
}

/**
 * 双击行查看详情 —— **页面侧自行实现**（共享表格组件不再派发该事件）
 * 行标识由表格 <tr> 上的 data-row-key 反查（与 row-key="id" 同口径），
 * 占位空行不带该属性，行内按钮等交互控件的双击也会被过滤掉。
 * 表格在「应收列表」标签页内，故容器取页面根元素（事件委托不要求直接父级）。
 */
const tableWrap = ref<HTMLElement | null>(null)
useRowDblclick(tableWrap, () => tableData.value, handleView, 'id')

const handleSearch = () => {
  pagination.current = 1
  fetchData()
}

const handleReset = () => {
  searchForm.customerName = ''
  searchForm.status = undefined
  handleSearch()
}

const handlePageChange = (page: number, pageSize: number) => {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

const handleFilterChange = (filters: Record<string, any>) => {
  searchForm.customerName = filters.customerName || ''
  searchForm.status = filters.status !== undefined ? filters.status : undefined
  pagination.current = 1
  fetchData()
}

const handleSelectionChange = (rows: any[], ids: any[]) => {
  // 可以在这里处理选中行的逻辑，例如批量操作
}

const handleWriteOff = (record: any) => {
  writeOffTarget.value = record
  writeOffAmount.value = record.remainingAmount
  writeOffVisible.value = true
}

const handleWriteOffConfirm = async () => {
  if (!writeOffAmount.value || writeOffAmount.value <= 0) {
    message.warning('请输入有效的核销金额')
    return
  }
  if (writeOffAmount.value > (writeOffTarget.value?.remainingAmount || 0)) {
    message.warning('核销金额不能大于剩余金额')
    return
  }
  writeOffLoading.value = true
  try {
    await receivableApi.writeOff(writeOffTarget.value.id, writeOffAmount.value)
    message.success('核销成功')
    writeOffVisible.value = false
    fetchData()
  } catch (err) {
    console.warn('[应收账款] 核销失败', err)
    message.error('核销失败')
  } finally {
    writeOffLoading.value = false
  }
}

const handleWriteOffCancel = () => {
  writeOffVisible.value = false
}

const handleMarkBadDebt = (record: any) => {
  Modal.confirm({
    title: '确认标记坏账',
    content: `确定将 "${record.customerName}" 的应收款标记为坏账吗？`,
    async onOk() {
      try {
        await receivableApi.markBadDebt(record.id)
        message.success('已标记为坏账')
        fetchData()
      } catch (err) {
        console.warn('[应收账款] 标记坏账失败', err)
        message.error('操作失败')
      }
    }
  })
}

const isOverdue = (dueDate: string) => {
  return dueDate && new Date(dueDate) < new Date()
}

function handleResetFilters() {
  Object.keys(searchForm).forEach(k => { (searchForm as any)[k] = undefined })
  pagination.current = 1; fetchData()
}

function handleActionMenuClick(key: string, record: any) {
  switch (key) {
    case 'badDebt': handleMarkBadDebt(record); break
  }
}

function isInput(el: Element | null): boolean {
  if (!el) return false
  const tag = el.tagName.toLowerCase()
  return tag === 'input' || tag === 'textarea' || tag === 'select' || (el as HTMLElement)?.isContentEditable
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5' && !e.ctrlKey && !e.metaKey && !isInput(e.target as Element | null)) { e.preventDefault(); debounceClick('refresh', fetchData); return }
  if ((e.ctrlKey || e.metaKey) && e.key === 'n') { e.preventDefault(); debounceClick('add', handleAdd); return }
}

function handleParentCreate() { handleAdd() }

// ── 新增应收 ────────────────────────────────────────────
const addVisible = ref(false)
const addLoading = ref(false)
const addFormRef = ref()
const initialAddSnapshot = ref('')
const formDirty = computed(() => {
  if (!addVisible.value) return false
  return JSON.stringify(addForm) !== initialAddSnapshot.value
})
const addForm = reactive({
  customerName: '',
  sourceNo: '',
  totalAmount: undefined as number | undefined,
  dueDate: undefined as any,
  remark: ''
})
const addFormRules: any = {
  customerName: [{ required: true, message: '请输入客户名称', trigger: 'blur' }],
  totalAmount: [{ required: true, message: '请输入应收金额', trigger: 'blur' }]
}
function handleAdd() {
  addForm.customerName = ''
  addForm.sourceNo = ''
  addForm.totalAmount = undefined
  addForm.dueDate = undefined
  addForm.remark = ''
  addVisible.value = true
  initialAddSnapshot.value = JSON.stringify(addForm)
}
async function handleAddConfirm() {
  try {
    await addFormRef.value?.validate()
    addLoading.value = true
    const params: any = {
      customerName: addForm.customerName,
      sourceNo: addForm.sourceNo || '',
      totalAmount: addForm.totalAmount,
      remark: addForm.remark || ''
    }
    if (addForm.dueDate) {
      params.dueDate = typeof addForm.dueDate === 'string' ? addForm.dueDate : addForm.dueDate?.format?.('YYYY-MM-DD') || ''
    }
    await receivableApi.create(params)
    message.success('应收创建成功')
    addVisible.value = false
    fetchData()
  } catch (err: any) {
    if (err?.message) message.error(err.message)
  } finally {
    addLoading.value = false
  }
}
function handleAddCancel() {
  if (formDirty.value) {
    Modal.confirm({
      title: '确认关闭',
      content: '有未保存的修改，确定关闭吗？',
      onOk: () => { addVisible.value = false }
    })
  } else {
    addVisible.value = false
  }
}

const formatAmount = (val: number) => {
  if (val === undefined || val === null) return '0.00'
  return '¥' + Number(val).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

// Watch for tab change to init chart
watch(activeTab, (val) => {
  if (val === 'aging') {
    nextTick(() => {
      fetchAgingData()
    })
  }
})

onMounted(() => {
  fetchData()
  document.addEventListener('keydown', handleKeydown)
  window.addEventListener('finance:create', handleParentCreate)
  window.addEventListener('finance:refresh', fetchData)
  autoRefreshCountdown.value = 30
  refreshTimer = setInterval(() => {
    fetchData()
    autoRefreshCountdown.value = 30
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('finance:create', handleParentCreate)
  window.removeEventListener('finance:refresh', fetchData)
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
})

defineExpose({ handleQuery: fetchData })

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }
</script>

<style scoped>
.receivable-page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.receivable-page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.receivable-page-header-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0;
}
.receivable-page-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.update-time {
  font-size: 12px;
  color: var(--text-3);
}
.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--surface-sunken);
  user-select: none;
}

.finance-receivable-page {
  padding: 16px;
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 16px;
  overflow: hidden;
  min-height: 0;
}

.finance-receivable-page > :deep(.vxe-table-list-container) {
  flex: 1;
  min-height: 0;
}

/* 统计卡片 */
.stat-cards {
  display: flex;
  gap: 12px;
  padding: 16px;
  background: var(--surface);
  border-radius: 8px;
}

.stat-card {
  flex: 1;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 14px;
  border-radius: 8px;
}

.stat-total { background: linear-gradient(135deg, #e6f7ff 0%, #bae7ff 100%); }
.stat-written-off { background: linear-gradient(135deg, #f6ffed 0%, #d9f7be 100%); }
.stat-balance { background: linear-gradient(135deg, #fff7e6 0%, #ffe7ba 100%); }
.stat-overdue { background: linear-gradient(135deg, #fff1f0 0%, #ffccc7 100%); }
.stat-count { background: linear-gradient(135deg, #f9f0ff 0%, #efdbff 100%); }

.stat-card-value {
  font-size: 18px;
  font-weight: 600;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  color: var(--text-1);
}

.stat-card-label {
  font-size: 12px;
  color: var(--text-2);
  margin-top: 4px;
}

.stat-card-icon {
  font-size: 24px;
  color: rgba(0, 0, 0, 0.15);
}

/* 空状态 */
.table-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 48px 0;
}

.table-empty-icon {
  font-size: 48px;
  color: #d9d9d9;
}

.table-empty-text {
  color: var(--text-3);
  margin-top: 12px;
}

.text-danger {
  color: var(--danger-500);
  font-weight: 600;
}

.amount-cell {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-variant-numeric: tabular-nums;
  font-weight: 500;
}

.amount-cell.success {
  color: var(--success-500);
}

.amount-cell.warning {
  color: var(--warning-500);
}

.list-update-timestamp {
  font-size: 12px; color: var(--color-text-tertiary);
  white-space: nowrap; cursor: help; margin-left: 8px;
  line-height: 32px; vertical-align: middle;
}

.action-more-btn {
  padding: 0 4px;
}

/* 响应式 */

.table-empty-action {
  margin-top: 12px;
}

@media (max-width: 768px) {
  .stat-cards {
    flex-wrap: wrap;
  }
  .stat-card {
    flex: 1 1 30%;
    min-width: 100px;
  }
}

/* Compact mode overrides（表格走 ArVxeTable）
 * a-table 回退分支仍用 th/td，vxe 分支的内边距落在 .vxe-cell 上，两套都保留。 */
:deep(:is(.ant-table, .vxe-table)) {
  font-size: 12px;
}

:deep(.ant-table-thead > tr > th) {
  padding: 6px 8px !important;
  font-size: 12px;
}

:deep(.ant-table-tbody > tr > td) {
  padding: 4px 8px !important;
  font-size: 12px;
}

:deep(.vxe-table .vxe-header--column > .vxe-cell) {
  padding: 6px 8px !important;
}

:deep(.vxe-table .vxe-body--column > .vxe-cell) {
  padding: 4px 8px !important;
}
:deep(.ant-card-body) {
  padding: 12px;
}
:deep(.ant-form-item) {
  margin-bottom: 8px;
}

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 11px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: 3px;
  box-shadow: 0 1px 0 #d0d5dd;
  line-height: 18px;
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px;
  line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) {
  line-height: 26px;
}
:deep(.ant-input-number-sm input) {
  height: 26px;
}

</style>
