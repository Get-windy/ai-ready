<template>
  <PageContainer
    title="预算管理"
    full-height
  >
    <template #headerExtra>
      <a-space :size="12">
        <span
          v-if="autoRefreshCountdown > 0"
          class="auto-refresh-badge"
        >
          <SyncOutlined /> {{ autoRefreshCountdown }}s
        </span>
        <span class="data-status">
          <a-badge :status="loading ? 'processing' : 'success'" />
          <span
            v-if="lastUpdateTime"
            class="update-time"
          >
            数据更新: {{ lastUpdateTime }}
          </span>
        </span>
        <a-button
          size="small"
          :loading="refreshLoading"
          @click="debounceClick('refresh', loadData)"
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
      </a-space>
    </template>

    <!-- 骨架屏 -->
    <a-skeleton
      v-if="loading && recentAdjustments.length === 0 && !lastUpdateTime"
      active
      :paragraph="{ rows: 8 }"
      style="padding: 20px;"
    />

    <div class="budget-dashboard">
      <!-- KPI 卡片 -->
      <div class="stat-cards">
        <div class="stat-card stat-total">
          <div class="stat-card-body">
            <div class="stat-card-value">
              ¥{{ formatAmount(statistics.totalBudgetAmount) }}
            </div>
            <div class="stat-card-label">
              预算总额
            </div>
          </div>
          <DollarOutlined class="stat-card-icon" />
        </div>
        <div class="stat-card stat-used">
          <div class="stat-card-body">
            <div class="stat-card-value">
              ¥{{ formatAmount(statistics.totalUsedAmount) }}
            </div>
            <div class="stat-card-label">
              已使用金额
            </div>
          </div>
          <PieChartOutlined class="stat-card-icon" />
        </div>
        <div class="stat-card stat-remaining">
          <div class="stat-card-body">
            <div class="stat-card-value">
              ¥{{ formatAmount(statistics.totalRemainingAmount) }}
            </div>
            <div class="stat-card-label">
              剩余金额
            </div>
          </div>
          <WalletOutlined class="stat-card-icon" />
        </div>
        <div class="stat-card stat-rate">
          <div class="stat-card-body">
            <div class="stat-card-value">
              {{ statistics.executionRate?.toFixed(2) || '0.00' }}%
            </div>
            <div class="stat-card-label">
              执行率
            </div>
          </div>
          <PercentageOutlined class="stat-card-icon" />
        </div>
      </div>

      <a-row :gutter="[16, 16]">
        <!-- 执行率图表 -->
        <a-col :span="16">
          <a-card
            title="预算执行趋势"
            class="chart-card"
          >
            <div
              ref="trendChartRef"
              style="height: 350px"
            />
          </a-card>
        </a-col>
        <!-- 状态分布 -->
        <a-col :span="8">
          <a-card
            title="预算状态分布"
            class="chart-card"
          >
            <div
              ref="statusChartRef"
              style="height: 350px"
            />
          </a-card>
        </a-col>
      </a-row>

      <a-row
        :gutter="[16, 16]"
        class="mt-4"
      >
        <!-- 近期调整 -->
        <a-col :span="16">
          <a-card
            title="近期预算调整"
            class="table-card"
          >
            <BillTableList
              :data-source="recentAdjustments"
              :columns="adjustmentVxeColumns"
              :loading="adjustmentLoading"
              :pagination="false as any"
              row-key="id"
              :show-toolbar="false"
              :selectable="false"
              :show-add="false"
              :show-search="false"
              :show-export="false"
              :show-batch-delete="false"
              :min-empty-rows="12"
            >
              <template #statusCell="{ record }">
                <a-tag :color="adjustmentStatusColor(record.status)">
                  {{ adjustmentStatusText(record.status) }}
                </a-tag>
              </template>
              <template #amountCell="{ record }">
                <span class="amount-cell">¥{{ formatAmount(record.amount) }}</span>
              </template>
              <template #adjustmentTypeCell="{ record }">
                <a-tag :color="record.adjustmentType === 'increase' ? 'green' : record.adjustmentType === 'decrease' ? 'red' : 'blue'">
                  {{ record.adjustmentType === 'increase' ? '增加' : record.adjustmentType === 'decrease' ? '减少' : '调剂' }}
                </a-tag>
              </template>
              <template #empty>
                <div class="empty-state-wrapper">
                  <InboxOutlined style="font-size: 48px; color: #d9d9d9;" />
                  <p style="color: #999; margin-top: 12px;">
                    暂无近期调整记录
                  </p>
                </div>
              </template>
            </BillTableList>
          </a-card>
        </a-col>
        <!-- 快捷操作 -->
        <a-col :span="8">
          <a-card
            title="快捷操作"
            class="quick-actions-card"
          >
            <a-space
              direction="vertical"
              style="width: 100%"
            >
              <a-button
                type="primary"
                block
                @click="$router.push('/budget/template')"
              >
                <template #icon>
                  <FileTextOutlined />
                </template>
                预算模板管理
              </a-button>
              <a-button
                type="primary"
                ghost
                block
                @click="$router.push('/finance/budget-plan')"
              >
                <template #icon>
                  <CalendarOutlined />
                </template>
                年度预算管理
              </a-button>
              <a-button
                type="primary"
                ghost
                block
                @click="$router.push('/budget/adjustment')"
              >
                <template #icon>
                  <EditOutlined />
                </template>
                预算调整管理
              </a-button>
              <a-button
                type="primary"
                ghost
                block
                @click="$router.push('/budget/report')"
              >
                <template #icon>
                  <BarChartOutlined />
                </template>
                预算报表分析
              </a-button>
            </a-space>
          </a-card>
        </a-col>
      </a-row>
    </div>

    <!-- 快捷键提示条 -->
    <div class="footer-hint">
      <a-space size="middle">
        <span><kbd>F5</kbd> 刷新</span>
      </a-space>
    </div>
  </PageContainer>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, nextTick } from 'vue'
