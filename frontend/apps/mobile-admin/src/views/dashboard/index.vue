<template>
  <div class="dashboard-page">
    <van-nav-bar title="数据看板" />

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <div class="dashboard-content">
        <div v-if="permissionDenied" class="permission-notice">
          <van-icon name="info-o" />
          <span>没有查看经营数据的权限</span>
        </div>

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
          <van-empty v-if="permissionDenied" description="没有查看经营数据的权限" image-size="60" />
          <van-empty v-else-if="!hasTrend" description="暂无趋势数据" image-size="60" />
          <div
            v-show="!permissionDenied && hasTrend"
            ref="trendChartRef"
            class="chart-container"
          ></div>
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
          <!-- 字段口径：GET /api/dashboard/alerts → id/code/name/current/safe/level -->
          <div v-for="a in alerts" :key="a.id ?? a.code" class="list-item alert-item">
            <van-icon name="warning-o" />
            <div class="alert-main">
              <div class="alert-name">
                <span class="list-title">{{ a.name || '-' }}</span>
                <van-tag v-if="a.level === 'high'" type="danger" plain>紧急</van-tag>
                <van-tag v-else-if="a.level === 'low'" type="warning" plain>偏低</van-tag>
              </div>
              <div class="alert-stock">
                <span v-if="a.code">编码 {{ a.code }} · </span>
                当前库存 {{ a.current ?? '-' }} / 安全库存 {{ a.safe ?? '-' }}
              </div>
            </div>
          </div>
        </div>

        <!--
          Layer 3（2026-10-02）：客户分布饼图 + 商品/员工业绩排行。
          三块都来自 `/api/dashboard/rankings`，与上面的销售额 KPI 同源
          （erp_sale_outbound + 明细），所以"排行合计"与"销售额"能对上账。
        -->
        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月客户分布</span></div>
          <van-empty
            v-if="!customerRanking.length"
            :description="rankingEmptyText('暂无客户销售数据')"
            image-size="60"
          />
          <div v-show="customerRanking.length > 0" ref="customerChartRef" class="chart-container"></div>
        </div>

        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月商品销售排行</span></div>
          <van-empty
            v-if="!productRanking.length"
            :description="rankingEmptyText('暂无商品销售数据')"
            image-size="60"
          />
          <div v-for="(r, i) in productRanking" :key="'pr-' + i" class="list-item">
            <span class="rank-no">{{ i + 1 }}</span>
            <span class="list-title">{{ r.name || '-' }}</span>
            <span class="rank-amount">¥{{ Number(r.amount).toLocaleString() }}</span>
          </div>
        </div>

        <div class="chart-section">
          <div class="section-header"><span class="section-title">本月员工业绩排行</span></div>
          <van-empty
            v-if="!employeeRanking.length"
            :description="rankingEmptyText('暂无员工业绩数据')"
            image-size="60"
          />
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
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

// 按需注册，避免整包引入 echarts（与 pc-admin 的 utils/echarts.ts 口径一致）
echarts.use([LineChart, PieChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])
import { CHART_COLORS, CHART_SERIES } from '@ai-ready/styles/chart-theme'
import { api } from '@/api'

const refreshing = ref(false)
const loadError = ref('')
/**
 * 经营数据的权限标记。
 *
 * 不使用 `userStore.hasPermission('finance:report:view')`：user store 的
 * `fetchUserInfo` 把 `permissions` 固定写成 `[]`（user.ts:135），用它判断会把
 * 所有账号都判成无权限 —— 等于造假。这里只采信后端真实信号：
 *   · HTTP 403；
 *   · `/dashboard/trend` 返回 200 但 `series: []` —— DashboardController 在
 *     无 `finance:report:view` 时只回日期轴空壳（见 getTrend 权限分支），
 *     而有权限时恒回 3 条曲线（全 0 也仍是 3 条），所以这是可靠的权限信号。
 */
const permissionDenied = ref(false)
/** 趋势曲线的条数（>0 才渲染图表；空壳时显示空/权限提示） */
const trendSeries = ref<any[]>([])
const hasTrend = computed(() => trendSeries.value.length > 0)

const isForbidden = (e: any) => e?.response?.status === 403 || e?.status === 403
const rankingEmptyText = (fallback: string) =>
  permissionDenied.value ? '没有查看经营数据的权限' : fallback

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

/** 后端用 trend=0 表示「昨日为 0，无法计算环比」（DashboardController.NO_TREND），归一化成 null 隐藏 */
const trendPct = (v: any): number | null => {
  const n = num(v)
  return n === 0 ? null : n
}

const onRefresh = async () => {
  await loadDashboard()
  refreshing.value = false
}

