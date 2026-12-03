<template>
  <div class="sales-home">
    <div class="hero">
      <div class="hero-top">
        <div>
          <p class="hello">你好，{{ userStore.user?.nickname || userStore.user?.username || '业务员' }}</p>
          <p class="date">{{ todayText }} · 祝你签单顺利</p>
        </div>
        <van-badge :content="unread || ''" :show-zero="false">
          <van-icon
            name="bell"
            size="22"
            class="notice-bell"
            color="#fff"
            role="button"
            tabindex="0"
            aria-label="消息通知"
            @click="router.push('/notification')"
            @keyup.enter="router.push('/notification')"
          />
        </van-badge>
      </div>

      <div class="hero-stats">
        <button type="button" class="stat" aria-label="查看客户总数" @click="router.push('/customer')">
          <span class="num ar-num">{{ stats.customerTotal }}</span>
          <span class="label">客户总数</span>
        </button>
        <button type="button" class="stat" aria-label="查看在谈商机" @click="router.push('/opportunity')">
          <span class="num ar-num">{{ stats.opportunityTotal }}</span>
          <span class="label">在谈商机</span>
        </button>
        <button type="button" class="stat" aria-label="查看报价单" @click="router.push('/quotation')">
          <span class="num ar-num">{{ stats.quotationTotal }}</span>
          <span class="label">报价单</span>
        </button>
        <button type="button" class="stat" aria-label="查看今日拜访" @click="router.push('/visit')">
          <span class="num ar-num">{{ stats.todayVisitCount }}</span>
          <span class="label">今日拜访</span>
        </button>
      </div>
    </div>

    <div class="section">
      <div class="section-head">
        <h3>今日拜访计划</h3>
        <button type="button" class="more" @click="router.push('/visit')">全部</button>
      </div>
      <van-cell-group v-if="todayPlans.length" inset>
        <van-cell
          v-for="plan in todayPlans"
          :key="plan.id"
          :title="plan.customerName"
          :label="`${plan.planTime || ''} ${plan.purpose || '客户拜访'}`"
          is-link
          @click="router.push('/visit')"
        >
          <template #value>
            <van-tag :type="planStatusType(plan.status)">{{ planStatusText(plan.status) }}</van-tag>
          </template>
        </van-cell>
      </van-cell-group>
      <van-empty v-else image-size="60" description="今天没有拜访计划" />
    </div>

    <div class="section">
      <div class="section-head">
        <h3>最近订单</h3>
        <button type="button" class="more" @click="router.push('/order')">全部</button>
      </div>
      <van-cell-group v-if="recentOrders.length" inset>
        <van-cell
          v-for="item in recentOrders"
          :key="item.id"
          :title="item.orderNo || '—'"
          :label="`${item.customerName || '—'} · ${String(item.orderDate || '').slice(0, 10)}`"
          is-link
          @click="router.push(`/order/${item.id}`)"
        >
          <template #value>
            <span class="order-amount">¥{{ money(item.billAmount) }}</span>
          </template>
        </van-cell>
      </van-cell-group>
      <van-empty v-else image-size="60" description="暂无订单数据" />
    </div>

    <div class="section quick">
      <div class="section-head"><h3>常用功能</h3></div>
      <van-grid :column-num="4" :border="false" inset>
        <van-grid-item
          v-if="canCreateOrder"
          icon="add-o"
          text="开单"
          @click="router.push('/order/create')"
        />
        <van-grid-item icon="chart-trending-o" text="商机" @click="router.push('/opportunity')" />
        <van-grid-item icon="bill-o" text="报价" @click="router.push('/quotation')" />
        <van-grid-item icon="description" text="合同" @click="router.push('/contract')" />
        <van-grid-item icon="gold-coin-o" text="回款" @click="router.push('/receipt')" />
        <van-grid-item icon="orders-o" text="订单" @click="router.push('/order')" />
        <van-grid-item icon="friends-o" text="客户" @click="router.push('/customer')" />
        <van-grid-item icon="location-o" text="拜访" @click="router.push('/visit')" />
        <van-grid-item icon="bell" text="消息" @click="router.push('/notification')" />
      </van-grid>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, onMounted, onActivated, watch } from 'vue'
import { useRouter } from 'vue-router'
import dayjs from 'dayjs'
import { useUserStore } from '@/stores/user'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()
const userStore = useUserStore()

/** 开单入口：与订单列表一致，按 sale:order:create 显示 */
const canCreateOrder = computed(() => userStore.hasPermission('sale:order:create'))

const todayText = ref(dayjs().format('M月D日 dddd'))
const unread = ref(0)
const todayPlans = ref<any[]>([])
const recentOrders = ref<any[]>([])
const stats = reactive({
  customerTotal: 0,
  opportunityTotal: 0,
  quotationTotal: 0,
  todayVisitCount: 0
})

