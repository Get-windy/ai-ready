<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="report-page-header">
          <div class="report-page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>固定资产</a-breadcrumb-item>
              <a-breadcrumb-item>报表统计</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="report-page-header-title">
              报表统计
            </h2>
          </div>
          <div class="report-page-header-right">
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
            <PrintButton
              page-code="fixed-asset-report"
              :record="depreciationSummary"
              business-type="fixed_asset_report"
              button-type="link"
              button-size="small"
              tooltip="打印报表"
            />
            <a-button
              v-permission="'erp:fixed-asset:report:query'"
              size="small"
              :loading="refreshLoading"
              @click="debounceClick('refresh', handleRefresh)()"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>

            <span class="shortcut-hints">
              <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
            </span>
          </div>
        </div>
      </template>

      <div class="report-page">
        <!-- 错误态 -->
        <template v-if="hasError && !loading">
          <a-result
            status="error"
            title="加载失败"
            sub-title="获取报表数据时发生错误"
          >
            <template #extra>
              <a-button
                size="small"
                type="primary"
                @click="handleRefresh"
              >
                重新加载
              </a-button>
            </template>
          </a-result>
        </template>

        <!-- 正常内容 -->
        <template v-else>
          <!-- Summary Cards -->
          <div class="stat-cards">
            <div
              class="stat-card stat-original"
              @click="activeTab = 'summary'"
            >
              <div class="stat-card-body">
                <div class="stat-card-value">
                  ¥{{ formatAmount(depreciationSummary?.totalOriginalValue || 0) }}
                </div>
                <div class="stat-card-label">
                  资产原值
                </div>
              </div>
              <DollarOutlined class="stat-card-icon" />
            </div>
            <div
              class="stat-card stat-depreciation"
              @click="activeTab = 'summary'"
            >
              <div class="stat-card-body">
                <div class="stat-card-value">
                  ¥{{ formatAmount(depreciationSummary?.totalAccumulatedDepreciation || 0) }}
                </div>
                <div class="stat-card-label">
                  累计折旧
                </div>
              </div>
              <CalculatorOutlined class="stat-card-icon" />
            </div>
            <div
              class="stat-card stat-net"
              @click="activeTab = 'summary'"
            >
              <div class="stat-card-body">
                <div class="stat-card-value">
                  ¥{{ formatAmount(depreciationSummary?.totalNetValue || 0) }}
                </div>
                <div class="stat-card-label">
                  资产净值
                </div>
              </div>
              <LineChartOutlined class="stat-card-icon" />
            </div>
            <div
              class="stat-card stat-count"
              @click="activeTab = 'summary'"
            >
              <div class="stat-card-body">
                <div class="stat-card-value">
                  {{ depreciationSummary?.assetCount || 0 }}
                </div>
                <div class="stat-card-label">
                  资产数量
                </div>
              </div>
              <FileTextOutlined class="stat-card-icon" />
            </div>
          </div>

          <!-- Tabs -->
          <a-card class="report-tabs-card">
            <PageTabs
              v-model:active-key="activeTab"
              :tabs="PAGE_TABS"
            >
              <a-tab-pane
                key="summary"
                tab="折旧汇总"
              >
                <BillTableList
                  :columns="depreciationVxeColumns"
                  :data-source="monthlyData"
                  :loading="loading"
                  row-key="period"
                  :pagination="false as any"
                  :show-toolbar="false"
                  :selectable="false"
                  :show-add="false"
                  :show-search="false"
                  :show-export="false"
:show-batch-delete="false"
                >
                  <template #empty>
                    <div class="tab-empty">
                      <InboxOutlined
                        v-if="!loading"
                        class="tab-empty-icon"
                      />
                      <p
                        v-if="!loading"
                        class="tab-empty-text"
                      >
                        暂无折旧汇总数据
                      </p>
                    </div>
                  </template>
                </BillTableList>
              </a-tab-pane>

              <a-tab-pane
                key="ledger"
                tab="资产台账"
              >
                <a-form
                  layout="inline"
                  style="margin-bottom: 16px"
                >
                  <a-form-item label="资产编码">
                    <a-input
                      v-model:value="ledgerParams.assetCode"
                      placeholder="资产编码"
                      allow-clear
                      size="small"
                    />
                  </a-form-item>
                  <a-form-item label="部门">
                    <a-input
                      v-model:value="ledgerParams.departmentId"
                      placeholder="部门ID"
                      allow-clear
                      size="small"
                    />
                  </a-form-item>
                  <a-form-item>
                    <a-button
                      v-permission="'erp:fixed-asset:report:query'"
                      type="primary"
                      @click="fetchLedger"
                    >
                      查询
                    </a-button>
                  </a-form-item>
                </a-form>
                <BillTableList
                  :columns="ledgerVxeColumns"
                  :data-source="ledgerData"
                  :loading="ledgerLoading"
                  row-key="assetCode"
                  :pagination="{ pageSize: 10 } as any"
                  :show-toolbar="false"
                  :selectable="false"
                  :show-add="false"
                  :show-search="false"
                  :show-export="false"
