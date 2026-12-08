<template>
  <div class="home-page">
    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <div class="home-content">
        <div class="user-info">
          <van-image
            round
            width="48"
            height="48"
            :src="userStore.user?.avatar || defaultAvatar"
          />
          <div class="user-detail">
            <div class="user-name">{{ userStore.user?.nickname || '用户' }}</div>
            <div class="user-role">{{ userStore.user?.roles?.[0] || '—' }}</div>
          </div>
          <van-icon
            name="bell"
            size="24"
            class="notice-bell"
            role="button"
            tabindex="0"
            aria-label="消息通知"
            :badge="notificationCount"
            @click="goNotification"
            @keyup.enter="goNotification"
          />
        </div>

        <van-grid :column-num="4" class="quick-actions">
          <van-grid-item
            v-for="action in quickActions"
            :key="action.name"
            :icon="action.icon"
            :text="action.text"
            :badge="action.name === 'approval' ? (notificationCount || '') : action.badge"
            @click="handleQuickAction(action)"
          />
        </van-grid>

        <div class="dashboard-cards">
          <div class="card-title">今日概览</div>
          <van-grid :column-num="2" :border="false">
            <van-grid-item v-for="item in dashboardData" :key="item.label">
              <div class="stat-card">
                <div class="stat-value">{{ item.value }}</div>
                <div class="stat-label">{{ item.label }}</div>
                <!-- 只有拿到真实趋势才渲染；trend 为 null（无数据/后端 NO_TREND）时整块隐藏 -->
                <div
                  v-if="item.trend !== null"
                  class="stat-trend"
                  :class="item.trend > 0 ? 'up' : 'down'"
                >
                  <van-icon :name="item.trend > 0 ? 'arrow-up' : 'arrow-down'" />
                  {{ Math.abs(item.trend ?? 0) }}%
                </div>
              </div>
            </van-grid-item>
          </van-grid>
        </div>

        <div class="pending-section">
          <div class="section-header">
            <span class="card-title">待办事项</span>
            <van-button size="small" plain type="primary" @click="goApproval">
              查看全部
            </van-button>
          </div>
          <van-list
            v-model:loading="pendingLoading"
            :finished="pendingFinished"
            finished-text="没有更多了"
            @load="loadPending"
          >
            <van-cell
              v-for="item in pendingList"
              :key="item.id"
              :title="item.title"
              :label="item.createTime"
              is-link
              @click="goApprovalDetail(item)"
            >
              <template #icon>
                <van-tag :type="getApprovalType(item.type)">{{ item.typeLabel }}</van-tag>
              </template>
            </van-cell>
          </van-list>
        </div>

        <div class="chart-section">
          <div class="card-title">销售趋势</div>
          <div ref="salesChartRef" class="chart-container"></div>
        </div>

        <div class="recent-orders">
          <div class="section-header">
            <span class="card-title">最近订单</span>
            <van-button size="small" plain type="primary" @click="goOrder">
              查看全部
            </van-button>
          </div>
          <van-cell-group inset>
            <van-cell
              v-for="order in recentOrders"
              :key="order.id"
              :title="order.orderNo"
              :label="order.customerName"
              is-link
              @click="goOrderDetail(order)"
            >
              <template #value>
                <span class="order-amount">¥{{ order.amount }}</span>
              </template>
              <template #icon>
                <van-tag :type="getOrderStatusType(order.status)">
                  {{ order.statusLabel }}
                </van-tag>
              </template>
            </van-cell>
          </van-cell-group>
        </div>
      </div>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { api } from '@/api'
import { workflowApi, resolveStatusLabel } from '@/api/workflow'
import type { WorkflowInstance } from '@/api/workflow'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

// 按需注册，避免整包引入 echarts
echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer])
import { CHART_COLORS, CHART_SERIES } from '@ai-ready/styles/chart-theme'

const router = useRouter()
const userStore = useUserStore()

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const refreshing = ref(false)
const notificationCount = ref(0)
const pendingLoading = ref(false)
const pendingFinished = ref(false)
const salesChartRef = ref<HTMLElement>()

const quickActions = reactive([
  { name: 'approval', icon: 'todo-list-o', text: '审批', badge: '' },
  { name: 'customer', icon: 'friends-o', text: '客户', badge: '' },
  { name: 'order', icon: 'orders-o', text: '订单', badge: '' },
  { name: 'dashboard', icon: 'chart-trending-o', text: '看板', badge: '' },
  { name: 'notification', icon: 'bell', text: '消息', badge: '' },
  { name: 'users', icon: 'manager-o', text: '用户', badge: '' },
  { name: 'more', icon: 'apps-o', text: '更多', badge: '' }
])

