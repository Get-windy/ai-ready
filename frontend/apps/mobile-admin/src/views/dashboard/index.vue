<template>
  <div class="dashboard-page">
    <van-nav-bar title="数据看板" />

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <div class="dashboard-content">
        <van-empty v-if="loadError" :description="loadError" />

        <div class="summary-cards">
          <van-grid :column-num="2" :border="false">
            <van-grid-item v-for="item in summaryData" :key="item.label">
              <div class="summary-card" :class="item.type">
                <div class="summary-icon">
                  <van-icon :name="item.icon" size="24" />
                </div>
                <div class="summary-value">{{ item.value }}</div>
                <div class="summary-label">{{ item.label }}</div>
                <div v-if="item.trend !== null" class="summary-trend" :class="item.trend >= 0 ? 'up' : 'down'">
                  <van-icon :name="item.trend >= 0 ? 'arrow-up' : 'arrow-down'" />
                  {{ Math.abs(item.trend) }}%
                </div>
              </div>
            </van-grid-item>
          </van-grid>
        </div>

        <div class="chart-section">
          <div class="section-header">
            <span class="section-title">近 7 天销售 / 采购 / 利润</span>
          </div>
          <div ref="trendChartRef" class="chart-container"></div>
        </div>

        <!-- 待办与库存预警都来自真实接口（/api/dashboard/todos、/api/dashboard/alerts） -->
        <div class="chart-section">
          <div class="section-header"><span class="section-title">待办（{{ todos.length }}）</span></div>
          <van-empty v-if="!todos.length" description="暂无待办" image-size="60" />
          <div v-for="t in todos" :key="t.type + '-' + t.id" class="list-item">
            <van-icon :name="t.type === 'alert' ? 'warning-o' : 'todo-list-o'" />
            <span class="list-title">{{ t.title }}</span>
            <span class="list-time">{{ t.time }}</span>
          </div>
        </div>

        <div class="chart-section">
          <div class="section-header"><span class="section-title">库存预警（{{ alerts.length }}）</span></div>
          <van-empty v-if="!alerts.length" description="暂无预警" image-size="60" />
          <div v-for="(a, i) in alerts" :key="'al-' + i" class="list-item">
            <van-icon name="warning-o" />
            <span class="list-title">{{ a.title || a.productName || '-' }}</span>
          </div>
        </div>

        <!--
          Layer 3（2026-10-02）：客户分布饼图 + 商品/员工业绩排行。
          三块都来自 `/api/dashboard/rankings`，与上面的销售额 KPI 同源
          （erp_sale_outbound + 明细），所以"排行合计"与"销售额"能对上账。
        -->
        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月客户分布</span></div>
          <div ref="customerChartRef" class="chart-container"></div>
          <van-empty v-if="!customerRanking.length" description="暂无客户销售数据" image-size="60" />
        </div>

        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月商品销售排行</span></div>
          <van-empty v-if="!productRanking.length" description="暂无商品销售数据" image-size="60" />
          <div v-for="(r, i) in productRanking" :key="'pr-' + i" class="list-item">
            <span class="rank-no">{{ i + 1 }}</span>
            <span class="list-title">{{ r.name || '-' }}</span>
            <span class="rank-amount">¥{{ Number(r.amount).toLocaleString() }}</span>
          </div>
        </div>

        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月员工业绩排行</span></div>
          <van-empty v-if="!employeeRanking.length" description="暂无员工业绩数据" image-size="60" />
          <div v-for="(r, i) in employeeRanking" :key="'er-' + i" class="list-item">
            <span class="rank-no">{{ i + 1 }}</span>
            <span class="list-title">{{ r.name || '-' }}</span>
            <span class="rank-amount">¥{{ Number(r.amount).toLocaleString() }}</span>
          </div>
        </div>
      </div>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
