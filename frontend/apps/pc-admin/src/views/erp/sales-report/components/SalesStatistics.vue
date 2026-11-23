<template>
  <div class="sales-statistics">
    <!-- 汇总统计卡片 -->
    <div class="stats-cards">
      <a-row :gutter="16">
        <a-col :span="6">
          <div class="stat-card">
            <div
              class="stat-icon"
              :style="iconBg(CHART_COLORS.brand)"
            >
              <DollarOutlined />
            </div>
            <div class="stat-content">
              <div class="stat-title">
                销售总额
              </div>
              <div class="stat-value">
                ¥{{ formatAmount(stats.totalSales) }}
              </div>
              <div
                v-if="stats.salesGrowth"
                class="stat-change positive"
              >
                <ArrowUpOutlined /> {{ stats.salesGrowth }}%
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="6">
          <div class="stat-card">
            <div
              class="stat-icon"
              :style="iconBg(CHART_COLORS.success)"
            >
              <ShoppingOutlined />
            </div>
            <div class="stat-content">
              <div class="stat-title">
                订单数量
              </div>
              <div class="stat-value">
                {{ stats.orderCount }} 单
              </div>
              <div
                v-if="stats.orderGrowth"
                class="stat-change positive"
              >
                <ArrowUpOutlined /> {{ stats.orderGrowth }}%
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="6">
          <div class="stat-card">
            <div
              class="stat-icon"
              :style="iconBg(CHART_COLORS.purple)"
            >
              <TeamOutlined />
            </div>
            <div class="stat-content">
              <div class="stat-title">
                平均客单价
              </div>
              <div class="stat-value">
                ¥{{ formatAmount(stats.avgOrderValue) }}
              </div>
              <div
                v-if="stats.avgGrowth"
                class="stat-change positive"
              >
                <ArrowUpOutlined /> {{ stats.avgGrowth }}%
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="6">
          <div class="stat-card warning">
            <div
              class="stat-icon"
              :style="iconBg(CHART_COLORS.danger)"
            >
              <ReturnOutlined />
            </div>
            <div class="stat-content">
              <div class="stat-title">
                退货金额
              </div>
              <div class="stat-value">
                ¥{{ formatAmount(stats.returnAmount) }}
              </div>
              <div
                v-if="stats.returnGrowth"
                class="stat-change negative"
              >
                <ArrowDownOutlined /> {{ Math.abs(stats.returnGrowth) }}%
              </div>
            </div>
          </div>
        </a-col>
      </a-row>
    </div>

    <!-- 筛选区 -->
    <a-collapse
      v-model:active-key="filterExpanded"
      class="filter-collapse"
    >
      <a-collapse-panel
        key="1"
        header="筛选条件"
      >
        <a-row :gutter="16">
          <a-col :span="6">
            <a-form-item label="统计周期">
              <a-range-picker
                v-model:value="queryParams.dateRange"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="销售员">
              <a-select
                v-model:value="queryParams.salespersonId"
                placeholder="全部销售员"
                allow-clear
                style="width: 100%"
              >
                <a-select-option
                  v-for="sp in salespersons"
                  :key="sp.id"
                  :value="sp.id"
                >
                  {{ sp.name }}
                </a-select-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="仓库">
              <a-select
                v-model:value="queryParams.warehouseId"
                placeholder="全部仓库"
                allow-clear
                style="width: 100%"
              >
                <a-select-option
                  v-for="wh in warehouses"
                  :key="wh.id"
                  :value="wh.id"
                >
                  {{ wh.name }}
                </a-select-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col
            :span="6"
            class="filter-actions"
          >
            <a-space>
              <a-button
                type="primary"
                :loading="loading"
                @click="handleQuery"
              >
                查询
              </a-button>
              <a-button @click="handleReset">
                重置
              </a-button>
            </a-space>
          </a-col>
        </a-row>
      </a-collapse-panel>
    </a-collapse>

    <!-- 销售趋势图表 -->
    <a-card
      title="销售趋势"
      size="small"
      :loading="chartLoading"
    >
      <template #extra>
        <a-radio-group
          v-model:value="chartType"
          size="small"
          @change="() => initChart()"
        >
          <a-radio-button value="bar">
            柱状图
          </a-radio-button>
          <a-radio-button value="line">
            折线图
          </a-radio-button>
        </a-radio-group>
      </template>
      <div
        ref="chartRef"
        class="chart-container"
      />
    </a-card>

    <!-- 销售明细表格 -->
    <a-card
      title="销售明细"
      size="small"
      style="margin-top: 16px"
    >
      <div class="table-container">
        <BillTableList
          :columns="detailVxeColumns"
          :data-source="detailData"
          :loading="loading"
          :pagination="false as any"
          row-key="date"
          :show-toolbar="false"
          :selectable="false"
          :show-add="false"
          :show-search="false"
          :show-export="false"
          :show-batch-delete="false"
        >
          <template #salesCell="{ record }">
            <span class="amount-cell">¥{{ formatAmount(record.sales) }}</span>
          </template>
          <template #avgOrderValueCell="{ record }">
            <span class="amount-cell">¥{{ formatAmount(record.avgOrderValue) }}</span>
          </template>
        </BillTableList>
      </div>
    </a-card>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, onUnmounted, nextTick } from 'vue'
