<script setup lang="ts">
/**
 * 我的订单。
 *
 * 2026-11-20 对齐后端契约：
 *  - 查询参数是 `orderStatus`（不是 status），取值 PENDING_PAYMENT/SHIPPED/COMPLETED；
 *  - 列表项 OrderListDTO 只有 id/orderNo/totalAmount/payAmount/orderStatus/createdAt/itemCount，
 *    **没有 items**，所以列表不展示商品缩略图（详情页才有明细）。
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Tabs, Tab, Card, Button, Tag, Empty, showLoadingToast, showToast, closeToast } from 'vant'
import { api, type OrderInfo, type OfflinePayment } from '@/api'
import { pageRecords } from '@/utils/product'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const activeTab = ref('all')

interface NormalizedOrder extends OrderInfo {
  totalAmount: number
  status: string
  itemCount: number
}

const orders = ref<NormalizedOrder[]>([])
const paymentMap = ref<Record<string, OfflinePayment>>({})

const tabs = [
  { name: 'all', title: '全部' },
  { name: 'pending', title: '待付款' },
  { name: 'shipped', title: '待收货' },
  { name: 'completed', title: '已完成' }
]

/** 页面 Tab → 后端 orderStatus（缺省不传 = 全部） */
const statusParam: Record<string, string | undefined> = {
  all: undefined,
  pending: 'PENDING_PAYMENT',
  shipped: 'SHIPPED',
  completed: 'COMPLETED'
}

const statusMap: Record<string, { label: string; color: string }> = {
  pending: { label: '待付款', color: 'var(--warning-500)' },
  paid: { label: '待发货', color: 'var(--brand-500)' },
  shipped: { label: '待收货', color: 'var(--success-500)' },
  completed: { label: '已完成', color: 'var(--text-3)' },
  cancelled: { label: '已取消', color: 'var(--text-3)' }
}

/** 后端订单状态（PENDING_PAYMENT/PAID/...）→ 展示键 */
const toUiStatus = (raw?: string): string => {
  const map: Record<string, string> = {
    PENDING_PAYMENT: 'pending',
    PAID: 'paid',
    APPROVED: 'paid',
    SHIPPED: 'shipped',
    COMPLETED: 'completed',
    CANCELLED: 'cancelled',
    REJECTED: 'cancelled'
  }
  return map[raw ?? ''] || 'pending'
}

const filteredOrders = computed(() =>
  activeTab.value === 'all'
    ? orders.value
    : orders.value.filter(o => o.status === activeTab.value)
)

const paymentOf = (order: NormalizedOrder): OfflinePayment | undefined =>
  paymentMap.value[String(order.id)]

const paymentStatusText = (order: NormalizedOrder): string => {
  const p = paymentOf(order)
  if (p?.statusText) return p.statusText
  const map: Record<string, string> = {
    PENDING: '待财务确认',
    CONFIRMED: '已确认收款',
    CANCELLED: '已取消'
  }
  return map[p?.status ?? ''] || ''
}

const fmtTime = (value?: string) =>
  value ? String(value).replace('T', ' ').slice(0, 16) : ''

const errMessage = (err: any, fallback: string) =>
  err?.response?.data?.message || err?.response?.data?.msg || err?.message || fallback

onMounted(async () => {
  if (!userStore.isLoggedIn) {
    router.push('/login')
    return
  }
  loadOrders()
})

const loadOrders = async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const params: Record<string, any> = { page: 1, size: 50 }
    const status = statusParam[activeTab.value]
    if (status) params.orderStatus = status

    const res: any = await api.order.getList(params)
    orders.value = pageRecords(res).map((o: any) => ({
      id: o.id,
      orderNo: o.orderNo,
      orderStatus: o.orderStatus,
      createdAt: o.createdAt,
      // payAmount 与 totalAmount 后端当前同值；优先用 payAmount
      totalAmount: Number(o.payAmount ?? o.totalAmount ?? 0),
      itemCount: Number(o.itemCount ?? 0),
      status: toUiStatus(o.orderStatus)
    }))
    void loadPayments(orders.value)
  } catch (err: any) {
    console.warn('[订单列表] 加载失败', errMessage(err, '未知错误'))
    orders.value = []
    showToast(errMessage(err, '订单加载失败'))
  } finally {
    closeToast()
  }
}

/**
 * 只为「待付款」订单查最近一张支付单，用来显示"待财务确认"。
 * 状态一律来自后端；查询失败只是不显示该标签，不影响订单列表。
 */