import { message } from 'ant-design-vue'
import {
  ReloadOutlined, SyncOutlined, DollarOutlined, PieChartOutlined, WalletOutlined,
  FileTextOutlined, CalendarOutlined, EditOutlined, BarChartOutlined,
  PercentageOutlined, InboxOutlined
} from '@ant-design/icons-vue'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import { budgetReportApi, budgetAdjustmentApi } from '@/api/budget'
import * as echarts from 'echarts'

// ── 防抖工具 ──────────────────────────────────────────
const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now()
  const last = debounceMap.get(key) || 0
  if (now - last < delay) return
  debounceMap.set(key, now)
  fn()
}

const loading = ref(false)
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
const refreshLoading = ref(false)

let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

const statistics = ref<any>({
  totalBudgetAmount: 0,
  totalUsedAmount: 0,
  totalRemainingAmount: 0,
  executionRate: 0,
})

const recentAdjustments = ref<any[]>([])
const adjustmentLoading = ref(false)
const trendChartRef = ref<HTMLDivElement>()
const statusChartRef = ref<HTMLDivElement>()
let trendChart: echarts.ECharts | null = null
let statusChart: echarts.ECharts | null = null

const adjustmentVxeColumns = [
  { field: 'adjustmentNo', title: '调整单号' },
  { field: 'adjustmentType', title: '类型', slotName: 'adjustmentTypeCell' },
  { field: 'amount', title: '金额', align: 'right', slotName: 'amountCell' },
  { field: 'status', title: '状态', slotName: 'statusCell' },
  { field: 'applyDate', title: '申请日期' },
]

const adjustmentStatusColor = (status: string) => {
  const map: Record<string, string> = { draft: 'default', submitted: 'blue', approved: 'green', rejected: 'red' }
  return map[status] || 'default'
}
const adjustmentStatusText = (status: string) => {
  const map: Record<string, string> = { draft: '草稿', submitted: '待审批', approved: '已通过', rejected: '已拒绝' }
  return map[status] || status
}

function formatAmount(amount: number): string {
  return amount?.toLocaleString?.('zh-CN', { minimumFractionDigits: 2 }) || '0.00'
}