:show-batch-delete="false"
                />
              </a-tab-pane>

              <a-tab-pane
                key="age"
                tab="账龄分析"
              >
                <a-row
                  :gutter="16"
                  style="margin-bottom: 16px"
                >
                  <a-col :span="12">
                    <a-card title="按账龄分布">
                      <v-chart
                        :option="ageChartOption"
                        style="height: 350px"
                        autoresize
                      />
                    </a-card>
                  </a-col>
                  <a-col :span="12">
                    <a-card title="账龄明细">
                      <BillTableList
                        :columns="ageVxeColumns"
                        :data-source="ageData"
                        :loading="ageLoading"
                        row-key="label"
                        :pagination="false as any"
                        :show-toolbar="false"
                        :selectable="false"
                        :show-add="false"
                        :show-search="false"
                        :show-export="false"
:show-batch-delete="false"
                      >
                        <template #empty>
                          <div class="tab-empty">
                            <InboxOutlined
                              v-if="!ageLoading"
                              class="tab-empty-icon"
                            />
                            <p
                              v-if="!ageLoading"
                              class="tab-empty-text"
                            >
                              暂无账龄数据
                            </p>
                          </div>
                        </template>
                      </BillTableList>
                    </a-card>
                  </a-col>
                </a-row>
              </a-tab-pane>

              <a-tab-pane
                key="category"
                tab="分类汇总"
              >
                <a-row :gutter="16">
                  <a-col :span="12">
                    <a-card title="分类资产分布">
                      <v-chart
                        :option="categoryChartOption"
                        style="height: 350px"
                        autoresize
                      />
                    </a-card>
                  </a-col>
                  <a-col :span="12">
                    <a-card title="分类明细">
                      <BillTableList
                        :columns="categoryVxeColumns"
                        :data-source="categoryData"
                        :loading="categoryLoading"
                        row-key="categoryId"
                        :pagination="false as any"
                        :show-toolbar="false"
                        :selectable="false"
                        :show-add="false"
                        :show-search="false"
                        :show-export="false"
:show-batch-delete="false"
                      >
                        <template #empty>
                          <div class="tab-empty">
                            <InboxOutlined
                              v-if="!categoryLoading"
                              class="tab-empty-icon"
                            />
                            <p
                              v-if="!categoryLoading"
                              class="tab-empty-text"
                            >
                              暂无分类汇总数据
                            </p>
                          </div>
                        </template>
                      </BillTableList>
                    </a-card>
                  </a-col>
                </a-row>
              </a-tab-pane>
            </PageTabs>
          </a-card>
        </template>
      </div>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, onUnmounted, computed } from 'vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import { reportApi } from '@/api/fixed-asset'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { PieChart, BarChart, LineChart } from 'echarts/charts'
import { TitleComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import {
  DollarOutlined, CalculatorOutlined, LineChartOutlined, FileTextOutlined,
  SyncOutlined, ReloadOutlined, WarningOutlined, InboxOutlined
} from '@ant-design/icons-vue'
import { message } from 'ant-design-vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import PageTabs from '@/components/PageTabs/PageTabs.vue'

use([CanvasRenderer, PieChart, BarChart, LineChart, TitleComponent, TooltipComponent, LegendComponent])

// ── 防抖工具 ────────────────────────────────────────────
const clickLocks = new Map<string, boolean>()
function debounceClick(key: string, fn: (...args: any[]) => any) {
  return (...args: any[]) => {
    if (clickLocks.get(key)) return
    clickLocks.set(key, true)
    try { fn(...args) } finally { setTimeout(() => clickLocks.delete(key), 300) }
  }
}

const PAGE_TABS = [
  { key: 'summary', label: '折旧汇总' },
  { key: 'ledger', label: '资产台账' },
  { key: 'age', label: '账龄分析' },
  { key: 'category', label: '分类汇总' },
]

const activeTab = ref('summary')
const loading = ref(false)
const ledgerLoading = ref(false)
const ageLoading = ref(false)
const categoryLoading = ref(false)
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
const refreshLoading = ref(false)
const hasError = ref(false)
let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

const depreciationSummary = ref<any>({})
const monthlyData = ref([])
const ledgerData = ref([])
const ageData = ref([])
const categoryData = ref([])

const ledgerParams = reactive({
  assetCode: undefined as string | undefined,
  departmentId: undefined as string | undefined,
})

const depreciationVxeColumns = [
  { field: 'period', title: '期间' },
  { field: 'count', title: '折旧笔数' },
  { field: 'totalAmount', title: '折旧金额' },
]

const formatAmountCell = ({ cellValue }: any) => cellValue != null ? '¥' + Number(cellValue).toLocaleString('zh-CN', { minimumFractionDigits: 2 }) : '¥0.00'

const ledgerVxeColumns = [
  { field: 'assetCode', title: '资产编码' },
  { field: 'assetName', title: '资产名称' },
  { field: 'categoryName', title: '分类' },
  { field: 'originalValue', title: '原值', align: 'right', formatter: formatAmountCell },
  { field: 'accumulatedDepreciation', title: '累计折旧', align: 'right', formatter: formatAmountCell },
  { field: 'netValue', title: '净值', align: 'right', formatter: formatAmountCell },
  { field: 'status', title: '状态' },
  { field: 'departmentName', title: '部门' },
  { field: 'custodianName', title: '保管人' },
]

const ageVxeColumns = [
  { field: 'label', title: '账龄区间' },
  { field: 'count', title: '资产数量' },
  { field: 'originalValue', title: '原值', align: 'right', formatter: formatAmountCell },
  { field: 'netValue', title: '净值', align: 'right', formatter: formatAmountCell },
]

const categoryVxeColumns = [
  { field: 'categoryName', title: '分类名称' },
  { field: 'count', title: '资产数量' },
  { field: 'originalValue', title: '原值', align: 'right', formatter: formatAmountCell },
  { field: 'netValue', title: '净值', align: 'right', formatter: formatAmountCell },
]

function formatAmount(amount: number): string {
  return amount?.toLocaleString?.('zh-CN', { minimumFractionDigits: 2 }) || '0.00'
}

const ageChartOption = computed(() => ({
  title: { text: '资产账龄分析', left: 'center' },
  tooltip: { trigger: 'axis' },
  xAxis: { type: 'category', data: ageData.value.map((d: any) => d.label) },
  yAxis: { type: 'value', name: '金额' },
  series: [
    {
      name: '原值',
      type: 'bar',
      data: ageData.value.map((d: any) => d.originalValue),
    },
    {
      name: '净值',
      type: 'bar',
      data: ageData.value.map((d: any) => d.netValue),
    },
  ],
}))

const categoryChartOption = computed(() => ({
  title: { text: '分类资产分布', left: 'center' },
  tooltip: { trigger: 'item', formatter: '{b}: {c} ({d}%)' },
  series: [
    {
      type: 'pie',
      radius: ['40%', '70%'],
      data: categoryData.value.map((d: any) => ({
        name: d.categoryName,
        value: d.count,
      })),
      emphasis: {
        itemStyle: { shadowBlur: 10, shadowOffsetX: 0, shadowColor: 'rgba(0, 0, 0, 0.5)' },
      },
    },
  ],
}))

function handleParentCreate() {
  // 报表页面无新增功能，仅占位
}

function handleKeydown(e: KeyboardEvent) {
  const tag = (e.target as HTMLElement)?.tagName
  const isInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
  if (e.key === 'F5' && !e.ctrlKey && !e.metaKey && !isInput) {
    e.preventDefault()
    debounceClick('refresh', handleRefresh)()
  }
}

onMounted(() => {
  fetchDepreciationSummary()
  fetchAgeAnalysis()
  fetchCategorySummary()
  window.addEventListener('fixed-asset:create', handleParentCreate)
  window.addEventListener('fixed-asset:refresh', handleRefresh)
  autoRefreshCountdown.value = 30
  refreshTimer = setInterval(() => {
    fetchDepreciationSummary()
    fetchAgeAnalysis()
    fetchCategorySummary()
    autoRefreshCountdown.value = 30
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
  document.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  window.removeEventListener('fixed-asset:create', handleParentCreate)
  window.removeEventListener('fixed-asset:refresh', handleRefresh)
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
  document.removeEventListener('keydown', handleKeydown)
})

defineExpose({ handleQuery: handleRefresh })

function handleRefresh() {
  refreshLoading.value = true
  hasError.value = false
  Promise.all([
    fetchDepreciationSummary(),
    fetchAgeAnalysis(),
    fetchCategorySummary(),
  ]).catch(() => {
    hasError.value = true
    console.warn('[报表统计] 刷新数据失败')
  }).finally(() => {
    lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
    refreshLoading.value = false
  })
}

function fetchDepreciationSummary(): Promise<any> {
  loading.value = true
  return reportApi.getDepreciationSummary().then((res: any) => {
    const data = res.data?.[0]
    if (data) {
      depreciationSummary.value = data
      monthlyData.value = data.monthlyData || []
    }
  }).catch(() => {
    console.warn('[报表统计] 加载折旧汇总失败')
    message.error('加载折旧汇总失败')
  }).finally(() => {
    loading.value = false
  })
}

function fetchLedger() {
  ledgerLoading.value = true
  const params: any = {}
  if (ledgerParams.assetCode) params.assetCode = ledgerParams.assetCode
  if (ledgerParams.departmentId) params.departmentId = ledgerParams.departmentId

  reportApi.getAssetLedger(params).then((res: any) => {
    ledgerData.value = res.data || []
  }).catch(() => {
    console.warn('[报表统计] 加载资产台账失败')
    message.error('加载资产台账失败')
  }).finally(() => {
    ledgerLoading.value = false
  })
}

function fetchAgeAnalysis(): Promise<any> {
  ageLoading.value = true
  return reportApi.getAgeAnalysis().then((res: any) => {
    ageData.value = res.data || []
  }).catch(() => {
    console.warn('[报表统计] 加载账龄分析失败')
    message.error('加载账龄分析失败')
  }).finally(() => {
    ageLoading.value = false
  })
}

function fetchCategorySummary(): Promise<any> {
  categoryLoading.value = true
  return reportApi.getCategorySummary().then((res: any) => {
    categoryData.value = res.data || []
  }).catch(() => {
    console.warn('[报表统计] 加载分类汇总失败')
    message.error('加载分类汇总失败')
  }).finally(() => {
    categoryLoading.value = false
  })
}

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }
</script>

<style scoped>
.report-page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.report-page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.report-page-header-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  margin: 0;
}
.report-page-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.update-time {
  font-size: 12px;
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

.report-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 16px;
}

/* 统计卡片 */
.stat-cards {
  display: flex;
  gap: 16px;
  background: var(--surface, #fff);
  border-radius: 8px;
  margin-bottom: 16px;
}

.stat-card {
  flex: 1;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 16px;
  border-radius: 8px;
  cursor: pointer;
  transition: transform 0.2s, box-shadow 0.2s;
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.1);
}

.stat-original { background: linear-gradient(135deg, #e6f7ff 0%, #bae7ff 100%); }
.stat-depreciation { background: linear-gradient(135deg, #fff7e6 0%, #ffe7ba 100%); }
.stat-net { background: linear-gradient(135deg, #f6ffed 0%, #d9f7be 100%); }
.stat-count { background: linear-gradient(135deg, #f9f0ff 0%, #efdbff 100%); }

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

/* Tabs Card */
.report-tabs-card {
  flex: 1;
  min-height: 0;
}

:deep(.ant-card-body) {
  height: 100%;
  display: flex;
  flex-direction: column;
}

:deep(.ant-tabs) {
  flex: 1;
  display: flex;
  flex-direction: column;
}

:deep(.ant-tabs-content) {
  flex: 1;
}

:deep(.ant-tabs-tabpane) {
  height: 100%;
}

/* Tab 空状态 */
.tab-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 32px 0;
}
.tab-empty-icon {
  font-size: 36px;
  color: #d9d9d9;
}
.tab-empty-text {
  color: var(--text-3, #64748b);
  margin-top: 8px;
  font-size: 13px;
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
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px; line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) { line-height: 26px; }
:deep(.ant-input-number-sm input) { height: 26px; }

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

/* ── vxe-table 表头边框 ──────────────────────── */
:deep(.vxe-table--header-border) {
  border-bottom: 2px solid var(--border-subtle, #eef2f7) !important;
}

/* ── 空状态容器 ──────────────────────── */
:deep(.empty-state-wrapper) {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 48px 24px;
  min-height: 200px;
}

</style>
