<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Tabs, Tab, Card, Button, Tag, Empty, showDialog, showLoadingToast, closeToast } from 'vant'
import { api, type OrderInfo, type OrderItem } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const activeTab = ref('all')
/** 列表项：items / totalAmount 在 loadOrders 里已归一化，这里用确定类型表达，
 *  否则模板里每处都要判空（漏一处就白屏）。 */
type NormalizedOrder = OrderInfo & { items: OrderItem[]; totalAmount: number; status: string }
const orders = ref<NormalizedOrder[]>([])

const statusMap: Record<string, { label: string; color: string; step: number }> = {
  pending: { label: '待付款', color: '#ff976a', step: 0 },
  paid: { label: '待发货', color: '#1988fa', step: 1 },
  shipped: { label: '待收货', color: '#07c160', step: 2 },
  completed: { label: '已完成', color: '#969799', step: 3 },
  cancelled: { label: '已取消', color: '#969799', step: -1 }
}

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
    const res: any = await api.order.getList({ status: activeTab.value })
    // 后端返回 PageResult({ records, total, page, size })；原先写成 res.data（对象当数组）
    // 会让 v-for 渲染不出任何东西 —— 订单列表恒空。
    // 同时把可选字段**在边界处归一化**：items/totalAmount 在类型上都是可选的，
    // 若散落到模板里逐个判空会到处是噪音（且漏一处就白屏）。
    const records = res?.data?.records ?? (Array.isArray(res?.data) ? res.data : [])
    orders.value = records.map((o: any) => ({
      ...o,
      items: o.items ?? [],
      totalAmount: o.totalAmount ?? 0,
      // status 也归一化：模板里拿它索引 statusMap，留 undefined 就会报 TS2538
      status: o.status ?? 'pending'
    }))
  } finally {
    closeToast()
  }
}

const handleTabChange = () => {
  loadOrders()
}

const handleViewDetail = (order: any) => {
  router.push(`/order/${order.id}`)
}

const handlePay = (_order: any) => {
  // ⚠️ 原先跳 `/order/{id}/pay`，该路由**不存在** ⇒ 点「去支付」白屏。
  //    支付通道未接通前如实提示（同 views/order/detail.vue）。
  showDialog({ message: '支付通道建设中，请联系业务员线下付款或稍后再试' })
}

const handleCancel = async (order: any) => {
  showLoadingToast({ message: '取消中...', forbidClick: true })
  try {
    await api.order.cancel(order.id)
    closeToast()
    loadOrders()
  } catch (err) {
    console.warn('[订单列表] 取消订单失败', err)
    closeToast()
  }
}

const handleConfirmReceive = async (order: any) => {
  showLoadingToast({ message: '确认中...', forbidClick: true })
  try {
    await api.order.confirm(order.id)
    closeToast()
    loadOrders()
  } catch (err) {
    console.warn('[订单列表] 确认收货失败', err)
    closeToast()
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
      <Tab name="all" title="全部">
        <div class="order-list">
          <div v-if="orders.length === 0" class="empty-container">
            <Empty description="暂无订单" />
          </div>
          
          <Card 
            v-for="order in orders"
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
              <div class="order-items">
                <div 
                  v-for="item in order.items.slice(0, 2)"
                  :key="item.id"
                  class="item-preview"
                >
                  <img :src="item.image" class="item-image" />
                </div>
                <div v-if="order.items.length > 2" class="more-items">
                  +{{ order.items.length - 2 }}
                </div>
              </div>
              <div class="order-total">
                共 {{ order.items.length }} 件商品，合计 ¥{{ order.totalAmount.toFixed(2) }}
              </div>
            </template>
            
            <template #footer>
              <div class="order-actions">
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
                  立即付款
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
      </Tab>
      
      <Tab name="pending" title="待付款">
        <div class="order-list">
          <Card 
            v-for="order in orders.filter(o => o.status === 'pending')"
            :key="order.id"
            class="order-card"
          >
            <template #footer>
              <Button type="primary" size="small" @click.stop="handlePay(order)">
                立即付款
              </Button>
            </template>
          </Card>
        </div>
      </Tab>
      
      <Tab name="shipped" title="待收货">
        <div class="order-list">
          <Card 
            v-for="order in orders.filter(o => o.status === 'shipped')"
            :key="order.id"
            class="order-card"
          >
            <template #footer>
              <Button type="primary" size="small" @click.stop="handleConfirmReceive(order)">
                确认收货
              </Button>
            </template>
          </Card>
        </div>
      </Tab>
      
      <Tab name="completed" title="已完成">
        <div class="order-list">
          <Card 
            v-for="order in orders.filter(o => o.status === 'completed')"
            :key="order.id"
            class="order-card completed"
          >
          </Card>
        </div>
      </Tab>
    </Tabs>
  </div>
</template>

<style lang="scss" scoped>
.order-list-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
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
      color: var(--text-1, #0f172a);
    }
  }
  
  .order-items {
    display: flex;
    align-items: center;
    margin-top: 12px;
    
    .item-preview {
      width: 60px;
      height: 60px;
      margin-right: 8px;
      
      .item-image {
        width: 100%;
        height: 100%;
        border-radius: 4px;
        object-fit: cover;
      }
    }
    
    .more-items {
      width: 60px;
      height: 60px;
      background: var(--surface-sunken, #f5f7fb);
      border-radius: 4px;
      display: flex;
      align-items: center;
      justify-content: center;
      font-size: 14px;
      color: var(--text-3, #64748b);
    }
  }
  
  .order-total {
    font-size: 14px;
    color: var(--text-1, #0f172a);
    margin-top: 12px;
  }
  
  .order-actions {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
  
  &.completed {
    opacity: 0.7;
  }
}
</style>