const initTrendChart = () => {
  if (!trendChartRef.value) return
  trendChart = echarts.init(trendChartRef.value)
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['预算使用金额'] },
    grid: { left: '3%', right: '4%', bottom: '3%', containLabel: true },
    xAxis: { type: 'category', data: ['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'] },
    yAxis: { type: 'value', name: '金额 (元)' },
    series: [{ name: '预算使用金额', type: 'line', smooth: true, data: [], areaStyle: { opacity: 0.3 } }],
  })
}

const initStatusChart = () => {
  if (!statusChartRef.value) return
  statusChart = echarts.init(statusChartRef.value)
  statusChart.setOption({
    tooltip: { trigger: 'item' },
    legend: { bottom: '0%' },
    series: [{
      name: '预算状态',
      type: 'pie',
      radius: ['40%', '70%'],
      avoidLabelOverlap: false,
      itemStyle: { borderRadius: 10, borderColor: '#fff', borderWidth: 2 },
      label: { show: false },
      emphasis: { label: { show: true, fontSize: '14', fontWeight: 'bold' } },
      data: [
        { value: 0, name: '执行中', itemStyle: { color: '#1890ff' } },
        { value: 0, name: '已关闭', itemStyle: { color: '#52c41a' } },
        { value: 0, name: '草稿', itemStyle: { color: '#d9d9d9' } },
        { value: 0, name: '其他', itemStyle: { color: '#faad14' } },
      ],
    }],
  })
}

const loadData = async () => {
  loading.value = true
  lastUpdateTime.value = ''

  try {
    // 响应拦截器已解包：summaryRes 即 BudgetStatisticsDTO 本身，不能再判 success / 取 .data
    const summaryRes: any = await budgetReportApi.executionSummary()
    if (summaryRes) {
      statistics.value = summaryRes
      statusChart?.setOption({
        series: [{ data: [
          { value: summaryRes.executingCount || 0, name: '执行中' },
          { value: summaryRes.closedCount || 0, name: '已关闭' },
          { value: summaryRes.draftCount || 0, name: '草稿' },
          { value: Math.max(0, (summaryRes.totalBudgetCount || 0) - (summaryRes.executingCount || 0) - (summaryRes.closedCount || 0) - (summaryRes.draftCount || 0)), name: '其他' },
        ]}],
      })
    }
  } catch { console.warn('[预算管理] 加载汇总数据失败') }

  try {
    // 响应拦截器已解包：trendRes 即数组
    const trendRes: any = await budgetReportApi.trend()
    const trendData: any[] = Array.isArray(trendRes) ? trendRes : (trendRes?.data ?? [])
    if (trendData.length) {
      const months = trendData.map((d: any) => d.month + '月')
      const amounts = trendData.map((d: any) => d.amount)
      trendChart?.setOption({ xAxis: { data: months }, series: [{ data: amounts }] })
    }
  } catch { console.warn('[预算管理] 加载趋势数据失败') }

  adjustmentLoading.value = true
  try {
    // 响应拦截器已解包：adjRes 即后端 data（分页对象），不能再判 success / 取 .data
    const adjRes: any = await budgetAdjustmentApi.page({ pageNum: 1, pageSize: 10 })
    recentAdjustments.value = adjRes?.records || []
  } catch {
    console.warn('[预算管理] 加载调整记录失败')
    recentAdjustments.value = []
  }
  adjustmentLoading.value = false

  loading.value = false
  refreshLoading.value = false
  lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
}

function handleParentCreate() { handleAdd() }

function handleAdd() {
  // Dashboard: no inline create action
}

// ── 快捷键 ──────────────────────────────────────────────
function handleKeydown(e: KeyboardEvent) {
  const tag = (e.target as HTMLElement)?.tagName
  if (['INPUT', 'TEXTAREA', 'SELECT'].includes(tag)) return
  if (e.key === 'F5' || (e.ctrlKey && e.key === 'r')) {
    e.preventDefault()
    debounceClick('refresh', loadData)
    return
  }
  if (e.ctrlKey && e.key === 'n') {
    e.preventDefault()
    // Dashboard: no inline create, but keep handler for consistency
  }
}

