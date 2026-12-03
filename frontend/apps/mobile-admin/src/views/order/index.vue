<template>
  <div class="order-page">
    <van-search
      v-model="searchText"
      placeholder="搜索订单号/客户名称"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-dropdown-menu>
      <van-dropdown-item v-model="filter.status" :options="statusOptions" title="订单状态" @change="reload" />
      <van-dropdown-item v-model="filter.dateRange" :options="dateRangeOptions" title="时间范围" @change="reload" />
    </van-dropdown-menu>

    <van-tabs v-model:active="activeTab" sticky @change="onTabChange" />

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="allOrders.length ? '没有更多了' : ''"
        @load="loadMore"
      >
        <!-- 首屏骨架：list 的首次 loading 期间避免整屏空白 -->
        <div v-if="loading && !allOrders.length" class="order-skeleton" aria-busy="true">
          <div v-for="i in 4" :key="i" class="order-skeleton-card">
            <van-skeleton title :row="3" />
          </div>
        </div>

        <order-list :orders="allOrders" @click="goDetail" />
        <van-empty v-if="!loading && !allOrders.length" description="暂无订单" />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api'

const router = useRouter()

const searchText = ref('')
const activeTab = ref(0)

const filter = reactive({
  // ⚠️ 默认必须是 -1（全部状态）：状态值域改成真实口径后，0 已经表示「草稿」，
  // 沿用旧默认值会让页面一进来就只看草稿单 —— 静默的筛选错。
  status: -1,
  dateRange: 0
})

/**
 * 2026-10-02 接线：本页原先的 `loadData()` 是**五条写死的假订单**
 * （SO20240115001 北京科技有限公司 ¥58,000 …），点了会走详情、看着像真的。
 * 现改读真实端点 `GET /api/erp/sale/order/page`（SaleOrderController:45）。
 *
 * 状态值域用真实口径：`0-草稿 1-待审核 2-待发货 3-部分发货 4-发货完成 5-交易完成 6-已取消`
 * （SaleOrder 实体注释）。**原先下拉里那套 1=待确认/2=已确认… 是自造的**，
 * 与后端状态码对不上 —— 拿着它去筛选必然查空，故一并按真实值域重列。
 */
const SALES_STATUS_OPTIONS = [
  { text: '全部状态', value: -1 },
  { text: '草稿', value: 0 },
  { text: '待审核', value: 1 },
  { text: '待发货', value: 2 },
  { text: '部分发货', value: 3 },
  { text: '发货完成', value: 4 },
  { text: '交易完成', value: 5 },
  { text: '已取消', value: 6 }
]

/** 真实状态码 → 本页 Tab 用的语义键（Tab 的筛选逻辑不动，只改喂给它的数据） */
const STATUS_KEY: Record<number, string> = {
  0: 'pending', 1: 'pending',
  2: 'confirmed', 3: 'confirmed',
  4: 'shipped',
  5: 'completed',
  6: 'cancelled'
}

const statusOptions = SALES_STATUS_OPTIONS

const dateRangeOptions = [
  { text: '全部时间', value: 0 },
  { text: '今天', value: 1 },
  { text: '本周', value: 2 },
  { text: '本月', value: 3 }
]

/** 时间范围 → [startDate, endDate]（后端收 yyyy-MM-dd 字符串） */
const dateRangeToParams = (range: number) => {
  if (!range) return {}
  const fmt = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const today = new Date()
  const end = fmt(today)
  if (range === 1) return { startDate: end, endDate: end }
  const start = new Date(today)
  // 本周从周一算（range=2），本月从 1 号算（range=3）
  if (range === 2) start.setDate(today.getDate() - ((today.getDay() + 6) % 7))
  else start.setDate(1)
  return { startDate: fmt(start), endDate: end }
}

const allOrders = ref<any[]>([])
const PAGE_SIZE = 10
const pageNum = ref(1)
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

/** Tab → 后端状态：全部/待处理(待审核)/待发货/已完成（部分发货归入待发货由后端返回，当前用 2 近似） */
const tabStatus = (): number | undefined => {
  if (filter.status >= 0) return filter.status
  return ({ 0: undefined, 1: 1, 2: 2, 3: 5 } as Record<number, number | undefined>)[activeTab.value]
}

const mapOrder = (o: any) => ({
  // 雪花 ID 必须以字符串承载，别经 Number（本仓有 JS 大整数精度丢精度的前车之鉴）
  id: o.id,
  orderNo: o.orderNo,
  customerName: o.customerName || '—',
  amount: o.billAmount === null || o.billAmount === undefined
    ? '—' : `¥${Number(o.billAmount).toLocaleString()}`,
  status: STATUS_KEY[Number(o.status)] || 'pending',
  statusLabel: o.statusName || SALES_STATUS_OPTIONS.find(s => s.value === Number(o.status))?.text || '—',
  createTime: o.orderDate || ''
})

