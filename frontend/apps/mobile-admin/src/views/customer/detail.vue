<template>
  <div class="customer-detail-page">
    <van-nav-bar
      title="客户详情"
      left-arrow
      @click-left="goBack"
    />

    <van-empty v-if="!loading && !customerDetail" description="客户不存在或无权查看" />

    <div class="detail-content" v-if="customerDetail">
      <div class="customer-header">
        <van-image
          round
          width="64"
          height="64"
          :src="customerDetail.avatar || defaultAvatar"
        />
        <div class="customer-basic">
          <div class="customer-name">{{ customerDetail.name }}</div>
          <van-tag v-if="customerDetail.level" :type="getLevelType(customerDetail.level)">
            {{ customerDetail.levelLabel }}
          </van-tag>
        </div>
        <div class="customer-actions">
          <van-icon v-if="customerDetail.phone !== '—'" name="phone-o" size="24" @click="callCustomer" />
        </div>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="客户名称" :value="customerDetail.name" />
        <van-cell title="客户编号" :value="customerDetail.code" />
        <van-cell title="客户等级" :value="customerDetail.levelLabel" />
        <van-cell title="客户状态" :value="customerDetail.statusLabel" />
        <van-cell title="客户类型" :value="customerDetail.typeLabel" />
      </van-cell-group>

      <van-cell-group inset title="联系信息">
        <van-cell title="联系人" :value="customerDetail.contact" />
        <van-cell title="联系电话" :value="customerDetail.phone" is-link @click="callCustomer" />
        <van-cell title="电子邮箱" :value="customerDetail.email" />
        <van-cell title="公司地址" :value="customerDetail.address" is-link @click="openMap" />
      </van-cell-group>

      <van-cell-group inset title="业务统计">
        <van-grid :column-num="3" :border="false">
          <van-grid-item>
            <div class="stat-value">{{ customerDetail.orderCount }}</div>
            <div class="stat-label">订单数</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ customerDetail.totalAmount }}</div>
            <div class="stat-label">总金额</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ customerDetail.potentialAmount }}</div>
            <div class="stat-label">意向金额</div>
          </van-grid-item>
        </van-grid>
      </van-cell-group>

      <van-cell-group inset title="最近订单">
        <van-cell
          v-for="order in recentOrders"
          :key="order.id"
          :title="order.orderNo"
          :label="order.orderDate"
          is-link
          @click="goOrderDetail(order)"
        >
          <template #value>
            <div class="order-info">
              <div class="order-amount">{{ order.amount }}</div>
              <van-tag>{{ order.statusName }}</van-tag>
            </div>
          </template>
        </van-cell>
        <van-cell v-if="!recentOrders.length" title="暂无订单" />
      </van-cell-group>

      <van-cell-group inset title="跟进记录">
        <van-cell
          v-for="record in followRecords"
          :key="record.id"
          :title="record.content"
          :label="record.createTime"
        >
          <template #icon>
            <van-icon name="clock-o" class="record-icon" />
          </template>
        </van-cell>
        <van-cell v-if="!followRecords.length" title="暂无跟进记录" />
      </van-cell-group>
    </div>

    <van-action-bar v-if="customerDetail">
      <van-action-bar-button type="primary" text="添加跟进" icon="edit" @click="addFollow" />
    </van-action-bar>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showToast, showDialog } from 'vant'
import { api, unwrap } from '@/api'

const router = useRouter()
const route = useRoute()

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const customerDetail = ref<any>(null)
const recentOrders = ref<any[]>([])
const followRecords = ref<any[]>([])
const loading = ref(false)

/**
 * 2026-10-02 T5 接线：本页原先 `loadDetail()` 里是**一整坨写死的假客户**
 * （北京科技有限公司 / 张三 / ¥258万 / 三条假订单 / 三条假跟进），
 * 且带了三条**死路由**（`/customer/:id/edit`、`/order/add`、`/customer/:id/follow` 都与
 * `router/index.ts` 对不上）与一个**假发送成功**的消息弹窗。现全部按真实端点重写：
 *   · 客户主体 → `GET /api/crm/customer/{id}`
 *   · 最近订单 → `GET /api/crm/customer/{id}/orders`
 *   · 跟进记录 → `GET /api/crm/customer/{id}/follows`
 * 值域与客户列表页同源（pc-admin `views/crm/customer/index.vue`）。
 */

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const formatMoney = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? `¥${n.toLocaleString()}` : '—'
}

const LEVEL_LABEL: Record<number, string> = { 1: 'VIP客户', 2: '重要客户', 3: '普通客户', 4: '潜在客户' }
const TYPE_LABEL: Record<number, string> = { 1: '经销商', 2: '零售商', 3: '餐饮店', 4: '其他' }