/**
 * 四项均对应 DashboardController:41 `GET /api/dashboard/stats` 的真实字段，不再使用后端不存在的「今日订单数/新增客户」。
 * trend 为 null 表示「没有可展示的环比」—— 模板据此整块隐藏箭头与百分比。
 */
const dashboardData = ref<Array<{ label: string; value: string; trend: number | null }>>([
  { label: '今日销售额', value: '--', trend: null },
  { label: '今日采购额', value: '--', trend: null },
  { label: '待审批', value: '--', trend: null },
  { label: '库存预警', value: '--', trend: null }
])

/**
 * 取真实趋势值：后端 `metric()` 用 0 表示「昨日为 0，无法计算环比」
 * （DashboardController.NO_TREND），不是「增长 0%」，因此归一化为 null 隐藏。
 */
const trendOf = (v: any): number | null => {
  if (v === undefined || v === null || v === '') return null
  const n = Number(v)
  return Number.isFinite(n) && n !== 0 ? n : null
}

const pendingList = ref<any[]>([])
const recentOrders = ref<any[]>([])
/** /api/dashboard/trend 返回的 { categories, series } */
const salesTrend = ref<any>(null)

onMounted(() => {
  loadDashboardData()
  initSalesChart()
})

const onRefresh = async () => {
  await loadDashboardData()
  refreshing.value = false
}

const loadDashboardData = async () => {
  // KPI：DashboardController:41 /api/dashboard/stats（Result<Map>，字段在 data）
  try {
    const res: any = await api.dashboard.getKpiData()
    const d = res?.data ?? {}
    const money = (v: any) => (v === undefined || v === null ? '--' : `¥${Number(v).toLocaleString()}`)
    dashboardData.value[0].value = money(d.todaySales?.value)
    dashboardData.value[0].trend = trendOf(d.todaySales?.trend)
    dashboardData.value[1].value = money(d.todayPurchase?.value)
    dashboardData.value[1].trend = trendOf(d.todayPurchase?.trend)
    dashboardData.value[2].value = d.pendingApprovals !== undefined ? String(d.pendingApprovals.value ?? 0) : '--'
    dashboardData.value[3].value = d.stockAlerts !== undefined ? String(d.stockAlerts.value ?? 0) : '--'
  } catch { /* 加载失败保留占位符，不回落假数据 */ }

  // 待办：真实工作流端点（WorkflowController:302/358）
  try {
    notificationCount.value = await workflowApi.getPendingCount()
    const list: WorkflowInstance[] = await workflowApi.getPending({ pageSize: 5 })
    pendingList.value = list.map((inst) => ({
      id: inst.instanceId,
      title: inst.workflowName || inst.currentNodeName || '审批流程',
      type: inst.businessType === 'sale_order' ? 'sale' : 'purchase',
      typeLabel: inst.businessType === 'sale_order' ? '销售' : inst.businessType === 'purchase_order' ? '采购' : '审批',
      statusLabel: resolveStatusLabel(inst.status),
      createTime: inst.applyTime || ''
    }))
  } catch { pendingList.value = [] }

  // 最近订单：SaleOrderController:45 /api/erp/sale/order/page（ApiResponse<Page>，records 在 data 内）
  try {
    const orderRes: any = await api.order.getList({ pageNum: 1, pageSize: 3 })
    const records = orderRes?.data?.records ?? []
    recentOrders.value = (Array.isArray(records) ? records : []).map((o: any) => ({
      id: o.id,
      orderNo: o.orderNo,
      customerName: o.customerName || '',
      amount: Number(o.billAmount ?? 0).toLocaleString(),
      status: o.status,
      statusLabel: resolveOrderStatusLabel(o.status)
    }))
  } catch { recentOrders.value = [] }

  // 销售趋势：DashboardController:117 /api/dashboard/trend
  try {
    const trendRes: any = await api.dashboard.getSalesData()
    salesTrend.value = trendRes?.data ?? null
    applyChartData()
  } catch { salesTrend.value = null }
}

/** 销售订单状态 → 展示文案；口径抄自 SaleOrder.java:51「0-草稿 1-待审核 2-待发货 3-部分发货 4-发货完成 5-交易完成 6-已取消」 */
const resolveOrderStatusLabel = (status: any) => {
  const n = Number(status)
  const map: Record<number, string> = {
    0: '草稿',
    1: '待审核',
    2: '待发货',
    3: '部分发货',
    4: '发货完成',
    5: '交易完成',
    6: '已取消'
  }
  return map[n] || String(status ?? '-')
}

const loadPending = () => {
  pendingLoading.value = false
  pendingFinished.value = true
}