onMounted(() => {
  window.addEventListener('budget:create', handleParentCreate)
  window.addEventListener('budget:refresh', loadData)
  document.addEventListener('keydown', handleKeydown)
  nextTick(() => {
    initTrendChart()
    initStatusChart()
    loadData()
  })
  window.addEventListener('resize', handleResize)
  autoRefreshCountdown.value = 30
  refreshTimer = setInterval(() => {
    loadData()
    autoRefreshCountdown.value = 30
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
})

onUnmounted(() => {
  window.removeEventListener('budget:create', handleParentCreate)
  window.removeEventListener('budget:refresh', loadData)
  document.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  statusChart?.dispose()
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
})

const handleResize = () => {
  trendChart?.resize()
  statusChart?.resize()
}

defineExpose({ handleQuery: loadData })
</script>

<style scoped>
.budget-dashboard {
  flex: 1;
  display: flex;
  flex-direction: column;
  padding: 16px;
  overflow: auto;
}

.data-status {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--text-2, #475569);
}

.update-time {
  color: var(--text-3, #64748b);
}

.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--surface-sunken, #f5f7fb);
  user-select: none;
}

/* 统计卡片 */
.stat-cards {
  display: flex;
  gap: 16px;
  margin-bottom: 16px;
}

.stat-card {
  flex: 1;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 16px;
  border-radius: 8px;
  background: var(--surface, #fff);
}

.stat-total { background: linear-gradient(135deg, #e6f7ff 0%, #bae7ff 100%); }
.stat-used { background: linear-gradient(135deg, #fff7e6 0%, #ffe7ba 100%); }
.stat-remaining { background: linear-gradient(135deg, #f6ffed 0%, #d9f7be 100%); }
.stat-rate { background: linear-gradient(135deg, #f9f0ff 0%, #efdbff 100%); }

.stat-card-value {
  font-size: 20px;
  font-weight: 600;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  color: var(--text-1, #0f172a);
}

.stat-card-label {
  font-size: 12px;
  color: var(--text-2, #475569);
  margin-top: 4px;
}

.stat-card-icon {
  font-size: 28px;
  color: rgba(0, 0, 0, 0.15);
}

.mt-4 { margin-top: 16px; }

.chart-card, .table-card, .quick-actions-card {
  border-radius: 8px;
}

.amount-cell {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-variant-numeric: tabular-nums;
  color: var(--danger-500, #e5484d);
  font-weight: 500;
}

/* ── 空状态包装 ──────────────────────── */
.empty-state-wrapper {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px 0;
  min-height: 120px;
}

/* ── 表头 2px 分割线 ──────────────────────── */
.budget-dashboard :deep(.vxe-table-list-container .vxe-header--row .vxe-header--column) {
  border-bottom: 2px solid #d0d5dd !important;
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
.budget-dashboard :deep(.ant-btn-sm) {
  height: 28px;
  line-height: 28px;
}

/* 快捷键提示条 */
.footer-hint {
  flex-shrink: 0;
  display: flex;
  justify-content: flex-end;
  padding: 4px 24px;
  background: var(--surface, #fff);
  border-top: 1px solid var(--border-subtle, #eef2f7);
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.footer-hint kbd {
  display: inline-block;
  padding: 1px 5px;
  font-size: 11px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  line-height: 1.4;
  color: var(--text-2, #475569);
  background-color: #f7f7f7;
  border: 1px solid #ccc;
  border-radius: 3px;
  box-shadow: 0 1px 0 rgba(0, 0, 0, 0.2);
}

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken, #f5f7fb);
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
  color: #606266;
  background: var(--surface, #fff);
  border: 1px solid #d0d5dd;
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

/* 响应式 */
@media (max-width: 768px) {
  .stat-cards {
    flex-wrap: wrap;
  }
  .stat-card {
    flex: 1 1 45%;
    min-width: 120px;
  }
  .footer-hint {
    display: none;
  }
}
</style>