const loadDetail = async () => {
  const id = String(route.params.id)
  loading.value = true
  try {
    const c: any = unwrap(await api.customer.getDetail(id))
    customerDetail.value = {
      id: c.id,
      name: dash(c.customerName),
      code: dash(c.customerCode),
      level: c.customerLevel ?? null,
      levelLabel: c.customerLevelDesc || LEVEL_LABEL[c.customerLevel as number] || '—',
      statusLabel: c.statusDesc || (c.status === 1 ? '正常' : '停用'),
      typeLabel: TYPE_LABEL[c.customerType as number] || '—',
      contact: dash(c.businessContact),
      phone: dash(c.phone),
      email: dash(c.email),
      address: dash(c.address),
      avatar: '',
      orderCount: c.tradeCount ?? 0,
      totalAmount: formatMoney(c.tradeAmount),
      potentialAmount: formatMoney(c.potentialAmount)
    }
  } catch (e) {
    console.warn('[移动端客户详情] 加载失败', e)
    customerDetail.value = null
  } finally {
    loading.value = false
  }

  // 订单与跟进各自独立 try/catch：一块挂了不该让整页变成"客户不存在"
  try {
    const orders: any = unwrap(await api.customer.getOrders(id))
    recentOrders.value = (Array.isArray(orders) ? orders : []).slice(0, 5).map((o: any) => ({
      id: o.id,
      orderNo: dash(o.orderNo),
      orderDate: dash(o.orderDate || o.createTime),
      amount: formatMoney(o.billAmount ?? o.totalAmount ?? o.amount),
      statusName: dash(o.statusName || o.status)
    }))
  } catch (e) {
    console.warn('[移动端客户详情] 订单加载失败', e)
    recentOrders.value = []
  }

  try {
    const follows: any = unwrap(await api.customer.getFollowUps(id))
    followRecords.value = (Array.isArray(follows) ? follows : []).slice(0, 10).map((f: any) => ({
      id: f.id,
      content: dash(f.content),
      createTime: dash(f.createTime || f.createdAt || f.followUpTime)
    }))
  } catch (e) {
    console.warn('[移动端客户详情] 跟进记录加载失败', e)
    followRecords.value = []
  }
}

onMounted(loadDetail)

type TagType = 'primary' | 'success' | 'danger' | 'warning' | 'default'

const getLevelType = (level: number): TagType => {
  const types: Record<number, TagType> = { 1: 'danger', 2: 'warning', 3: 'primary', 4: 'default' }
  return types[level] || 'default'
}

const goBack = () => router.back()

const callCustomer = () => {
  const phone = customerDetail.value?.phone
  if (!phone || phone === '—') return
  window.location.href = `tel:${phone}`
}

const openMap = () => {
  const address = customerDetail.value?.address
  if (!address || address === '—') {
    showToast('该客户没有地址')
    return
  }
  showDialog({
    title: '地址',
    message: address,
    confirmButtonText: '打开地图',
    showCancelButton: true
  }).then(() => {
    // 用关键词检索而不是 marker：`position=` 为空时 marker 链接是坏的（原先就写坏在这里）
    window.open(`https://uri.amap.com/search?keyword=${encodeURIComponent(address)}`, '_blank')
  }).catch(() => {})
}

const goOrderDetail = (order: any) => {
  router.push(`/order/${order.id}`)
}

const addFollow = () => {
  // 路由真身是 `/customer/:id/follow-up`（原先写 `/follow` 是死链）
  router.push(`/customer/${customerDetail.value.id}/follow-up`)
}
</script>

<style scoped lang="scss">
.customer-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 60px;
}

.customer-header {
  display: flex;
  align-items: center;
  padding: 20px;
  background: linear-gradient(135deg, var(--brand-500, #2f6bff) 0%, var(--brand-600, #1f55e0) 100%);
  color: #fff;

  .customer-basic {
    flex: 1;
    margin-left: 16px;

    .customer-name {
      font-size: 18px;
      font-weight: 500;
      margin-bottom: 8px;
    }
  }

  .customer-actions {
    display: flex;
    gap: 16px;
  }
}

.stat-value {
  font-size: 16px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
}

.stat-label {
  font-size: 12px;
  color: var(--text-3, #64748b);
  margin-top: 4px;
}

.order-info {
  text-align: right;

  .order-amount {
    font-size: 14px;
    font-weight: 500;
    color: var(--text-1, #0f172a);
    margin-bottom: 4px;
  }
}

.record-icon {
  margin-right: 8px;
  color: var(--brand-500, #2f6bff);
}
</style>