let chart: echarts.ECharts | null = null

const handleResize = () => {
  chart?.resize()
}

/** 用真实 /api/dashboard/trend 数据刷新图表（无数据时留空，不用假数据填充） */
const applyChartData = () => {
  if (!chart) return
  const categories: string[] = salesTrend.value?.categories ?? []
  const series = Array.isArray(salesTrend.value?.series)
    ? salesTrend.value.series.map((s: any) => ({ ...s, type: 'line', smooth: true }))
    : []
  chart.setOption({ xAxis: { data: categories }, series })
}

const initSalesChart = () => {
  if (!salesChartRef.value) return

  chart = echarts.init(salesChartRef.value)
  const option = {
    tooltip: {
      trigger: 'axis'
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    },
    color: CHART_SERIES,
    xAxis: {
      type: 'category',
      boundaryGap: false,
      axisLine: { lineStyle: { color: CHART_COLORS.axis } },
      axisLabel: { color: CHART_COLORS.label },
      data: [] as string[]
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: CHART_COLORS.axis } },
      axisLabel: { color: CHART_COLORS.label }
    },
    series: [] as any[]
  }
  chart.setOption(option)
  applyChartData()

  window.addEventListener('resize', handleResize)
}

const handleQuickAction = (action: any) => {
  switch (action.name) {
    case 'approval':
      router.push('/approval')
      break
    case 'customer':
      router.push('/customer')
      break
    case 'order':
      router.push('/order')
      break
    case 'dashboard':
      router.push('/dashboard')
      break
    case 'notification':
      router.push('/notification')
      break
    case 'users':
      router.push('/user')
      break
    case 'more':
      router.push('/more')
      break
  }
}

type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'default'

const getApprovalType = (type: string): TagType => {
  const types: Record<string, TagType> = {
    purchase: 'primary',
    sale: 'success',
    expense: 'warning',
    contract: 'success',
    leave: 'default'
  }
  return types[type] || 'default'
}

const getOrderStatusType = (status: string): TagType => {
  const types: Record<string, TagType> = {
    pending: 'warning',
    confirmed: 'primary',
    shipped: 'success',
    completed: 'success',
    cancelled: 'danger'
  }
  return types[status] || 'default'
}

// 铃铛进入真实站内消息（NotificationController），角标仍用待办数
const goNotification = () => router.push('/notification')
const goApproval = () => router.push('/approval')
const goApprovalDetail = (item: any) => router.push(`/approval/${item.id}`)
const goOrder = () => router.push('/order')
const goOrderDetail = (order: any) => router.push(`/order/${order.id}`)

onUnmounted(() => {
  window.removeEventListener('resize', handleResize)
  if (chart) {
    chart.dispose()
    chart = null
  }
})
</script>

<style scoped lang="scss">
.home-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.home-content {
  padding-bottom: calc(var(--van-tabbar-height, 54px) + var(--safe-area-bottom, 0px) + 8px);
}

.user-info {
  display: flex;
  align-items: center;
  padding: 16px;
  /* 固定品牌渐变：暗色下 brand-500 会变浅，白字会失去对比 */
  background: var(--brand-gradient);
  color: #fff;
  border-radius: 0 0 var(--radius-xl) var(--radius-xl);

  .user-detail {
    flex: 1;
    margin-left: 12px;

    .user-name {
      font-size: 16px;
      font-weight: 650;
      letter-spacing: var(--letter-spacing-tight);
    }

    .user-role {
      font-size: 12px;
      opacity: 0.85;
      margin-top: 4px;
    }
  }
}

.quick-actions {
  margin: 12px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.dashboard-cards {
  margin: 12px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
  padding: 12px;

  .stat-card {
    text-align: center;
    padding: 8px 0;

    .stat-value {
      font-size: 21px;
      font-weight: 650;
      color: var(--text-1);
      font-variant-numeric: tabular-nums;
      font-feature-settings: 'tnum' 1;
    }

    .stat-label {
      font-size: 12px;
      color: var(--text-3);
      margin-top: 4px;
    }

    .stat-trend {
      font-size: 12px;
      margin-top: 4px;

      &.up {
        color: var(--success-600);
      }

      &.down {
        color: var(--danger-600);
      }
    }
  }
}

.card-title {
  font-size: 15px;
  font-weight: 650;
  letter-spacing: var(--letter-spacing-tight);
  color: var(--text-1);
  margin-bottom: 12px;
}

.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.pending-section,
.recent-orders {
  margin: 12px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
  padding: 12px;
}

.chart-section {
  margin: 12px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
  padding: 12px;

  .chart-container {
    height: 200px;
  }
}

.order-amount {
  color: var(--danger-600);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}
</style>