/** 默认一页 10 条，滚动到底部加载下一页 */
const loadMore = async () => {
  loading.value = true
  try {
    const res: any = await api.order.getList({
      pageNum: pageNum.value,
      pageSize: PAGE_SIZE,
      orderNo: searchText.value || undefined,
      status: tabStatus(),
      ...dateRangeToParams(filter.dateRange)
    })
    // mobile-admin 的拦截器返回信封 { code, data }，records 在 data 内；
    // 首页「最近订单」已按这个口径解包，订单页原先只读 res.records 所以恒为空。
    const payload = res?.data ?? res
    const records = payload?.records ?? (Array.isArray(payload) ? payload : [])
    const mapped = records.map(mapOrder)
    allOrders.value = pageNum.value === 1 ? mapped : allOrders.value.concat(mapped)
    const total = Number(payload?.total ?? allOrders.value.length)
    finished.value = records.length === 0 || allOrders.value.length >= total
    if (!finished.value) pageNum.value += 1
  } catch (e) {
    console.warn('[移动端订单] 加载失败', e)
    finished.value = true
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

const reload = () => {
  pageNum.value = 1
  finished.value = false
  allOrders.value = []
  loadMore()
}

const onRefresh = () => reload()
const onSearch = () => reload()
const onCancel = () => {
  searchText.value = ''
  reload()
}
const onTabChange = () => reload()

const goDetail = (order: any) => {
  router.push(`/order/${order.id}`)
}
</script>

<script lang="ts">
import { defineComponent, h } from 'vue'
import { Cell, CellGroup, Tag, Icon } from 'vant'

const OrderList = defineComponent({
  name: 'OrderList',
  props: {
    orders: {
      type: Array,
      default: () => []
    }
  },
  emits: ['click'],
  setup(props, { emit }) {
    const getStatusType = (status: string) => {
      const types: Record<string, 'warning' | 'primary' | 'success' | 'danger' | 'default'> = {
        pending: 'warning',
        confirmed: 'primary',
        shipped: 'success',
        completed: 'success',
        cancelled: 'danger'
      }
      return types[status] || 'default'
    }

    return () => h('div', { class: 'order-list' }, [
      h(CellGroup, { inset: true }, () => 
        props.orders.map((order: any) => 
          h(Cell, {
            key: order.id,
            title: order.orderNo,
            label: order.createTime,
            isLink: true,
            onClick: () => emit('click', order)
          }, {
            icon: () => h('div', { class: 'order-icon' }, [
              h(Icon, { name: 'orders-o', size: '20' })
            ]),
            title: () => h('div', { class: 'order-title' }, [
              h('span', { class: 'order-no' }, order.orderNo),
              h(Tag, { type: getStatusType(order.status) }, () => order.statusLabel)
            ]),
            value: () => h('div', { class: 'order-value' }, [
              h('div', { class: 'order-amount' }, order.amount),
              h('div', { class: 'order-customer' }, order.customerName),
              // 件数改为「明细行数」：后端列表 DTO（SaleOrderListDTO）不返回商品件数，
              // 原来那行 `${order.itemCount}件商品` 接真数据后会恒显示 "undefined件商品"。
              // 有值才渲染，没有就不显示（不拿 0 冒充）。
              order.itemCount
                ? h('div', { class: 'order-items' }, `${order.itemCount}件商品`)
                : null
            ])
          })
        )
      )
    ])
  }
})

export default {
  components: { OrderList }
}
</script>

<style scoped lang="scss">
.order-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 80px;
}

.order-skeleton {
  padding: 12px;

  .order-skeleton-card {
    padding: 16px;
    margin-bottom: 12px;
    background: var(--surface);
    border-radius: var(--radius-lg, 14px);
  }
}

.order-list {
  padding-top: 12px;
}

:deep(.order-icon) {
  width: 40px;
  height: 40px;
  border-radius: var(--radius-control);
  background: var(--brand-50);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-right: 12px;
  color: var(--brand-500);
}

:deep(.order-title) {
  display: flex;
  align-items: center;
  gap: 8px;

  .order-no {
    font-size: 15px;
    font-weight: 500;
  }
}

:deep(.order-value) {
  text-align: right;

  .order-amount {
    font-size: 15px;
    font-weight: 600;
    color: var(--danger-500);
  }

  .order-customer {
    font-size: 12px;
    color: var(--text-2);
    margin-top: 4px;
  }

  .order-items {
    font-size: 12px;
    color: var(--text-3);
    margin-top: 2px;
  }
}
</style>