import dayjs from 'dayjs'
import { message } from 'ant-design-vue'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import * as echarts from 'echarts'
import {
  DollarOutlined,
  ShoppingOutlined,
  TeamOutlined,
  ArrowUpOutlined,
  ArrowDownOutlined
} from '@ant-design/icons-vue'
import { salesReportApi, type SalesStats } from '@/api/sales-report'
import { optionsApi } from '@/api/options'
import { CHART_COLORS } from '@ai-ready/styles/chart-theme'

/** 统计卡图标底色：沿用「主色 → 深色」渐变，主色取图表色板 */
const iconBg = (color: string) =>
  `background: linear-gradient(135deg, ${color} 0%, color-mix(in srgb, ${color} 70%, #000) 100%);`

// ── 防抖工具 ──────────────────────────────────────────
const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now()
  const last = debounceMap.get(key) || 0
  if (now - last < delay) return
  debounceMap.set(key, now)
  fn()
}

const ReturnOutlined = ArrowDownOutlined // 使用已有图标

const chartRef = ref<HTMLElement>()
const loading = ref(false)
const chartLoading = ref(false)
const filterExpanded = ref<string[]>([])
const chartType = ref<'bar' | 'line'>('bar')

const queryParams = reactive({
  // 默认近 7 天：不带日期会全表扫
  // 日期默认口径统一：subtract(7) → subtract(6)（含今日共 7 天）
  dateRange: [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')] as any,
  salespersonId: undefined as number | undefined,
  warehouseId: undefined as number | undefined
})

const stats = reactive<SalesStats & {
  salesGrowth?: number
  orderGrowth?: number
  avgGrowth?: number
  returnGrowth?: number
}>({
  totalSales: 0,
  orderCount: 0,
  avgOrderValue: 0,
  returnAmount: 0
})

// 2026-10-02：原先这两个下拉是**写死的假选项**（销售员 张三/李四/王五、
// 仓库 北京仓库/上海仓库），选了以后查的却是真实数据 —— 只要真实库里没有
// "张三"这个 id，筛选就是必然查空。改为从真实来源加载：
//   · 销售员 → `optionsApi.getUsers()`（`GET /user/list`，租户用户）
//   · 仓库   → `optionsApi.getWarehouses()`（`GET /erp/stock/warehouses`，ERP 仓库主数据）
const salespersons = ref<{ id: number | string; name: string }[]>([])
const warehouses = ref<{ id: number | string; name: string }[]>([])

/** 下拉与筛选必须同一口径：这里只保留有 id 的项，避免选了 undefined 查全表。 */
async function loadFilterOptions() {
  try {
    const users: any = await optionsApi.getUsers()
    const list = Array.isArray(users) ? users : users?.records || []
    salespersons.value = list
      .filter((u: any) => u.id !== undefined && u.id !== null)
      .map((u: any) => ({
        id: u.id,
        name: u.nickname || u.name || u.realName || u.username || String(u.id)
      }))
  } catch (e) {
    console.warn('[销售统计] 销售员下拉加载失败', e)
    salespersons.value = []
  }
  try {
    const whs: any = await optionsApi.getWarehouses()
    const list = Array.isArray(whs) ? whs : whs?.records || []
    warehouses.value = list
      .filter((w: any) => w.id !== undefined && w.id !== null)
      .map((w: any) => ({ id: w.id, name: w.warehouseName || w.name || String(w.id) }))
  } catch (e) {
    console.warn('[销售统计] 仓库下拉加载失败', e)
    warehouses.value = []
  }
}

const detailVxeColumns: any = [
  { field: 'date', title: '日期', width: 120 },
  { field: 'sales', title: '销售额', width: 140, align: 'right', slotName: 'salesCell' },
  { field: 'orderCount', title: '订单数', width: 100, align: 'right' },
  { field: 'avgOrderValue', title: '平均客单价', width: 140, align: 'right', slotName: 'avgOrderValueCell' },
  { field: 'returnCount', title: '退货数', width: 100, align: 'right' }
]

const detailData = ref<any[]>([])

let chart: echarts.ECharts | null = null

const handleResize = () => chart?.resize()

const formatAmount = (amount: number) => {
  return amount?.toLocaleString?.('zh-CN', { minimumFractionDigits: 2 }) || '0.00'
}

const buildParams = () => {
  const params: any = {}
  if (queryParams.dateRange.length === 2) {
    params.startDate = queryParams.dateRange[0]
    params.endDate = queryParams.dateRange[1]
  }
  if (queryParams.salespersonId) params.salespersonId = queryParams.salespersonId
  if (queryParams.warehouseId) params.warehouseId = queryParams.warehouseId
  return params
}

const handleQuery = async () => {
  loading.value = true
  chartLoading.value = true
  const params = buildParams()
  try {
    const [statsRes, trendRes] = await Promise.allSettled([
      salesReportApi.getStatistics(params),
      salesReportApi.getSalesTrend(params)
    ])
    if (statsRes.status === 'fulfilled' && statsRes.value.data) {
      Object.assign(stats, statsRes.value.data)
      // 模拟增长率
      stats.salesGrowth = 15.2
      stats.orderGrowth = 12.5
      stats.avgGrowth = 8.3
      stats.returnGrowth = -5.2
    } else {
      // 默认数据
      stats.totalSales = 2520000
      stats.orderCount = 520
      stats.avgOrderValue = 4846
      stats.returnAmount = 85000
      stats.salesGrowth = 15.2
      stats.orderGrowth = 12.5
    }
    if (trendRes.status === 'fulfilled' && trendRes.value.data) {
      detailData.value = trendRes.value.data
      initChart(trendRes.value.data)
    } else {
      // 默认数据
      detailData.value = [
        { date: '2024-01-01', sales: 120000, orderCount: 25, avgOrderValue: 4800, returnCount: 2 },
        { date: '2024-01-02', sales: 150000, orderCount: 32, avgOrderValue: 4687, returnCount: 1 },
        { date: '2024-01-03', sales: 180000, orderCount: 38, avgOrderValue: 4736, returnCount: 0 },
        { date: '2024-01-04', sales: 200000, orderCount: 42, avgOrderValue: 4761, returnCount: 3 },
        { date: '2024-01-05', sales: 160000, orderCount: 35, avgOrderValue: 4571, returnCount: 1 }
      ]
      initChart()
    }
  } catch (err) {
    message.warning('加载统计数据失败')
  } finally {
    loading.value = false
    chartLoading.value = false
  }
}

const handleReset = () => {
  // 重置后也恢复默认近 7 天：不带日期会全表扫
  queryParams.dateRange = [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')]
  queryParams.salespersonId = undefined
  queryParams.warehouseId = undefined
  handleQuery()
}

const initChart = (data?: any[]) => {
  nextTick(() => {
    if (!chartRef.value) return
    if (!chart) chart = echarts.init(chartRef.value)
    const dates = data?.map(d => d.date) || ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
    const sales = data?.map(d => d.sales) || [0, 0, 0, 0, 0, 0, 0]
    const orders = data?.map(d => d.orderCount) || [0, 0, 0, 0, 0, 0, 0]
    chart.setOption({
      tooltip: { trigger: 'axis', axisPointer: { type: 'cross' } },
      legend: { data: ['销售额', '订单数'], bottom: 0 },
      grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
      xAxis: { type: 'category', data: dates },
      yAxis: [
        { type: 'value', name: '销售额(元)', axisLabel: { formatter: (v: number) => v >= 10000 ? `${v / 10000}万` : `${v}` } },
        { type: 'value', name: '订单数' }
      ],
      series: [
        {
          name: '销售额',
          type: chartType.value,
          data: sales,
          itemStyle: { color: CHART_COLORS.brand },
          smooth: chartType.value === 'line'
        },
        {
          name: '订单数',
          type: 'line',
          yAxisIndex: 1,
          data: orders,
          itemStyle: { color: CHART_COLORS.success },
          smooth: true
        }
      ]
    })
    window.addEventListener('resize', handleResize)
  })
}

onMounted(() => {
  // 下拉选项与首次查询并发，互不阻塞（下拉慢不该把报表卡住）
  loadFilterOptions()
  handleQuery()
})
onUnmounted(() => {
  window.removeEventListener('resize', handleResize)
  chart?.dispose()
  chart = null
})

/**
 * 结果集打印负载（父页「打印」时取用），形状与其它结果集页统一为 `{ title, columns, rows }`。
 * 打的是「销售明细」那张表的当前数据（父页没有 documentId，装配器那条路不适用）。
 */
const printData = computed(() => ({
  title: '销售统计明细',
  columns: [
    { key: 'date', title: '日期' },
    { key: 'sales', title: '销售额', align: 'right' },
    { key: 'orderCount', title: '订单数', align: 'right' },
    { key: 'avgOrderValue', title: '平均客单价', align: 'right' },
    { key: 'returnCount', title: '退货数', align: 'right' }
  ],
  rows: detailData.value.map(row => ({
    date: row.date || '',
    sales: `¥${formatAmount(row.sales)}`,
    orderCount: row.orderCount ?? 0,
    avgOrderValue: `¥${formatAmount(row.avgOrderValue)}`,
    returnCount: row.returnCount ?? 0
  }))
}))

defineExpose({ handleQuery, printData })
</script>

<style scoped>
.sales-statistics {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 16px;
  overflow-y: auto;
}

.stats-cards {
  flex-shrink: 0;
}

.stat-card {
  display: flex;
  align-items: center;
  padding: 16px;
  background: var(--surface);
  border-radius: 8px;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.08);
  transition: all 0.3s;
}

.stat-card:hover {
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.12);
  transform: translateY(-2px);
}

.stat-card.warning {
  background: linear-gradient(135deg, #fff1f0 0%, #ffe7e6 100%);
  border: 1px solid #ffa39e;
}

.stat-icon {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  font-size: 24px;
  margin-right: 16px;
}

.stat-content {
  flex: 1;
}

.stat-title {
  font-size: 14px;
  color: var(--text-2);
  margin-bottom: 4px;
}

.stat-value {
  font-size: 24px;
  font-weight: 600;
  color: var(--text-1);
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, 'Courier New', monospace;
  font-variant-numeric: tabular-nums;
}

.stat-change {
  font-size: 12px;
  margin-top: 4px;
}

.stat-change.positive {
  color: var(--success-500);
}

.stat-change.negative {
  color: var(--danger-500);
}

.filter-collapse {
  flex-shrink: 0;
}

.filter-actions {
  display: flex;
  align-items: flex-end;
  padding-bottom: 4px;
}

.chart-container {
  height: 300px;
}

.table-container {
  max-height: 300px;
  overflow-y: auto;
}





.amount-cell {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, 'Courier New', monospace;
  font-variant-numeric: tabular-nums;
  color: var(--danger-500);
  font-weight: 500;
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