/** 拜访计划状态（VisitPlan 实体注释）：0 待执行 / 1 执行中 / 2 已完成 / 3 已取消 */
const planStatusText = (status: number) =>
  ({ 0: '待执行', 1: '执行中', 2: '已完成', 3: '已取消' } as Record<number, string>)[status] || '—'
const planStatusType = (status: number) =>
  (({ 0: 'warning', 1: 'primary', 2: 'success', 3: 'default' } as Record<number, any>)[status] || 'default')

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}

const load = async () => {
  const sid = userStore.salesPersonId
  const today = dayjs().format('YYYY-MM-DD')
  const emptyPage = Promise.resolve({ records: [], total: 0 })

  const tasks = [
    // 客户总数 = CRM 客户池（含公海/未分配）
    api.customer.page({ pageNum: 1, pageSize: 1 }),
    sid ? api.opportunity.page({ salesPersonId: sid, pageNum: 1, pageSize: 1 }) : emptyPage,
    sid ? api.quotation.page({ salesPersonId: sid, pageNum: 1, pageSize: 1 }) : emptyPage,
    sid ? api.visit.planPage({ salesPersonId: sid, planDateStart: today, planDateEnd: today, pageNum: 1, pageSize: 5 }) : emptyPage,
    api.order.page({ pageNum: 1, pageSize: 5 }),
    api.notification.unreadCount()
  ]
  const [c, o, q, v, ordersRes, n] = await Promise.allSettled(tasks)

  if (c.status === 'fulfilled') stats.customerTotal = pageTotal(c.value)
  if (o.status === 'fulfilled') stats.opportunityTotal = pageTotal(o.value)
  if (q.status === 'fulfilled') stats.quotationTotal = pageTotal(q.value)
  if (v.status === 'fulfilled') {
    todayPlans.value = pageRecords(v.value)
    stats.todayVisitCount = pageTotal(v.value) || todayPlans.value.length
  }
  if (ordersRes.status === 'fulfilled') recentOrders.value = pageRecords(ordersRes.value)
  if (n.status === 'fulfilled') {
    // UnreadCountVO 的总未读字段是 total，不存在 count / unreadCount
    const d: any = (n.value as any)?.data ?? n.value
    unread.value = Number(d?.total) || 0
  }
}

let firstActivated = true
onMounted(load)
onActivated(() => {
  // 首次进入由 onMounted 负责，避免重复请求
  if (firstActivated) {
    firstActivated = false
    return
  }
  load()
})

// 用户信息就绪前 salesPersonId 为空：此时不请求，拿到 id 后再加载
watch(
  () => userStore.salesPersonId,
  (sid) => {
    if (sid) load()
  }
)
</script>

<style scoped lang="scss">
.sales-home {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: calc(var(--van-tabbar-height, 54px) + var(--safe-area-bottom, 0px) + 8px);
}

.hero {
  background: var(--brand-gradient);
  padding: calc(20px + var(--safe-area-top, 0px)) 20px 24px;
  border-radius: 0 0 var(--radius-2xl) var(--radius-2xl);
  /* 品牌渐变是固定亮色，文字必须固定白色；不要用 --text-inverse（暗色主题下会反转成深色） */
  color: #fff;
}

.hero-top {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;

  .hello {
    margin: 0;
    font-size: 20px;
    font-weight: 600;
  }

  .date {
    margin: 6px 0 0;
    font-size: 13px;
    opacity: 0.85;
  }
}

.hero-stats {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  margin-top: 22px;
  background: rgb(255 255 255 / 0.14);
  border: 1px solid rgb(255 255 255 / 0.18);
  border-radius: var(--radius-lg);
  padding: 14px 6px;

  .stat {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 4px;
    padding: 0;
    color: inherit;
    font: inherit;
    background: none;
    border: 0;
    border-radius: var(--radius-md);
    cursor: pointer;
    transition: background var(--motion-fast) var(--ease-standard);

    &:active {
      background: rgb(255 255 255 / 0.12);
    }
  }

  .num {
    font-size: 20px;
    font-weight: 650;
  }

  .label {
    font-size: 12px;
    opacity: 0.85;
  }
}

.section {
  padding: 16px 12px 0;

  .section-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 0 8px 8px;

    h3 {
      margin: 0;
      font-size: 15px;
      font-weight: 650;
      letter-spacing: var(--letter-spacing-tight);
      color: var(--text-1);
    }

    .more {
      padding: 4px 6px;
      font-size: 13px;
      color: var(--brand-500);
      background: none;
      border: 0;
      border-radius: var(--radius-sm);
      cursor: pointer;
    }
  }
}

.quick {
  padding-bottom: 12px;
}
</style>