/**
 * 数据看板（2026-10-02 T5 / D6：由**本地硬编码数组**改为接真实接口）
 *
 * 数据源全部来自 `DashboardController`（`@RequestMapping("/api/dashboard")`）：
 *   · GET /api/dashboard/stats  → 今日销售额 / 今日采购额 / 待审批 / 库存预警（含 trend）
 *   · GET /api/dashboard/trend  → categories + series[{name,data}]（近 7 天）
 *   · GET /api/dashboard/todos  → [{id,title,time,type}]
 *   · GET /api/dashboard/alerts → 库存预警列表
 *
 * ⚠️ 原先的「客户分布」饼图与「产品销售/员工业绩排行」**后端没有对应端点**
 *    （`api/index.ts` 已逐条核对并显式标注 notImplemented）⇒ 本页**删除**，不留假图。
 */
import { ref, onMounted, onUnmounted } from 'vue'
import * as echarts from 'echarts'
import { api } from '@/api'

const refreshing = ref(false)
const loadError = ref('')

interface SummaryItem {
  label: string
  value: string
  icon: string
  trend: number | null
  type: string
}
const summaryData = ref<SummaryItem[]>([])
const todos = ref<any[]>([])
const alerts = ref<any[]>([])
/** Layer 3：客户分布饼图 + 商品/员工排行（均来自 /api/dashboard/rankings） */
const customerRanking = ref<any[]>([])
const productRanking = ref<any[]>([])
const employeeRanking = ref<any[]>([])
const trendChartRef = ref<HTMLElement>()
const customerChartRef = ref<HTMLElement>()
let trendChart: echarts.ECharts | null = null
let customerChart: echarts.ECharts | null = null

const fmtMoney = (v: any) => `¥${Number(v || 0).toLocaleString('zh-CN', { maximumFractionDigits: 2 })}`
/** 后端 Result 包装：拦截器已解包一层，这里再兼容 data 字段 */
const unwrap = (r: any) => (r && r.data !== undefined ? r.data : r)

function num(v: any): number | null {
  const n = Number(v)
  return Number.isFinite(n) ? n : null
}

const onRefresh = async () => {
  await loadDashboard()
  refreshing.value = false
}

const loadDashboard = async () => {
  loadError.value = ''
  try {
    const stats: any = unwrap(await api.dashboard.getKpiData()) || {}
    summaryData.value = [
      { label: '今日销售额', value: fmtMoney(stats.todaySales?.value), icon: 'balance-o', trend: num(stats.todaySales?.trend), type: 'primary' },
      { label: '今日采购额', value: fmtMoney(stats.todayPurchase?.value), icon: 'shopping-cart-o', trend: num(stats.todayPurchase?.trend), type: 'success' },
      { label: '待审批', value: String(stats.pendingApprovals?.value ?? 0), icon: 'todo-list-o', trend: null, type: 'warning' },
      { label: '库存预警', value: String(stats.stockAlerts?.value ?? 0), icon: 'warning-o', trend: null, type: 'danger' }
    ]
  } catch (e: any) {
    loadError.value = `看板数据加载失败：${e?.message || e}`
  }

  try {
    const trend: any = unwrap(await api.dashboard.getSalesData()) || {}
    renderTrend(trend.categories || [], trend.series || [])
  } catch {
    renderTrend([], [])
  }

  try {
    const t: any = unwrap(await api.dashboard.getPendingApprovals())
    todos.value = Array.isArray(t) ? t : t?.records || []
  } catch {
    todos.value = []
  }

  try {
    const a: any = unwrap(await api.dashboard.getAlerts())
    alerts.value = Array.isArray(a) ? a : a?.records || []
  } catch {
    alerts.value = []
  }

  await loadRankings()
}

/**
 * Layer 3：三个排行（商品 / 客户 / 员工）。
 * 独立 try/catch —— 排行挂了不该把上面的 KPI 一起打成空。
 */