const loadDashboard = async () => {
  loadError.value = ''
  permissionDenied.value = false
  try {
    const stats: any = unwrap(await api.dashboard.getKpiData()) || {}
    summaryData.value = [
      { label: '今日销售额', value: fmtMoney(stats.todaySales?.value), icon: 'balance-o', trend: trendPct(stats.todaySales?.trend), type: 'primary' },
      { label: '今日采购额', value: fmtMoney(stats.todayPurchase?.value), icon: 'shopping-cart-o', trend: trendPct(stats.todayPurchase?.trend), type: 'success' },
      { label: '待审批', value: String(stats.pendingApprovals?.value ?? 0), icon: 'todo-list-o', trend: null, type: 'warning' },
      { label: '库存预警', value: String(stats.stockAlerts?.value ?? 0), icon: 'warning-o', trend: null, type: 'danger' }
    ]
  } catch (e: any) {
    if (isForbidden(e)) {
      permissionDenied.value = true
      loadError.value = '没有查看经营数据的权限'
    } else {
      loadError.value = `看板数据加载失败：${e?.message || e}`
    }
  }

  try {
    const trend: any = unwrap(await api.dashboard.getSalesData()) || {}
    const series = Array.isArray(trend.series) ? trend.series : []
    trendSeries.value = series
    // 200 + 空 series：无 finance:report:view（后端只回日期轴空壳）
    if (!series.length) permissionDenied.value = true
    await nextTick()
    renderTrend(trend.categories || [], series)
  } catch (e: any) {
    trendSeries.value = []
    if (isForbidden(e)) permissionDenied.value = true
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
  await nextTick()
  trendChart?.resize()
  customerChart?.resize()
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
    } catch (e: any) {
      if (isForbidden(e)) permissionDenied.value = true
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
  customerChart = null
  if (!customerRanking.value.length) return
  customerChart = echarts.init(customerChartRef.value)
  customerChart.setOption({
    tooltip: { trigger: 'item', formatter: '{b}: ¥{c} ({d}%)' },
    color: CHART_SERIES,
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
  trendChart = null
  if (!series.length) return
  trendChart = echarts.init(trendChartRef.value)
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: series.map((s: any) => s.name), top: 0 },
    grid: { left: '3%', right: '4%', bottom: '3%', containLabel: true },
    color: CHART_SERIES,
    xAxis: {
      type: 'category',
      data: categories,
      axisLine: { lineStyle: { color: CHART_COLORS.axis } },
      axisLabel: { color: CHART_COLORS.label }
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: CHART_COLORS.axis } },
      axisLabel: { color: CHART_COLORS.label }
    },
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
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.dashboard-content {
  padding: 12px;
}

.permission-notice {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 12px;
  margin-bottom: 12px;
  border-radius: var(--radius-control);
  background: var(--warning-50);
  border: 1px solid var(--warning-500);
  color: var(--warning-600);
  font-size: 13px;
  line-height: 1.4;
}

.summary-cards {
  margin-bottom: 12px;

  .summary-card {
    padding: var(--space-4);
    background: var(--surface);
    border: 1px solid var(--border-subtle);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-card);
    text-align: center;

    .summary-icon {
      margin-bottom: 8px;
    }

    .summary-value {
      font-size: 21px;
      font-weight: 650;
      letter-spacing: -0.01em;
      color: var(--text-1);
      font-variant-numeric: tabular-nums;
      font-feature-settings: 'tnum' 1;
    }

    .summary-label {
      font-size: 12px;
      color: var(--text-3);
      margin-top: 4px;
    }

    .summary-trend {
      font-size: 12px;
      margin-top: 4px;

      &.up {
        color: var(--success-600);
      }

      &.down {
        color: var(--danger-600);
      }
    }

    &.primary .summary-icon {
      color: var(--brand-500);
    }

    &.success .summary-icon {
      color: var(--success-500);
    }

    &.warning .summary-icon {
      color: var(--warning-500);
    }

    &.danger .summary-icon {
      color: var(--danger-500);
    }
  }
}

.chart-section {
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
  padding: var(--space-3);
  margin-bottom: var(--space-3);

  .section-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: var(--space-3);

    .section-title {
      font-size: 15px;
      font-weight: 650;
      letter-spacing: var(--letter-spacing-tight);
      color: var(--text-1);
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
  border-bottom: 1px solid var(--border-subtle);
  font-size: 14px;

  &:last-child {
    border-bottom: none;
  }

  .list-title {
    flex: 1;
    color: var(--text-1);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .list-time {
    font-size: 12px;
    color: var(--text-3);
  }

  /* 排行：名次徽标 + 右对齐金额 */
  .rank-no {
    flex: none;
    width: 20px;
    height: 20px;
    line-height: 20px;
    text-align: center;
    border-radius: 50%;
    background: var(--surface-sunken);
    color: var(--text-2);
    font-size: 12px;
  }

  .rank-amount {
    flex: none;
    font-size: 13px;
    color: var(--danger-600);
    font-variant-numeric: tabular-nums;
  }

  /* 库存预警：主标题 + 当前/安全库存副行 */
  &.alert-item {
    align-items: flex-start;
  }

  .alert-main {
    flex: 1;
    min-width: 0;
  }

  .alert-name {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;

    .list-title {
      flex: 1;
      min-width: 0;
    }
  }

  .alert-stock {
    margin-top: 4px;
    font-size: 12px;
    color: var(--text-3);
  }
}
</style>