const loadPayments = async (list: NormalizedOrder[]) => {
  const pending = list.filter(o => o.status === 'pending' && o.id != null)
  if (pending.length === 0) {
    paymentMap.value = {}
    return
  }
  const results = await Promise.allSettled(
    pending.map(o => api.payment.getLatestByOrder(String(o.id)))
  )
  const map: Record<string, OfflinePayment> = {}
  results.forEach((result, index) => {
    if (result.status === 'fulfilled') {
      const body: any = result.value
      const payment: OfflinePayment | null = body?.data ?? null
      if (payment) map[String(pending[index].id)] = payment
    }
  })
  paymentMap.value = map
}

const handleTabChange = () => {
  orders.value = []
  loadOrders()
}

const handleViewDetail = (order: NormalizedOrder) => {
  router.push(`/order/${order.id}`)
}

const handlePay = (order: NormalizedOrder) => {
  router.push({ path: `/order/${order.id}`, query: { pay: '1' } })
}

const handleCancel = async (order: NormalizedOrder) => {
  showLoadingToast({ message: '取消中...', forbidClick: true })
  try {
    await api.order.cancel(String(order.id))
    closeToast()
    loadOrders()
  } catch (err: any) {
    console.warn('[订单列表] 取消订单失败', errMessage(err, '未知错误'))
    closeToast()
    showToast(errMessage(err, '取消订单失败'))
  }
}

const handleConfirmReceive = async (order: NormalizedOrder) => {
  showLoadingToast({ message: '确认中...', forbidClick: true })
  try {
    await api.order.confirm(String(order.id))
    closeToast()
    loadOrders()
  } catch (err: any) {
    console.warn('[订单列表] 确认收货失败', errMessage(err, '未知错误'))
    closeToast()
    showToast(errMessage(err, '确认收货失败'))
  }
}
</script>

<template>
  <div class="order-list-page">
    <NavBar
      title="我的订单"
      left-arrow
      @click-left="router.back()"
    />

    <Tabs v-model:active="activeTab" sticky @change="handleTabChange">
      <Tab v-for="tab in tabs" :key="tab.name" :name="tab.name" :title="tab.title" />
    </Tabs>

    <div class="order-list">
      <div v-if="filteredOrders.length === 0" class="empty-container">
        <Empty description="暂无订单" />
      </div>

      <Card
        v-for="order in filteredOrders"
        :key="order.id"
        class="order-card"
        @click="handleViewDetail(order)"
      >
        <template #title>
          <div class="order-header">
            <span class="order-no">{{ order.orderNo }}</span>
            <Tag :color="statusMap[order.status]?.color">
              {{ statusMap[order.status]?.label }}
            </Tag>
          </div>
        </template>

        <template #desc>
          <div class="order-meta">
            <span v-if="order.createdAt">{{ fmtTime(order.createdAt) }}</span>
            <span>共 {{ order.itemCount }} 件商品</span>
            <span class="order-total">合计 ¥{{ order.totalAmount.toFixed(2) }}</span>
          </div>
        </template>

        <template #footer>
          <div class="order-actions">
            <Tag
              v-if="order.status === 'pending' && paymentStatusText(order)"
              :color="paymentOf(order)?.status === 'CONFIRMED' ? '#16a34a' : '#b45309'"
              class="pay-status-tag"
            >
              {{ paymentStatusText(order) }}
            </Tag>
            <Button
              v-if="order.status === 'pending'"
              type="default"
              size="small"
              @click.stop="handleCancel(order)"
            >
              取消订单
            </Button>
            <Button
              v-if="order.status === 'pending'"
              type="primary"
              size="small"
              @click.stop="handlePay(order)"
            >
              {{ paymentOf(order)?.status === 'PENDING' ? '查看付款指引' : '立即付款' }}
            </Button>
            <Button
              v-if="order.status === 'shipped'"
              type="primary"
              size="small"
              @click.stop="handleConfirmReceive(order)"
            >
              确认收货
            </Button>
          </div>
        </template>
      </Card>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.order-list-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.empty-container {
  padding: 60px 20px;
  text-align: center;
}

.order-list {
  padding: 12px;
}

.order-card {
  margin-bottom: 12px;

  .order-header {
    display: flex;
    justify-content: space-between;
    align-items: center;

    .order-no {
      font-size: 14px;
      color: var(--text-1);
    }
  }

  .order-meta {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
    margin-top: 8px;
    font-size: 13px;
    color: var(--text-3);

    .order-total {
      color: var(--text-1);
      font-weight: 600;
    }
  }

  .order-actions {
    display: flex;
    justify-content: flex-end;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;

    .pay-status-tag {
      margin-right: auto;
    }
  }
}
</style>