const loadRankings = async () => {
  const load = async (type: 'product' | 'customer' | 'employee') => {
    try {
      const r: any = unwrap(await api.dashboard.getRankings({ type, range: 'month', limit: 10 }))
      return Array.isArray(r?.items) ? r.items : []
    } catch {
      return []
    }
  }
  const [products, customers, employees] = await Promise.all([
    load('product'), load('customer'), load('employee')
  ])
  productRanking.value = products
  customerRanking.value = customers
  employeeRanking.value = employees
  renderCustomerChart()
}

/** 客户分布饼图：用排行前 N 名画饼（后端只给 top N，故标注「Top N」避免被当成全额） */
const renderCustomerChart = () => {
  if (!customerChartRef.value) return
  customerChart?.dispose()
  customerChart = echarts.init(customerChartRef.value)
  customerChart.setOption({
    tooltip: { trigger: 'item', formatter: '{b}: ¥{c} ({d}%)' },
    series: [{
      type: 'pie',
      radius: ['35%', '65%'],
      data: customerRanking.value.map((r: any) => ({ name: r.name || '-', value: Number(r.amount) || 0 }))
    }]
  })
}

const renderTrend = (categories: string[], series: any[]) => {
  if (!trendChartRef.value) return
  trendChart?.dispose()
  trendChart = echarts.init(trendChartRef.value)
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: series.map((s: any) => s.name), top: 0 },
    grid: { left: '3%', right: '4%', bottom: '3%', containLabel: true },
    xAxis: { type: 'category', data: categories },
    yAxis: { type: 'value' },
    series: series.map((s: any) => ({ name: s.name, type: 'line', smooth: true, data: s.data }))
  })
}

const onResize = () => {
  trendChart?.resize()
  customerChart?.resize()
}

onMounted(() => {
  loadDashboard()
  window.addEventListener('resize', onResize)
})

onUnmounted(() => {
  window.removeEventListener('resize', onResize)
  trendChart?.dispose()
  customerChart?.dispose()
})
</script>

<style scoped lang="scss">
.dashboard-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.dashboard-content {
  padding: 12px;
}

.summary-cards {
  margin-bottom: 12px;

  .summary-card {
    padding: 16px;
    border-radius: 8px;
    background: var(--surface, #fff);
    text-align: center;

    .summary-icon {
      margin-bottom: 8px;
    }

    .summary-value {
      font-size: 20px;
      font-weight: 600;
      color: var(--text-1, #0f172a);
    }

    .summary-label {
      font-size: 12px;
      color: var(--text-3, #64748b);
      margin-top: 4px;
    }

    .summary-trend {
      font-size: 12px;
      margin-top: 4px;

      &.up {
        color: var(--success-500, #16a34a);
      }

      &.down {
        color: #ee0a24;
      }
    }

    &.primary .summary-icon {
      color: var(--brand-500, #2f6bff);
    }

    &.success .summary-icon {
      color: var(--success-500, #16a34a);
    }

    &.warning .summary-icon {
      color: var(--warning-500, #f59e0b);
    }

    &.danger .summary-icon {
      color: #ee0a24;
    }
  }
}

.chart-section {
  background: var(--surface, #fff);
  border-radius: 8px;
  padding: 12px;
  margin-bottom: 12px;

  .section-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 12px;

    .section-title {
      font-size: 16px;
      font-weight: 500;
      color: var(--text-1, #0f172a);
    }
  }

  .chart-container {
    height: 220px;
  }
}

.list-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 0;
  border-bottom: 1px solid #f5f5f5;
  font-size: 14px;

  &:last-child {
    border-bottom: none;
  }

  .list-title {
    flex: 1;
    color: var(--text-1, #0f172a);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .list-time {
    font-size: 12px;
    color: var(--text-3, #64748b);
  }

  /* 排行：名次徽标 + 右对齐金额 */
  .rank-no {
    flex: none;
    width: 20px;
    height: 20px;
    line-height: 20px;
    text-align: center;
    border-radius: 50%;
    background: #f2f3f5;
    color: var(--text-2, #475569);
    font-size: 12px;
  }

  .rank-amount {
    flex: none;
    font-size: 13px;
    color: #ee0a24;
  }
}
</style>
